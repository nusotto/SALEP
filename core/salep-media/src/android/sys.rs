//! Thin owners for the NDK's media objects.

use std::cell::Cell;
use std::ffi::{c_char, CStr, CString};
use std::os::fd::{AsRawFd, OwnedFd};
use std::ptr::{null_mut, NonNull};
use std::time::{Duration, Instant};

use ndk_sys as ndk;

use crate::{Error, Result};

#[link(name = "log")]
extern "C" {}

pub fn log(message: &str) {
    const INFO: i32 = 4;
    if let Ok(text) = CString::new(message.replace('\0', " ")) {
        unsafe { ndk::__android_log_write(INFO, c"Salep".as_ptr(), text.as_ptr()) };
    }
}

pub fn check(what: &str, status: ndk::media_status_t) -> Result<()> {
    if status == ndk::media_status_t::AMEDIA_OK {
        Ok(())
    } else {
        Err(Error(format!("{what}: {}", status.0)))
    }
}

pub struct Format(NonNull<ndk::AMediaFormat>);

unsafe impl Send for Format {}

impl Format {
    pub fn new(mime: &str) -> Result<Self> {
        let format = unsafe { Self::from_owned(ndk::AMediaFormat_new()) }.ok_or(Error::new("no format"))?;
        format.set_text(c"mime", mime);
        Ok(format)
    }

    unsafe fn from_owned(ptr: *mut ndk::AMediaFormat) -> Option<Self> {
        NonNull::new(ptr).map(Self)
    }

    pub fn as_ptr(&self) -> *mut ndk::AMediaFormat {
        self.0.as_ptr()
    }

    pub fn int(&self, key: &CStr) -> Option<i32> {
        let mut value = 0;
        unsafe { ndk::AMediaFormat_getInt32(self.as_ptr(), key.as_ptr(), &mut value) }.then_some(value)
    }

    pub fn long(&self, key: &CStr) -> Option<i64> {
        let mut value = 0;
        unsafe { ndk::AMediaFormat_getInt64(self.as_ptr(), key.as_ptr(), &mut value) }.then_some(value)
    }

    pub fn mime(&self) -> String {
        let mut value: *const c_char = std::ptr::null();
        unsafe {
            if ndk::AMediaFormat_getString(self.as_ptr(), c"mime".as_ptr(), &mut value) && !value.is_null() {
                CStr::from_ptr(value).to_string_lossy().into_owned()
            } else {
                String::new()
            }
        }
    }

    pub fn set(&self, key: &CStr, value: i32) {
        unsafe { ndk::AMediaFormat_setInt32(self.as_ptr(), key.as_ptr(), value) }
    }

    pub fn set_text(&self, key: &CStr, value: &str) {
        let value = CString::new(value).unwrap_or_default();
        unsafe { ndk::AMediaFormat_setString(self.as_ptr(), key.as_ptr(), value.as_ptr()) }
    }
}

impl Drop for Format {
    fn drop(&mut self) {
        unsafe { ndk::AMediaFormat_delete(self.as_ptr()) };
    }
}

/// Reads the compressed samples of a file.
pub struct Extractor {
    ptr: NonNull<ndk::AMediaExtractor>,
    /// MP3 files know only roughly where a moment is, and the system does not say how roughly.
    vague: Cell<bool>,
    _file: OwnedFd,
}

unsafe impl Send for Extractor {}

impl Extractor {
    pub fn open(file: OwnedFd) -> Result<Self> {
        let mut stat: libc::stat64 = unsafe { std::mem::zeroed() };
        if unsafe { libc::fstat64(file.as_raw_fd(), &mut stat) } != 0 || stat.st_size <= 0 {
            return Err(Error::new("the file is empty or cannot be measured"));
        }
        let ptr = NonNull::new(unsafe { ndk::AMediaExtractor_new() }).ok_or(Error::new("no extractor"))?;
        let extractor = Self { ptr, vague: Cell::new(false), _file: file };
        let fd = extractor._file.as_raw_fd();
        check("open", unsafe { ndk::AMediaExtractor_setDataSourceFd(ptr.as_ptr(), fd, 0, stat.st_size) })?;
        Ok(extractor)
    }

    pub fn tracks(&self) -> Vec<Format> {
        let ptr = self.ptr.as_ptr();
        let count = unsafe { ndk::AMediaExtractor_getTrackCount(ptr) };
        (0..count)
            .filter_map(|i| unsafe { Format::from_owned(ndk::AMediaExtractor_getTrackFormat(ptr, i)) })
            .collect()
    }

    /// Limits reading to the first track whose type starts with `kind`.
    pub fn select(&self, kind: &str) -> Result<Format> {
        let mut tracks = self.tracks();
        let index = tracks
            .iter()
            .position(|t| t.mime().starts_with(kind))
            .ok_or_else(|| Error(format!("no {kind} track")))?;
        check("select", unsafe { ndk::AMediaExtractor_selectTrack(self.ptr.as_ptr(), index) })?;
        let format = tracks.swap_remove(index);
        self.vague.set(format.mime() == "audio/mpeg");
        Ok(format)
    }

    /// The time of the packet that comes next, which may be negative.
    pub fn time(&self) -> i64 {
        unsafe { ndk::AMediaExtractor_getSampleTime(self.ptr.as_ptr()) }
    }

    /// Goes to the last place before `us` that can be decoded on its own, or a little before that.
    fn seek(&self, us: i64) -> Result<()> {
        const LONGEST_PACKET_US: i64 = 72_000;
        let ptr = self.ptr.as_ptr();
        let jump = |us| {
            let mode = ndk::SeekMode::AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC;
            check("seek", unsafe { ndk::AMediaExtractor_seekTo(ptr, us, mode) })
        };
        if !self.vague.get() {
            return jump(us);
        }
        // Only the times of packets that were counted from the start are right.
        if !(0..=us).contains(&self.time()) {
            jump(0)?;
        }
        while (0..=us - LONGEST_PACKET_US).contains(&self.time()) {
            if !unsafe { ndk::AMediaExtractor_advance(ptr) } {
                break;
            }
        }
        Ok(())
    }
}

impl Drop for Extractor {
    fn drop(&mut self) {
        unsafe { ndk::AMediaExtractor_delete(self.ptr.as_ptr()) };
    }
}

pub type BufferInfo = ndk::AMediaCodecBufferInfo;

pub const END_OF_STREAM: u32 = ndk::AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM;
pub const CODEC_CONFIG: u32 = 2;

pub enum Output {
    Buffer(usize, BufferInfo),
    /// The output format is known now, or has changed.
    Format,
    Later,
}

pub struct Codec(NonNull<ndk::AMediaCodec>);

unsafe impl Send for Codec {}

impl Codec {
    pub fn decoder(format: &Format, window: *mut ndk::ANativeWindow) -> Result<Self> {
        let codec = Self::create(ndk::AMediaCodec_createDecoderByType, &format.mime())?;
        codec.configure(format, window, 0)?;
        codec.start()?;
        Ok(codec)
    }

    /// Whether this device has a decoder for the format at all.
    pub fn decodes(mime: &str) -> bool {
        Self::create(ndk::AMediaCodec_createDecoderByType, mime).is_ok()
    }

    /// Not started yet, so that an input surface can be made first.
    pub fn encoder(format: &Format, name: Option<&str>) -> Result<Self> {
        let codec = match name {
            Some(name) => Self::create(ndk::AMediaCodec_createCodecByName, name)?,
            None => Self::create(ndk::AMediaCodec_createEncoderByType, &format.mime())?,
        };
        codec.configure(format, null_mut(), ndk::AMEDIACODEC_CONFIGURE_FLAG_ENCODE as u32)?;
        Ok(codec)
    }

    fn create(
        make: unsafe extern "C" fn(*const c_char) -> *mut ndk::AMediaCodec,
        mime: &str,
    ) -> Result<Self> {
        let name = CString::new(mime).unwrap_or_default();
        NonNull::new(unsafe { make(name.as_ptr()) })
            .map(Self)
            .ok_or_else(|| Error(format!("no codec for {mime}")))
    }

    fn configure(&self, format: &Format, window: *mut ndk::ANativeWindow, flags: u32) -> Result<()> {
        check("configure", unsafe {
            ndk::AMediaCodec_configure(self.as_ptr(), format.as_ptr(), window, null_mut(), flags)
        })
    }

    pub fn start(&self) -> Result<()> {
        check("start", unsafe { ndk::AMediaCodec_start(self.as_ptr()) })
    }

    pub fn as_ptr(&self) -> *mut ndk::AMediaCodec {
        self.0.as_ptr()
    }

    pub fn output_format(&self) -> Result<Format> {
        unsafe { Format::from_owned(ndk::AMediaCodec_getOutputFormat(self.as_ptr())) }
            .ok_or(Error::new("no output format"))
    }

    /// Fills the next free input buffer. `fill` returns the size, the time and the flags.
    /// Returns whether there was a buffer.
    pub fn input(&self, wait_us: i64, fill: impl FnOnce(&mut [u8]) -> (usize, i64, u32)) -> Result<bool> {
        let index = unsafe { ndk::AMediaCodec_dequeueInputBuffer(self.as_ptr(), wait_us) };
        if index < 0 {
            return Ok(false);
        }
        let mut size = 0;
        let data = unsafe { ndk::AMediaCodec_getInputBuffer(self.as_ptr(), index as usize, &mut size) };
        if data.is_null() {
            return Err(Error::new("no input buffer"));
        }
        let (used, us, flags) = fill(unsafe { std::slice::from_raw_parts_mut(data, size) });
        check("queue", unsafe {
            ndk::AMediaCodec_queueInputBuffer(self.as_ptr(), index as usize, 0, used, us as u64, flags)
        })?;
        Ok(true)
    }

    pub fn output(&self, wait_us: i64) -> Result<Output> {
        let mut info = BufferInfo { offset: 0, size: 0, presentationTimeUs: 0, flags: 0 };
        match unsafe { ndk::AMediaCodec_dequeueOutputBuffer(self.as_ptr(), &mut info, wait_us) } {
            index if index >= 0 => Ok(Output::Buffer(index as usize, info)),
            -1 | -3 => Ok(Output::Later),
            -2 => Ok(Output::Format),
            e => Err(Error(format!("codec: {e}"))),
        }
    }

    /// The bytes behind an output buffer, valid until it is released.
    pub fn bytes(&self, index: usize, info: &BufferInfo) -> Result<&[u8]> {
        let mut size = 0;
        let data = unsafe { ndk::AMediaCodec_getOutputBuffer(self.as_ptr(), index, &mut size) };
        let (from, len) = (info.offset.max(0) as usize, info.size.max(0) as usize);
        if data.is_null() || from + len > size {
            return Err(Error::new("no output buffer"));
        }
        Ok(unsafe { std::slice::from_raw_parts(data.add(from), len) })
    }

    pub fn release(&self, index: usize, show: bool) -> Result<()> {
        check("release", unsafe { ndk::AMediaCodec_releaseOutputBuffer(self.as_ptr(), index, show) })
    }
}

impl Drop for Codec {
    fn drop(&mut self) {
        unsafe {
            ndk::AMediaCodec_stop(self.as_ptr());
            ndk::AMediaCodec_delete(self.as_ptr());
        }
    }
}

/// A file being decoded.
pub struct Feed {
    // The codec goes first, as it may still be reading.
    pub codec: Codec,
    extractor: Extractor,
    /// Nothing has been fed since the start.
    untouched: Cell<bool>,
    all_read: Cell<bool>,
    ended: Cell<bool>,
}

impl Feed {
    pub fn new(extractor: Extractor, codec: Codec) -> Self {
        Self {
            codec,
            extractor,
            untouched: Cell::new(true),
            all_read: Cell::new(false),
            ended: Cell::new(false),
        }
    }

    /// Continues from the last place before `us` that can be decoded on its own.
    pub fn seek(&self, us: i64) -> Result<()> {
        // Flushing a decoder before its first output may cost it the headers it was started with.
        if !self.untouched.get() {
            check("flush", unsafe { ndk::AMediaCodec_flush(self.codec.as_ptr()) })?;
        }
        self.extractor.seek(us.max(0))?;
        self.all_read.set(false);
        self.ended.set(false);
        Ok(())
    }

    /// Waits for the next decoded buffer; `None` at the end of the file.
    pub fn next(&self) -> Result<Option<(usize, BufferInfo)>> {
        const PATIENCE: Duration = Duration::from_secs(5);
        let since = Instant::now();
        self.untouched.set(false);
        while !self.ended.get() {
            while !self.all_read.get() && self.codec.input(0, |buffer| self.read(buffer))? {}
            if let Output::Buffer(index, info) = self.codec.output(5_000)? {
                self.ended.set(info.flags & END_OF_STREAM != 0);
                if info.size == 0 && self.ended.get() {
                    self.codec.release(index, false)?;
                    break;
                }
                return Ok(Some((index, info)));
            }
            if since.elapsed() > PATIENCE {
                return Err(Error::new("the decoder does not answer"));
            }
        }
        Ok(None)
    }

    fn read(&self, buffer: &mut [u8]) -> (usize, i64, u32) {
        let ptr = self.extractor.ptr.as_ptr();
        unsafe {
            let size = ndk::AMediaExtractor_readSampleData(ptr, buffer.as_mut_ptr(), buffer.len());
            if size < 0 {
                self.all_read.set(true);
                return (0, 0, END_OF_STREAM);
            }
            let us = self.extractor.time();
            ndk::AMediaExtractor_advance(ptr);
            (size as usize, us, 0)
        }
    }
}
