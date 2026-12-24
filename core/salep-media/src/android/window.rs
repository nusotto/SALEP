//! Windows to draw to.

use std::ffi::c_void;
use std::ptr::NonNull;

use ndk_sys::{ANativeWindow, ANativeWindow_release};

/// Owns one reference to a native window.
pub struct Window(NonNull<ANativeWindow>);

unsafe impl Send for Window {}

impl Window {
    /// # Safety
    /// `ptr` must be a native window; its reference passes to the result.
    pub unsafe fn from_owned(ptr: *mut c_void) -> Option<Self> {
        NonNull::new(ptr.cast()).map(Self)
    }

    pub(super) fn as_ptr(&self) -> *mut ANativeWindow {
        self.0.as_ptr()
    }
}

impl Drop for Window {
    fn drop(&mut self) {
        unsafe { ANativeWindow_release(self.as_ptr()) }
    }
}
