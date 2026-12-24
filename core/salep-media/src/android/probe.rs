//! What a picked file holds.

use std::os::fd::OwnedFd;

use salep_core::model::Kind;

use super::still;
use super::sys::{Codec, Extractor};
use crate::{Error, Result};

pub struct Found {
    pub kind: Kind,
    pub duration_us: i64,
    pub width: u32,
    pub height: u32,
    pub rotation: u16,
    pub has_audio: bool,
}

pub fn probe(file: OwnedFd, picture: bool) -> Result<Found> {
    if picture {
        let (width, height) = still::size(&file)?;
        return Ok(Found { kind: Kind::Image, duration_us: 0, width, height, rotation: 0, has_audio: false });
    }
    let tracks = Extractor::open(file)?.tracks();
    // What the device cannot decode might as well not be there.
    let find =
        |kind: &str| tracks.iter().find(|t| t.mime().starts_with(kind)).filter(|t| Codec::decodes(&t.mime()));
    let sound = find("audio/");
    let track = find("video/").or(sound).ok_or(Error::new("neither picture nor sound"))?;
    let duration_us = track.long(c"durationUs").filter(|us| *us > 0).ok_or(Error::new("unknown length"))?;
    let positive = |key| track.int(key).unwrap_or(0).max(0) as u32;
    if track.mime().starts_with("audio/") {
        return Ok(Found {
            kind: Kind::Audio,
            duration_us,
            width: 0,
            height: 0,
            rotation: 0,
            has_audio: true,
        });
    }
    Ok(Found {
        kind: Kind::Video,
        duration_us,
        width: positive(c"width"),
        height: positive(c"height"),
        rotation: (positive(c"rotation-degrees") % 360) as u16,
        has_audio: sound.is_some(),
    })
}
