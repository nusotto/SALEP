//! Everything that touches a codec, the GPU or a speaker.

use std::fmt;
use std::os::fd::OwnedFd;

use salep_core::model::TextStyle;

pub mod clock;
pub mod compositor;
pub mod egl;
pub mod leaving;
pub mod loss;
pub mod quality;
pub mod ring;
pub mod slow;
pub mod stale;
pub mod state;
mod things;
pub mod threads;
mod transitions;

#[cfg(test)]
mod stage;

#[cfg(target_os = "android")]
mod android;
#[cfg(target_os = "android")]
pub use android::{export, preview, probe, sound, window};

/// Something the device could not do. The text is for the log, not for the person.
#[derive(Debug)]
pub struct Error(pub String);

impl Error {
    pub fn new(what: impl Into<String>) -> Self {
        Self(what.into())
    }
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for Error {}

pub type Result<T> = std::result::Result<T, Error>;

/// Rows of RGBA, multiplied by alpha.
pub struct Pixels {
    pub width: u32,
    pub height: u32,
    pub rgba: Vec<u8>,
}

/// Text as it was drawn.
pub struct Lettering {
    pub pixels: Pixels,
    /// How many of its pixels lie side by side on one of the canvas.
    pub detail: f32,
}

/// What only the app around the core can do. Called from any thread.
pub trait Host: Send + Sync {
    /// Opens a file the user picked. Every call has its own read position.
    fn open(&self, uri: &str) -> Option<OwnedFd>;

    /// Draws text for a canvas of this size, `scale` times finer if a texture can hold that. Only
    /// the first `letters` characters are to be seen, in the places they have in the whole text.
    fn text(
        &self,
        style: &TextStyle,
        canvas: (u32, u32),
        scale: u32,
        letters: Option<u32>,
    ) -> Option<Lettering>;
}
