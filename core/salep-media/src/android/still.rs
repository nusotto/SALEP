//! Photos.

use std::os::fd::{AsRawFd, OwnedFd};
use std::ptr::{null_mut, NonNull};

use ndk_sys as ndk;

use crate::{Error, Pixels, Result};

struct Decoder(NonNull<ndk::AImageDecoder>);

impl Decoder {
    /// Orientation from the camera is taken care of by the system.
    fn new(file: &OwnedFd) -> Result<Self> {
        let mut ptr = null_mut();
        check("open", unsafe { ndk::AImageDecoder_createFromFd(file.as_raw_fd(), &mut ptr) })?;
        NonNull::new(ptr).map(Self).ok_or(Error::new("picture: none"))
    }

    fn size(&self) -> (u32, u32) {
        unsafe {
            let info = ndk::AImageDecoder_getHeaderInfo(self.0.as_ptr());
            let (w, h) =
                (ndk::AImageDecoderHeaderInfo_getWidth(info), ndk::AImageDecoderHeaderInfo_getHeight(info));
            (w.max(1) as u32, h.max(1) as u32)
        }
    }
}

impl Drop for Decoder {
    fn drop(&mut self) {
        unsafe { ndk::AImageDecoder_delete(self.0.as_ptr()) }
    }
}

fn check(what: &str, status: i32) -> Result<()> {
    // A file that breaks off half way still shows what it has.
    let fine = [ndk::ANDROID_IMAGE_DECODER_SUCCESS, ndk::ANDROID_IMAGE_DECODER_INCOMPLETE];
    if fine.contains(&status) {
        Ok(())
    } else {
        Err(Error(format!("picture {what}: {status}")))
    }
}

pub fn size(file: &OwnedFd) -> Result<(u32, u32)> {
    Ok(Decoder::new(file)?.size())
}

/// Decodes a picture, no larger than `limit` on either side.
pub fn decode(file: &OwnedFd, limit: u32) -> Result<Pixels> {
    let decoder = Decoder::new(file)?;
    let ptr = decoder.0.as_ptr();
    let (mut w, mut h) = decoder.size();
    let longest = w.max(h);
    unsafe {
        if longest > limit {
            let fit = |side: u32| (u64::from(side) * u64::from(limit) / u64::from(longest)).max(1) as u32;
            (w, h) = (fit(w), fit(h));
            check("size", ndk::AImageDecoder_setTargetSize(ptr, w as i32, h as i32))?;
        }
        let rgba = ndk::AndroidBitmapFormat::ANDROID_BITMAP_FORMAT_RGBA_8888.0;
        check("format", ndk::AImageDecoder_setAndroidBitmapFormat(ptr, rgba as i32))?;
        let stride = w as usize * 4;
        let mut rgba = vec![0; stride * h as usize];
        check("decode", ndk::AImageDecoder_decodeImage(ptr, rgba.as_mut_ptr().cast(), stride, rgba.len()))?;
        Ok(Pixels { width: w, height: h, rgba })
    }
}
