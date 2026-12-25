//! Short ways to build projects in tests.

use crate::composition::Composition;
use crate::edit::{apply, Command, EditError};
use crate::model::*;
use crate::time::FrameRate;

pub fn ntsc() -> FrameRate {
    FrameRate::new(30_000, 1001).unwrap()
}

pub fn fps(n: u32) -> FrameRate {
    FrameRate::new(n, 1).unwrap()
}

/// With a free timeline; the magnet has tests of its own.
pub fn project(rate: FrameRate) -> Project {
    let mut p = Project::new("test", Composition::new(1920, 1080, rate).unwrap());
    p.magnet = false;
    p
}

pub fn style(text: &str) -> TextStyle {
    TextStyle {
        text: text.into(),
        size: 80,
        color: 0xFFFF_FFFF,
        background: 0,
        bold: false,
        italic: false,
        align: Align::Center,
        font: String::new(),
        outline: 0,
        outline_color: 0,
        shadow: 0,
    }
}

impl Project {
    pub fn run(&mut self, c: Command) -> Result<Option<u32>, EditError> {
        let (next, id) = apply(self, c)?;
        *self = next;
        Ok(id)
    }

    pub fn add_track(&mut self, kind: Kind) -> u32 {
        self.run(Command::AddTrack { kind }).unwrap().unwrap()
    }

    pub fn add_asset(&mut self, kind: Kind, duration_us: i64) -> u32 {
        let has_audio = kind == Kind::Video;
        let asset = Asset { kind, duration_us, width: 1920, height: 1080, has_audio, ..Asset::default() };
        self.run(Command::AddAsset { asset }).unwrap().unwrap()
    }

    pub fn put(&mut self, asset: u32, track: u32, at: i64) -> u32 {
        self.run(Command::InsertMedia { asset, track: Some(track), at, over: false }).unwrap().unwrap()
    }

    /// First sample of project frame `f`, the way the UI would send it.
    pub fn at(&self, f: i64) -> i64 {
        self.rate().frame_to_sample(f)
    }

    pub fn clip(&self, id: u32) -> &Clip {
        let (t, c) = self.find_clip(id).expect("clip exists");
        &self.tracks[t].clips[c]
    }

    pub fn span(&self, id: u32) -> (i64, i64, i64) {
        let c = self.clip(id);
        (c.start, c.len, c.source_in)
    }

    pub fn track_of(&self, id: u32) -> u32 {
        self.tracks[self.find_clip(id).unwrap().0].id
    }
}
