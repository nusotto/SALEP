//! Video files as pictures the GPU can use directly.

use std::ffi::c_void;
use std::os::fd::{IntoRawFd, OwnedFd};
use std::ptr::{null_mut, NonNull};
use std::sync::{Arc, Condvar, Mutex, PoisonError};
use std::time::Duration;

use ndk_sys as ndk;
use salep_core::pick::FramePicker;

use super::sys::{check, Codec, Extractor, Feed};
use crate::compositor::Crop;
use crate::{Error, Result};

/// One on screen, one arriving, and one that the GPU may still be reading.
const IMAGES: i32 = 3;

pub struct VideoDecoder {
    picker: FramePicker<usize>,
    /// Nothing has been decoded yet.
    fresh: bool,
    // The decoder must be gone before the reader it draws into.
    feed: Feed,
    reader: Arc<Reader>,
    pub rotation: u16,
}

impl VideoDecoder {
    pub fn open(file: OwnedFd) -> Result<Self> {
        let extractor = Extractor::open(file)?;
        let format = extractor.select("video/")?;
        let side = |key| format.int(key).filter(|v| *v > 0).ok_or(Error::new("no picture size"));
        let reader = Reader::new(side(c"width")?, side(c"height")?)?;
        let rotation = format.int(c"rotation-degrees").unwrap_or(0).rem_euclid(360) as u16;
        // The canvas is ordinary video, so HDR footage is brought down to it.
        const SDR_VIDEO: i32 = 3;
        format.set(c"color-transfer-request", SDR_VIDEO);
        // The compositor turns the picture itself.
        format.set(c"rotation-degrees", 0);
        let codec = Codec::decoder(&format, reader.window()?)?;
        Ok(Self {
            picker: FramePicker::new(),
            fresh: true,
            feed: Feed::new(extractor, codec),
            reader,
            rotation,
        })
    }

    /// How much has to be decoded before `target_us` comes up, see [`FramePicker::way_to`].
    pub fn way_to(&self, target_us: i64) -> Option<i64> {
        self.picker.way_to(target_us)
    }

    /// The picture for `target_us`, or `None` if the last one still stands. Once `go_on` says no it
    /// may be one on the way there, see [`FramePicker::pick`].
    pub fn frame(&mut self, target_us: i64, go_on: &dyn Fn() -> bool) -> Result<Option<Image>> {
        if self.fresh || self.picker.needs_seek(target_us) {
            self.picker.reset(target_us);
            self.feed.seek(target_us)?;
            self.fresh = false;
        }
        let feed = &self.feed;
        let next = || Ok(feed.next()?.map(|(index, info)| (info.presentationTimeUs, index)));
        let skip = |index| {
            let _ = feed.codec.release(index, false);
        };
        let Some(index) = self.picker.pick::<Error>(target_us, next, skip, go_on)? else { return Ok(None) };
        feed.codec.release(index, true)?;
        Reader::next(&self.reader).map(Some)
    }
}

/// Counts pictures that have arrived.
#[derive(Default)]
struct Arrivals {
    waiting: Mutex<u32>,
    changed: Condvar,
}

struct Reader {
    ptr: NonNull<ndk::AImageReader>,
    arrivals: Box<Arrivals>,
}

unsafe impl Send for Reader {}
unsafe impl Sync for Reader {}

impl Reader {
    fn new(width: i32, height: i32) -> Result<Arc<Self>> {
        let mut ptr = null_mut();
        let format = ndk::AIMAGE_FORMATS::AIMAGE_FORMAT_PRIVATE.0 as i32;
        let usage = ndk::AHardwareBuffer_UsageFlags::AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE.0;
        check("reader", unsafe {
            ndk::AImageReader_newWithUsage(width, height, format, usage, IMAGES, &mut ptr)
        })?;
        let ptr = NonNull::new(ptr).ok_or(Error::new("no reader"))?;
        let reader = Arc::new(Self { ptr, arrivals: Box::default() });
        let context: *const Arrivals = &*reader.arrivals;
        let mut listener = ndk::AImageReader_ImageListener {
            context: context as *mut c_void,
            onImageAvailable: Some(arrived),
        };
        check("listen", unsafe { ndk::AImageReader_setImageListener(ptr.as_ptr(), &mut listener) })?;
        Ok(reader)
    }

    /// Belongs to the reader.
    fn window(&self) -> Result<*mut ndk::ANativeWindow> {
        let mut window = null_mut();
        check("window", unsafe { ndk::AImageReader_getWindow(self.ptr.as_ptr(), &mut window) })?;
        Ok(window)
    }

    fn next(this: &Arc<Self>) -> Result<Image> {
        let waiting = this.arrivals.waiting.lock().unwrap_or_else(PoisonError::into_inner);
        let (mut waiting, _) = this
            .arrivals
            .changed
            .wait_timeout_while(waiting, Duration::from_secs(2), |n| *n == 0)
            .unwrap_or_else(PoisonError::into_inner);
        if *waiting == 0 {
            return Err(Error::new("the picture did not arrive"));
        }
        *waiting -= 1;
        drop(waiting);
        let mut image = null_mut();
        check("image", unsafe { ndk::AImageReader_acquireNextImage(this.ptr.as_ptr(), &mut image) })?;
        let ptr = NonNull::new(image).ok_or(Error::new("no image"))?;
        Ok(Image { ptr, _reader: this.clone() })
    }
}

unsafe extern "C" fn arrived(context: *mut c_void, _: *mut ndk::AImageReader) {
    let arrivals = &*(context as *const Arrivals);
    *arrivals.waiting.lock().unwrap_or_else(PoisonError::into_inner) += 1;
    arrivals.changed.notify_all();
}

impl Drop for Reader {
    fn drop(&mut self) {
        unsafe {
            ndk::AImageReader_setImageListener(self.ptr.as_ptr(), null_mut());
            ndk::AImageReader_delete(self.ptr.as_ptr());
        }
    }
}

/// A decoded picture. Its buffer goes back to the decoder when this is dropped.
pub struct Image {
    ptr: NonNull<ndk::AImage>,
    _reader: Arc<Reader>,
}

unsafe impl Send for Image {}

impl Image {
    pub fn buffer(&self) -> Result<*mut ndk::AHardwareBuffer> {
        let mut buffer = null_mut();
        check("buffer", unsafe { ndk::AImage_getHardwareBuffer(self.ptr.as_ptr(), &mut buffer) })?;
        Ok(buffer)
    }

    /// The part of the buffer that holds the picture, and the size of the whole buffer.
    pub fn layout(&self) -> Result<(Crop, (u32, u32))> {
        let mut buffer: ndk::AHardwareBuffer_Desc = unsafe { std::mem::zeroed() };
        unsafe { ndk::AHardwareBuffer_describe(self.buffer()?, &mut buffer) };
        let mut crop = ndk::AImageCropRect { left: 0, top: 0, right: 0, bottom: 0 };
        check("crop", unsafe { ndk::AImage_getCropRect(self.ptr.as_ptr(), &mut crop) })?;
        let size = (buffer.width, buffer.height);
        let whole = (0, 0, size.0 as i32, size.1 as i32);
        let empty = crop.right <= crop.left || crop.bottom <= crop.top;
        Ok((if empty { whole } else { (crop.left, crop.top, crop.right, crop.bottom) }, size))
    }

    /// Returns the buffer once `fence` says that the GPU has finished with it.
    pub fn release(self, fence: OwnedFd) {
        let mut this = std::mem::ManuallyDrop::new(self);
        unsafe {
            ndk::AImage_deleteAsync(this.ptr.as_ptr(), fence.into_raw_fd());
            std::ptr::drop_in_place(&mut this._reader);
        }
    }
}

impl Drop for Image {
    fn drop(&mut self) {
        unsafe { ndk::AImage_delete(self.ptr.as_ptr()) }
    }
}
