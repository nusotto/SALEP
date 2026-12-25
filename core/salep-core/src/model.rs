//! The project: a composition, a stack of tracks and the media they use.

use serde::{Deserialize, Serialize};

use crate::composition::Composition;
use crate::edit::{FAR_SAMPLE, MAX_SAMPLE};
use crate::magnet::gapless;
use crate::pose::{Key, Motion};
use crate::retime::{MAX_SPEED, MIN_SPEED, NORMAL_SPEED};
use crate::time::{FrameRate, SAMPLE_RATE};
use crate::transition::Transition;

/// What a track holds and what a clip shows.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Kind {
    #[default]
    Video,
    Image,
    Text,
    Audio,
}

impl Kind {
    /// Whether a track of this kind may hold a clip of kind `clip`.
    pub fn accepts(self, clip: Kind) -> bool {
        self == clip || (self.is_picture() && clip.is_picture())
    }

    pub fn is_picture(self) -> bool {
        matches!(self, Kind::Video | Kind::Image)
    }
}

/// Clip times are counted in the unit of their track: frames, or samples on an audio track.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Track {
    pub id: u32,
    pub kind: Kind,
    /// Counts tracks of the same kind, for labels such as "V2".
    pub number: u32,
    /// What the person calls it; empty for one that only has its label.
    #[serde(default, skip_serializing_if = "is_default")]
    pub name: String,
    pub visible: bool,
    pub locked: bool,
    pub muted: bool,
    /// Audio only: stay sample-accurate while the project quantizes to frames.
    pub subframe: bool,
    /// Sorted by start, never overlapping.
    pub clips: Vec<Clip>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Clip {
    pub id: u32,
    pub start: i64,
    pub len: i64,
    /// Where in the source it sets out, in the unit of the track.
    pub source_in: i64,
    /// How many units it is on from there where it begins. Always 0 at normal speed, where
    /// `source_in` moves instead.
    #[serde(default, skip_serializing_if = "is_default")]
    pub run: i64,
    /// How much of the source goes by, in thousandths; a still picture of it has 0.
    #[serde(default = "normal_speed", skip_serializing_if = "is_normal_speed")]
    pub speed: u32,
    pub content: Content,
    /// Where it is on the canvas, as long as there are no `keys`.
    pub placement: Placement,
    /// Sorted by time.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub keys: Vec<Key>,
    #[serde(default, skip_serializing_if = "is_default")]
    pub motion: Motion,
    #[serde(default, skip_serializing_if = "is_default")]
    pub crop: Crop,
    /// Left and right change places.
    #[serde(default, skip_serializing_if = "is_default")]
    pub mirror: bool,
    #[serde(default, skip_serializing_if = "is_default")]
    pub sound: Sound,
    /// How the picture passes over from the clip before, which this one then has to touch.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub transition: Option<Transition>,
}

impl Clip {
    /// One unit of `content` from its start, for a project to make something of.
    pub fn new(content: Content) -> Self {
        Self {
            id: 0,
            start: 0,
            len: 1,
            source_in: 0,
            run: 0,
            speed: NORMAL_SPEED,
            content,
            placement: Placement::default(),
            keys: Vec::new(),
            motion: Motion::default(),
            crop: Crop::default(),
            mirror: false,
            sound: Sound::default(),
            transition: None,
        }
    }

    pub fn end(&self) -> i64 {
        self.start + self.len
    }
}

pub(crate) fn is_default<T: Default + PartialEq>(value: &T) -> bool {
    *value == T::default()
}

fn normal_speed() -> u32 {
    NORMAL_SPEED
}

fn is_normal_speed(speed: &u32) -> bool {
    *speed == NORMAL_SPEED
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum Content {
    Media { asset: u32 },
    Text { style: TextStyle },
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Align {
    Start,
    #[default]
    Center,
    End,
}

#[derive(Clone, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TextStyle {
    pub text: String,
    /// Letter height in thousandths of the canvas height.
    pub size: u16,
    /// ARGB; an alpha of zero in `background` means no box.
    pub color: u32,
    pub background: u32,
    pub bold: bool,
    pub italic: bool,
    pub align: Align,
    /// The name of a built-in font; anything else is the device's own.
    #[serde(default, skip_serializing_if = "is_default")]
    pub font: String,
    /// How thick a line runs around the letters, in thousandths of their height.
    #[serde(default, skip_serializing_if = "is_default")]
    pub outline: u16,
    #[serde(default, skip_serializing_if = "is_default")]
    pub outline_color: u32,
    /// ARGB; an alpha of zero means none.
    #[serde(default, skip_serializing_if = "is_default")]
    pub shadow: u32,
}

/// Where a picture sits on the canvas, in thousandths: its centre, and its size relative to
/// fitting the canvas.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Placement {
    pub x: i32,
    pub y: i32,
    pub scale: i32,
    /// Clockwise, in tenths of a degree. More than a full turn is one that keys turn through.
    #[serde(default, skip_serializing_if = "is_default")]
    pub rotation: i32,
    /// In thousandths.
    #[serde(default = "opaque", skip_serializing_if = "is_opaque")]
    pub opacity: i32,
}

const OPAQUE: i32 = 1000;

fn opaque() -> i32 {
    OPAQUE
}

fn is_opaque(opacity: &i32) -> bool {
    *opacity == OPAQUE
}

impl Default for Placement {
    fn default() -> Self {
        Self { x: 500, y: 500, scale: 1000, rotation: 0, opacity: OPAQUE }
    }
}

impl Placement {
    /// The nearest that may be asked for.
    pub fn held(self) -> Self {
        Self {
            x: self.x.clamp(-1000, 2000),
            y: self.y.clamp(-1000, 2000),
            scale: self.scale.clamp(50, 8000),
            rotation: self.rotation.clamp(-36_000, 36_000),
            opacity: self.opacity.clamp(0, OPAQUE),
        }
    }
}

/// What is cut off each side of a picture as it stands upright, in thousandths of its size.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Crop {
    pub left: u16,
    pub top: u16,
    pub right: u16,
    pub bottom: u16,
}

impl Crop {
    /// At most this much goes, so that something is left.
    const MOST: u16 = 950;

    /// The nearest that may be asked for.
    pub fn held(self) -> Self {
        let (left, top) = (self.left.min(Self::MOST), self.top.min(Self::MOST));
        Self {
            left,
            top,
            right: self.right.min(Self::MOST - left),
            bottom: self.bottom.min(Self::MOST - top),
        }
    }

    /// How wide and how high the rest is, from 0 to 1.
    pub fn rest(self) -> (f32, f32) {
        let rest = |a: u16, b: u16| 1.0 - (a + b) as f32 / 1000.0;
        (rest(self.left, self.right), rest(self.top, self.bottom))
    }
}

/// How a clip sounds.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Sound {
    /// In thousandths of how loud the file is.
    pub volume: u16,
    /// How long it takes to come up and to die away, in samples of the timeline.
    pub fade_in: i64,
    pub fade_out: i64,
}

impl Default for Sound {
    fn default() -> Self {
        Self { volume: 1000, fade_in: 0, fade_out: 0 }
    }
}

impl Sound {
    /// The nearest that may be asked for.
    pub fn held(self) -> Self {
        let fade = |len: i64| len.clamp(0, 10 * SAMPLE_RATE);
        Self { volume: self.volume.min(2000), fade_in: fade(self.fade_in), fade_out: fade(self.fade_out) }
    }
}

/// A file the project refers to. SALEP never copies or alters it.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Asset {
    pub id: u32,
    pub kind: Kind,
    pub uri: String,
    pub name: String,
    pub duration_us: i64,
    pub width: u32,
    pub height: u32,
    /// Clockwise degrees the picture must be turned to stand upright.
    pub rotation: u16,
    pub has_audio: bool,
}

impl Asset {
    /// Length in the unit of the track that holds it; `None` when it can last forever.
    pub fn source_len(&self, rate: FrameRate) -> Option<i64> {
        match self.kind {
            Kind::Video => Some(rate.us_to_frames(self.duration_us).max(1)),
            Kind::Audio => Some(((self.duration_us as i128 * SAMPLE_RATE as i128 / 1_000_000) as i64).max(1)),
            Kind::Image | Kind::Text => None,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Project {
    pub name: String,
    pub composition: Composition,
    pub quantize: bool,
    /// The main track closes its gaps, and the other clips go along with it.
    #[serde(default, skip_serializing_if = "is_default")]
    pub magnet: bool,
    #[serde(default, skip_serializing_if = "is_default")]
    pub main: Option<u32>,
    /// Bottom to top: the index is the z-order.
    pub tracks: Vec<Track>,
    pub assets: Vec<Asset>,
    pub next_id: u32,
}

impl Project {
    pub fn new(name: impl Into<String>, composition: Composition) -> Self {
        Self {
            name: name.into(),
            composition,
            quantize: true,
            magnet: true,
            main: None,
            tracks: Vec::new(),
            assets: Vec::new(),
            next_id: 1,
        }
    }

    pub fn rate(&self) -> FrameRate {
        self.composition.rate()
    }

    pub(crate) fn new_id(&mut self) -> u32 {
        let id = self.next_id;
        self.next_id += 1;
        id
    }

    pub fn track(&self, id: u32) -> Option<&Track> {
        self.tracks.iter().find(|t| t.id == id)
    }

    /// The index of the main track, if there is one.
    pub fn main_track(&self) -> Option<usize> {
        self.tracks.iter().position(|t| Some(t.id) == self.main)
    }

    pub fn asset(&self, id: u32) -> Option<&Asset> {
        self.assets.iter().find(|a| a.id == id)
    }

    /// Indices of the track and the clip.
    pub fn find_clip(&self, id: u32) -> Option<(usize, usize)> {
        self.tracks
            .iter()
            .enumerate()
            .find_map(|(t, track)| track.clips.iter().position(|c| c.id == id).map(|c| (t, c)))
    }

    pub fn clip_kind(&self, clip: &Clip) -> Option<Kind> {
        match &clip.content {
            Content::Media { asset } => self.asset(*asset).map(|a| a.kind),
            Content::Text { .. } => Some(Kind::Text),
        }
    }

    /// How much source a clip has, in the unit of its track.
    pub fn source_len(&self, clip: &Clip) -> Option<i64> {
        match &clip.content {
            Content::Media { asset } => self.asset(*asset)?.source_len(self.rate()),
            Content::Text { .. } => None,
        }
    }

    /// Whether clips on `track` move and trim by samples instead of whole frames.
    pub fn sample_accurate(&self, track: &Track) -> bool {
        track.kind == Kind::Audio && (track.subframe || !self.quantize)
    }

    /// Converts a position in the unit of `track` to a sample.
    pub fn to_sample(&self, track: &Track, at: i64) -> i64 {
        if track.kind == Kind::Audio {
            at
        } else {
            self.rate().frame_to_sample(at)
        }
    }

    /// Checks everything editing relies on; used before trusting a stored project.
    pub fn validate(&self) -> Result<(), &'static str> {
        let mut ids: Vec<u32> = self.tracks.iter().map(|t| t.id).collect();
        ids.extend(self.assets.iter().map(|a| a.id));
        ids.extend(self.tracks.iter().flat_map(|t| t.clips.iter().map(|c| c.id)));
        let count = ids.len();
        ids.sort_unstable();
        ids.dedup();
        if ids.len() != count || ids.last().is_some_and(|&id| id >= self.next_id) {
            return Err("ids are not unique");
        }
        if self.main.is_some() {
            let main = self.main_track().map(|t| &self.tracks[t]);
            if !self.magnet || !main.is_some_and(|t| t.kind.is_picture() && gapless(&t.clips)) {
                return Err("the main track has gaps");
            }
        }
        for track in &self.tracks {
            let mut cursor = 0;
            for (i, clip) in track.clips.iter().enumerate() {
                let kind = self.clip_kind(clip).ok_or("clip without its media")?;
                if !track.kind.accepts(kind) {
                    return Err("clip on the wrong kind of track");
                }
                if clip.start < cursor {
                    return Err("clips overlap");
                }
                if clip.len < 1 || clip.len > FAR_SAMPLE || clip.start > FAR_SAMPLE {
                    return Err("clip length out of range");
                }
                if clip.speed != 0 && !(MIN_SPEED..=MAX_SPEED).contains(&clip.speed) {
                    return Err("speed out of range");
                }
                if !(0..=FAR_SAMPLE).contains(&clip.source_in) || clip.run.abs() > FAR_SAMPLE {
                    return Err("clip outside its source");
                }
                let inside = match (self.reach(clip), self.source_len(clip)) {
                    (Some(reach), _) => reach.back >= 0 && clip.len <= reach.ahead,
                    (None, Some(n)) => clip.source_in < n && clip.run == 0,
                    (None, None) => (clip.source_in, clip.run, clip.speed) == (0, 0, NORMAL_SPEED),
                };
                if !inside {
                    return Err("clip outside its source");
                }
                if clip.sound != clip.sound.held() {
                    return Err("sound out of range");
                }
                if clip.crop != clip.crop.held() {
                    return Err("nothing left of a picture");
                }
                if clip.keys.iter().any(|k| k.at.abs() > FAR_SAMPLE)
                    || !clip.keys.is_sorted_by(|a, b| a.at < b.at)
                {
                    return Err("keys out of order");
                }
                let Motion { enter, leave, cycle } = clip.motion;
                let lens = [enter.map(|m| m.len), leave.map(|m| m.len), cycle.map(|c| c.len)];
                if lens.iter().flatten().any(|len| !(1..=MAX_SAMPLE).contains(len))
                    || cycle.is_some_and(|c| !(0..c.len).contains(&c.from))
                {
                    return Err("motion out of range");
                }
                if let Some(transition) = clip.transition {
                    if track.kind == Kind::Audio || !track.touches(i) {
                        return Err("transition without a cut");
                    }
                    if !(1..=MAX_SAMPLE).contains(&transition.len) {
                        return Err("transition length out of range");
                    }
                }
                cursor = clip.end();
            }
        }
        Ok(())
    }

    /// Frames needed to reach the end of the last clip.
    pub fn duration_frames(&self) -> i64 {
        let end = |t: &Track| {
            let end = t.clips.last().map_or(0, Clip::end);
            if t.kind == Kind::Audio {
                self.rate().sample_to_frame_ceil(end)
            } else {
                end
            }
        };
        self.tracks.iter().map(end).max().unwrap_or(0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::time::FrameRate;

    #[test]
    fn pictures_share_tracks_but_text_and_audio_do_not() {
        use Kind::*;
        let table = [
            (Video, [true, true, false, false]),
            (Image, [true, true, false, false]),
            (Text, [false, false, true, false]),
            (Audio, [false, false, false, true]),
        ];
        for (track, expected) in table {
            for (clip, ok) in [Video, Image, Text, Audio].into_iter().zip(expected) {
                assert_eq!(track.accepts(clip), ok, "{clip:?} on {track:?}");
            }
        }
    }

    #[test]
    fn source_length_is_whole_project_units() {
        let ntsc = FrameRate::new(30_000, 1001).unwrap();
        let mut asset = Asset { kind: Kind::Video, duration_us: 1_000_000, ..Asset::default() };
        assert_eq!(asset.source_len(ntsc), Some(29));
        asset.kind = Kind::Audio;
        assert_eq!(asset.source_len(ntsc), Some(48_000));
        asset.kind = Kind::Image;
        assert_eq!(asset.source_len(ntsc), None);
    }
}
