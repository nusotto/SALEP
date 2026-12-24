//! The canvas: an immutable size, frame rate and background.

use serde::{Deserialize, Serialize};

use crate::time::FrameRate;

const MIN_EDGE: u32 = 16;
/// Largest edge an H.264 encoder is required to understand.
const MAX_EDGE: u32 = 4096;
const BLACK: u32 = 0xFF00_0000;

/// Immutable once built; a project changes it only by swapping in another valid value.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(try_from = "RawComposition")]
pub struct Composition {
    width: u32,
    height: u32,
    rate: FrameRate,
    background: u32,
}

#[derive(Deserialize)]
struct RawComposition {
    width: u32,
    height: u32,
    rate: FrameRate,
    #[serde(default = "black")]
    background: u32,
}

fn black() -> u32 {
    BLACK
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct InvalidSize;

impl std::fmt::Display for InvalidSize {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "canvas edges must be even and between {MIN_EDGE} and {MAX_EDGE}")
    }
}

impl TryFrom<RawComposition> for Composition {
    type Error = InvalidSize;
    fn try_from(raw: RawComposition) -> Result<Self, InvalidSize> {
        Ok(Self { background: raw.background | BLACK, ..Self::new(raw.width, raw.height, raw.rate)? })
    }
}

impl Composition {
    pub fn new(width: u32, height: u32, rate: FrameRate) -> Result<Self, InvalidSize> {
        let ok = |edge: u32| edge.is_multiple_of(2) && (MIN_EDGE..=MAX_EDGE).contains(&edge);
        if ok(width) && ok(height) {
            Ok(Self { width, height, rate, background: BLACK })
        } else {
            Err(InvalidSize)
        }
    }

    pub fn width(&self) -> u32 {
        self.width
    }

    pub fn height(&self) -> u32 {
        self.height
    }

    pub fn size(&self) -> (u32, u32) {
        (self.width, self.height)
    }

    pub fn rate(&self) -> FrameRate {
        self.rate
    }

    /// Opaque ARGB.
    pub fn background(&self) -> u32 {
        self.background
    }
}

/// Canvas size for a resolution (its short edge) and an aspect ratio, rounded to even pixels.
pub fn dimensions(short_edge: u32, aspect_w: u32, aspect_h: u32) -> (u32, u32) {
    let (big, small) = (aspect_w.max(aspect_h) as u64, aspect_w.min(aspect_h).max(1) as u64);
    let long = ((short_edge as u64 * big + small) / (2 * small) * 2) as u32;
    if aspect_w >= aspect_h {
        (long, short_edge)
    } else {
        (short_edge, long)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::time::FrameRate;

    const R30: FrameRate = FrameRate::PRESETS[4];

    #[test]
    fn presets_give_even_dimensions() {
        assert_eq!(dimensions(1080, 16, 9), (1920, 1080));
        assert_eq!(dimensions(1080, 9, 16), (1080, 1920));
        assert_eq!(dimensions(1080, 4, 5), (1080, 1350));
        assert_eq!(dimensions(1080, 21, 9), (2520, 1080));
        assert_eq!(dimensions(720, 4, 3), (960, 720));
        assert_eq!(dimensions(1080, 1, 1), (1080, 1080));
        let (w, h) = dimensions(480, 16, 9);
        assert_eq!((w % 2, h), (0, 480));
    }

    #[test]
    fn rejects_sizes_an_encoder_cannot_take() {
        assert!(Composition::new(1920, 1080, R30).is_ok());
        assert!(Composition::new(1921, 1080, R30).is_err());
        assert!(Composition::new(1920, 0, R30).is_err());
        assert!(Composition::new(5040, 2160, R30).is_err());
    }

    #[test]
    fn stored_compositions_are_validated() {
        let good = r#"{"width":1920,"height":1080,"rate":{"num":30,"den":1},"background":4278190080}"#;
        assert_eq!(serde_json::from_str::<Composition>(good).unwrap().width(), 1920);
        let odd = good.replace("1920", "1919");
        assert!(serde_json::from_str::<Composition>(&odd).is_err());
        let no_rate = good.replace("\"den\":1", "\"den\":0");
        assert!(serde_json::from_str::<Composition>(&no_rate).is_err());
    }
}
