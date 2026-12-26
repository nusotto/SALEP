//! What to draw and what to play at a given moment. Preview and export both work from this.

use crate::model::{Clip, Content, Crop, Kind, Project, TextStyle, Track};
use crate::pick::HARDLY_ANYTHING_US;
use crate::pose::{pose, Pose};
use crate::retime::NORMAL_SPEED;
use crate::stretch::LEEWAY;
use crate::time::SAMPLE_RATE;
use crate::transition::TransitionKind;

#[derive(Clone, Debug, PartialEq)]
pub struct Layer {
    pub clip: u32,
    pub source: LayerSource,
    pub pose: Pose,
    pub crop: Crop,
    pub mirror: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub enum LayerSource {
    /// Show the newest source frame due at `target_us`.
    Video {
        asset: u32,
        target_us: i64,
    },
    Image {
        asset: u32,
    },
    Text(TextStyle),
}

/// What a track shows in one frame.
#[derive(Clone, Debug, PartialEq)]
pub enum Drawn {
    One(Layer),
    /// On the way from one clip to the next. `at` runs from 0, only the old one, to 1.
    Passing {
        from: Layer,
        to: Layer,
        kind: TransitionKind,
        at: f32,
    },
}

impl Drawn {
    pub fn layers(&self) -> impl Iterator<Item = &Layer> {
        let (first, second) = match self {
            Drawn::One(layer) => (layer, None),
            Drawn::Passing { from, to, .. } => (from, Some(to)),
        };
        std::iter::once(first).chain(second)
    }
}

/// Everything visible in a project frame, bottom to top.
pub fn layers(p: &Project, frame: i64) -> Vec<Drawn> {
    pictures(p).filter_map(|track| drawn(p, track, frame)).collect()
}

fn pictures(p: &Project) -> impl Iterator<Item = &Track> {
    p.tracks.iter().filter(|t| t.visible && t.kind != Kind::Audio)
}

fn drawn(p: &Project, track: &Track, frame: i64) -> Option<Drawn> {
    // The cut may still be ahead or already behind.
    let next = track.clips.partition_point(|c| c.start <= frame);
    for cut in [next, next.saturating_sub(1)] {
        let Some(passage) = track.passage(cut) else { continue };
        if let Some(at) = passage.at(frame) {
            let from = layer(p, track, cut - 1, frame)?;
            let to = layer(p, track, cut, frame)?;
            return Some(Drawn::Passing { from, to, kind: passage.kind, at });
        }
    }
    let i = next.checked_sub(1)?;
    (frame < track.clips[i].end()).then(|| layer(p, track, i, frame)).flatten().map(Drawn::One)
}

fn layer(p: &Project, track: &Track, i: usize, frame: i64) -> Option<Layer> {
    let clip = &track.clips[i];
    let source = match &clip.content {
        Content::Text { style } => LayerSource::Text(style.clone()),
        Content::Media { asset } => match p.asset(*asset)?.kind {
            Kind::Video => LayerSource::Video { asset: *asset, target_us: source_time(p, clip, frame) },
            Kind::Image => LayerSource::Image { asset: *asset },
            _ => return None,
        },
    };
    let Clip { id, crop, mirror, .. } = *clip;
    Some(Layer { clip: id, source, pose: pose(track, i, frame), crop, mirror })
}

/// A transition shows clips beyond their ends. Where the source has nothing more, its first or
/// last picture stands still.
fn source_time(p: &Project, clip: &Clip, frame: i64) -> i64 {
    let k = frame - clip.start;
    let k = p.reach(clip).map_or(k, |r| k.clamp(-r.back, r.ahead - 1));
    p.rate().thousandths_to_us(clip.position(k))
}

/// A clip that is about to come into the picture.
#[derive(Clone, Debug, PartialEq)]
pub struct Arrival {
    /// Its first frame.
    pub at: i64,
    /// What it shows there.
    pub layer: Layer,
    /// How it comes in. Unless that is a plain cut, the clip before stays on for a while.
    pub kind: Option<TransitionKind>,
    /// The clip before, if whoever has decoded that one is as good as there, as after a split.
    pub follows: Option<u32>,
}

/// The clips that come into the picture within the next `within` frames, so that they can be
/// ready in time. The nearest comes first.
pub fn upcoming(p: &Project, frame: i64, within: i64) -> Vec<Arrival> {
    let mut soon = Vec::new();
    for track in pictures(p) {
        let next = track.clips.partition_point(|c| c.start <= frame);
        for (i, clip) in track.clips.iter().enumerate().skip(next) {
            let passage = track.passage(i);
            let first = passage.map_or(clip.start, |t| t.start);
            if first > frame + within {
                break;
            }
            if first > frame {
                let kind = passage.map(|t| t.kind);
                let follows = if kind.is_none() { follows(p, track, i) } else { None };
                soon.extend(layer(p, track, i, first).map(|layer| Arrival {
                    at: first,
                    layer,
                    kind,
                    follows,
                }));
            }
        }
    }
    soon.sort_by_key(|arrival| arrival.at);
    soon
}

/// The clip before, if clip `i` goes on in the same file as good as where that one ends.
fn follows(p: &Project, track: &Track, i: usize) -> Option<u32> {
    let (before, clip) = (&track.clips[i.checked_sub(1)?], &track.clips[i]);
    let same_file = matches!(clip.content, Content::Media { .. }) && before.content == clip.content;
    let left_out = source_time(p, clip, clip.start) - source_time(p, before, before.end());
    (same_file && (0..=HARDLY_ANYTHING_US).contains(&left_out)).then_some(before.id)
}

/// A rectangle in canvas pixels, turned about its centre by so many degrees clockwise.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Quad {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
    pub turn: f32,
}

impl Quad {
    /// Divides the size around the same centre, for pictures drawn finer than they are shown.
    pub fn shrink(self, by: f32) -> Self {
        let (w, h) = (self.w / by, self.h / by);
        Self { x: self.x + (self.w - w) / 2.0, y: self.y + (self.h - h) / 2.0, w, h, turn: self.turn }
    }
}

/// Fits what is left of a picture inside the canvas, then puts it where it belongs.
pub fn fit(canvas: (u32, u32), content: (u32, u32), rotation: u16, crop: Crop, pose: Pose) -> Quad {
    let (w, h) = if rotation % 180 == 90 { (content.1, content.0) } else { content };
    let rest = crop.rest();
    let (w, h) = (w.max(1) as f32 * rest.0, h.max(1) as f32 * rest.1);
    let scale = (canvas.0 as f32 / w).min(canvas.1 as f32 / h);
    centred(canvas, w * scale, h * scale, pose)
}

/// Places a picture that is already at canvas scale, such as rendered text.
pub fn place(canvas: (u32, u32), size: (u32, u32), pose: Pose) -> Quad {
    centred(canvas, size.0 as f32, size.1 as f32, pose)
}

fn centred(canvas: (u32, u32), w: f32, h: f32, p: Pose) -> Quad {
    let (w, h) = (w * p.scale / 1000.0, h * p.scale / 1000.0);
    let x = canvas.0 as f32 * p.x / 1000.0 - w / 2.0;
    let y = canvas.1 as f32 * p.y / 1000.0 - h / 2.0;
    Quad { x, y, w, h, turn: p.turn }
}

/// Where a clip was put on the canvas for sample `at`, whatever its motion makes of that. How large
/// `text` is only the one who draws it knows.
pub fn outline(p: &Project, clip: u32, at: i64, text: (u32, u32)) -> Option<Quad> {
    let pose = p.placement_at(clip, at)?.into();
    let (t, c) = p.find_clip(clip)?;
    let clip = &p.tracks[t].clips[c];
    let canvas = p.composition.size();
    Some(match clip.content {
        Content::Text { .. } => place(canvas, text, pose),
        Content::Media { asset } => {
            let asset = p.asset(asset)?;
            fit(canvas, (asset.width, asset.height), asset.rotation, clip.crop, pose)
        }
    })
}

/// A stretch of sound, in samples.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Segment {
    pub clip: u32,
    pub asset: u32,
    pub start: i64,
    pub len: i64,
    /// Where in the source it sets out.
    pub source_in: i64,
    /// How much of the source goes by, in thousandths.
    pub speed: u32,
    /// How long it has run from there where it begins. Always 0 at normal speed.
    pub lead: i64,
    /// In thousandths.
    pub volume: u16,
    /// How long it takes to come up, and to die away before its end.
    pub fade_in: i64,
    pub fade_out: i64,
}

impl Segment {
    pub fn end(&self) -> i64 {
        self.start + self.len
    }

    /// Which source sample is due `k` samples after the start.
    pub fn source_at(&self, k: i64) -> i64 {
        self.source_in + ((self.lead + k) * self.speed as i64).div_euclid(1000)
    }

    /// Which source sample the mixer asks for first when this sets in.
    pub fn first_read(&self) -> i64 {
        let begin = self.source_at(0);
        if self.speed == NORMAL_SPEED {
            begin
        } else {
            (begin - LEEWAY).max(0)
        }
    }

    /// How long `source` samples last.
    fn lasting(&self, source: i64) -> i64 {
        (source.max(0) * 1000).div_euclid(self.speed as i64)
    }

    /// Begins `by` samples earlier.
    fn reach_back(&mut self, by: i64) {
        self.start -= by;
        self.len += by;
        if self.speed == NORMAL_SPEED {
            self.source_in -= by;
        } else {
            self.lead -= by;
        }
    }
}

/// Everything audible: sound clips and the sound of video clips, without muted tracks. Clips that
/// continue each other, as after a split, come back as one segment. During a transition the sound
/// of one clip fades into that of the next.
pub fn segments(p: &Project) -> Vec<Segment> {
    let mut all: Vec<Segment> = Vec::new();
    for track in p.tracks.iter().filter(|t| !t.muted) {
        // Where the sound of the clip before is, if it has any.
        let mut previous = None;
        for (i, clip) in track.clips.iter().enumerate() {
            let mut before = previous.and_then(|at: usize| all.get_mut(at));
            let mut segment = sound_of(p, track, clip).filter(|s| s.volume > 0);
            if let (Some(last), Some(next)) = (&mut before, &segment) {
                if continues(last, next) {
                    last.len += next.len;
                    last.fade_out = next.fade_out;
                    continue;
                }
            }
            if let Some(passage) = track.passage(i) {
                let cut = p.to_sample(track, clip.start);
                let (from, to) = (p.to_sample(track, passage.start), p.to_sample(track, passage.end));
                if let Some(last) = before {
                    let more = last.lasting(sound_len(p, last.asset) - last.source_at(last.len));
                    let more = more.min(to - cut);
                    last.len += more;
                    last.fade_out = longer(last.fade_out, more, last.end() - from);
                }
                if let Some(next) = &mut segment {
                    let more = next.lasting(next.source_at(0)).min(cut - from);
                    next.reach_back(more);
                    next.fade_in = longer(next.fade_in, more, to - next.start);
                }
            }
            previous = segment.map(|segment| {
                all.push(segment);
                all.len() - 1
            });
        }
    }
    all
}

/// The sounds that set in after `at`, and within so many samples. One that goes on where another
/// ends, as after a split, is no new sound.
pub fn starting(segments: &[Segment], at: i64, within: i64) -> impl Iterator<Item = &Segment> {
    let goes_on = move |next: &Segment| {
        let ends_there = |s: &Segment| {
            (s.asset, s.speed, s.end(), s.source_at(s.len))
                == (next.asset, NORMAL_SPEED, next.start, next.first_read())
        };
        next.speed == NORMAL_SPEED && segments.iter().any(ends_there)
    };
    segments.iter().filter(move |s| s.start > at && s.start <= at + within && !goes_on(s))
}

/// A fade of its own goes on into what a transition adds to a clip. The longer one counts.
fn longer(own: i64, more: i64, passage: i64) -> i64 {
    if own > 0 {
        passage.max(own + more)
    } else {
        passage
    }
}

/// How much sound a file has, in samples.
fn sound_len(p: &Project, asset: u32) -> i64 {
    p.asset(asset).map_or(0, |a| (a.duration_us as i128 * SAMPLE_RATE as i128 / 1_000_000) as i64)
}

fn continues(a: &Segment, b: &Segment) -> bool {
    let goes_on = if a.speed == NORMAL_SPEED {
        a.source_in + a.len == b.source_in
    } else {
        a.source_in == b.source_in && a.lead + a.len == b.lead
    };
    (a.asset, a.speed, a.volume, a.end(), a.fade_out, 0)
        == (b.asset, b.speed, b.volume, b.start, 0, b.fade_in)
        && goes_on
}

/// What of a clip is heard, unless it is silent by nature.
pub(crate) fn sound_of(p: &Project, track: &Track, clip: &Clip) -> Option<Segment> {
    let Content::Media { asset: id } = clip.content else { return None };
    let Clip { speed, sound, .. } = *clip;
    let asset = p.asset(id)?;
    if speed == 0 {
        return None;
    }
    let (start, end) = (p.to_sample(track, clip.start), p.to_sample(track, clip.end()));
    let normal = speed == NORMAL_SPEED;
    let (source_in, lead) = match asset.kind {
        Kind::Audio => (clip.source_in, clip.run),
        // Measured from where the source would begin on the timeline, or the clip if it had never
        // been cut, so that the pieces of a split clip agree on every sample.
        Kind::Video if asset.has_audio && normal => {
            (start - p.rate().frame_to_sample(clip.start - clip.source_in), 0)
        }
        Kind::Video if asset.has_audio => {
            let set_out = p.rate().frame_to_sample(clip.start - clip.run);
            (p.rate().frame_to_sample(clip.source_in), start - set_out)
        }
        _ => return None,
    };
    let len = end - start;
    let (mut fade_in, mut fade_out) = (sound.fade_in, sound.fade_out);
    if fade_in + fade_out > len {
        fade_in = len * fade_in / (fade_in + fade_out);
        fade_out = len - fade_in;
    }
    let volume = sound.volume;
    Some(Segment { clip: clip.id, asset: id, start, len, source_in, speed, lead, volume, fade_in, fade_out })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::edit::{Command::*, TrackFlag};
    use crate::model::{Asset, Kind, Placement};
    use crate::pose::{Cycle, CycleKind, Motion};
    use crate::testkit::*;
    use crate::time::FrameRate;
    use crate::transition::Transition;

    /// The clips in the picture, bottom to top and from old to new.
    fn ids(p: &Project, frame: i64) -> Vec<u32> {
        layers(p, frame).iter().flat_map(Drawn::layers).map(|l| l.clip).collect()
    }

    /// Two clips of a two second video that meet at frame 30, with a transition of `len` frames.
    /// `spare` frames were cut off the end of the first and the start of the second.
    fn meeting(spare: i64, len: i64) -> (Project, u32, u32) {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, ((30 + spare) * 100_000 + 2) / 3);
        let w = p.add_asset(Kind::Video, 2_000_000);
        let t = p.add_track(Kind::Video);
        let a = p.put(v, t, 0);
        p.run(TrimEnd { clip: a, at: p.at(30) }).unwrap();
        let b = p.put(w, t, p.at(90));
        p.run(TrimStart { clip: b, at: p.at(90 + spare) }).unwrap();
        p.run(MoveClip { clip: b, track: t, at: p.at(30) }).unwrap();
        let transition = Some(Transition { kind: TransitionKind::Spin, len });
        p.run(SetTransition { clip: b, transition }).unwrap();
        assert_eq!((p.span(a), p.span(b)), ((0, 30, 0), (30, 60 - spare, spare)));
        (p, a, b)
    }

    /// The source frames of both clips and how far the transition has got.
    fn passing(p: &Project, frame: i64) -> Option<(i64, i64, f32)> {
        let source_frame = |l: &Layer| match l.source {
            LayerSource::Video { target_us, .. } => (target_us * 3 + 99_999) / 100_000,
            _ => panic!("no video"),
        };
        match &layers(p, frame)[..] {
            [Drawn::One(_)] => None,
            [Drawn::Passing { from, to, kind: TransitionKind::Spin, at }] => {
                Some((source_frame(from), source_frame(to), *at))
            }
            other => panic!("{other:?}"),
        }
    }

    #[test]
    fn a_transition_runs_on_into_what_was_cut_off() {
        let (p, a, b) = meeting(20, 9);
        assert_eq!(
            (ids(&p, 25), ids(&p, 26), ids(&p, 34), ids(&p, 35)),
            (vec![a], vec![a, b], vec![a, b], vec![b])
        );
        for i in 0..9 {
            let (from, to, at) = passing(&p, 26 + i).unwrap();
            // The new clip began at source frame 20 and shows four frames from before that.
            assert_eq!((from, to), (26 + i, 16 + i));
            assert!((at - (i + 1) as f32 / 10.0).abs() < 1e-6);
        }
    }

    #[test]
    fn a_transition_freezes_where_the_source_ends() {
        let (p, ..) = meeting(0, 6);
        let frames: Vec<_> = (27..33).map(|f| passing(&p, f).unwrap()).map(|(a, b, _)| (a, b)).collect();
        assert_eq!(frames, [(27, 0), (28, 0), (29, 0), (29, 0), (29, 1), (29, 2)]);
        let (p, ..) = meeting(2, 10);
        let frames: Vec<_> = (25..35).map(|f| passing(&p, f).unwrap()).map(|(a, b, _)| (a, b)).collect();
        assert_eq!(frames[..5], [(25, 0), (26, 0), (27, 0), (28, 0), (29, 1)]);
        assert_eq!(frames[5..], [(30, 2), (31, 3), (31, 4), (31, 5), (31, 6)]);
    }

    #[test]
    fn a_clip_that_fades_in_is_upcoming_earlier() {
        let (p, _, b) = meeting(20, 10);
        let soon = |frame| upcoming(&p, frame, 5);
        assert!(soon(19).is_empty());
        for frame in 20..25 {
            let [arrival] = &soon(frame)[..] else { panic!("frame {frame}") };
            assert_eq!((arrival.layer.clip, arrival.kind), (b, Some(TransitionKind::Spin)));
            // Its first picture comes from before the cut.
            assert_eq!(arrival.layer.source, LayerSource::Video { asset: 2, target_us: 500_000 });
        }
        assert!(soon(25).is_empty(), "on screen already");
    }

    #[test]
    fn titles_and_pictures_pass_over_too() {
        let mut p = project(fps(30));
        let first = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        let track = Some(p.track_of(first));
        let second = p.run(InsertText { style: style("b"), track, at: p.at(90) }).unwrap().unwrap();
        let transition = Some(Transition { kind: TransitionKind::Melt, len: 4 });
        p.run(SetTransition { clip: second, transition }).unwrap();
        assert_eq!(ids(&p, 89), [first, second]);
        assert_eq!(ids(&p, 92), [second]);
    }

    #[test]
    fn sound_passes_over_with_the_picture() {
        let (p, a, b) = meeting(20, 10);
        let [x, y] = &segments(&p)[..] else { panic!() };
        // From frame 25 to frame 35, both ways.
        assert_eq!((x.clip, x.start, x.end(), x.source_in), (a, 0, 35 * 1600, 0));
        assert_eq!((x.fade_in, x.fade_out), (0, 16_000));
        assert_eq!((y.clip, y.start, y.end(), y.source_in), (b, 25 * 1600, 70 * 1600, 15 * 1600));
        assert_eq!((y.fade_in, y.fade_out), (16_000, 0));
    }

    #[test]
    fn sound_without_anything_to_spare_fades_until_it_ends() {
        let (p, ..) = meeting(0, 10);
        let [x, y] = &segments(&p)[..] else { panic!() };
        assert_eq!((x.end(), x.fade_out), (30 * 1600, 5 * 1600));
        assert_eq!((y.start, y.source_in, y.fade_in), (30 * 1600, 0, 5 * 1600));
        let (p, ..) = meeting(2, 10);
        let [x, y] = &segments(&p)[..] else { panic!() };
        assert_eq!((x.end(), x.fade_out), (32 * 1600, 7 * 1600));
        assert_eq!((y.start, y.source_in, y.fade_in), (28 * 1600, 0, 7 * 1600));
    }

    #[test]
    fn sound_that_goes_on_is_not_faded() {
        let mut p = project(ntsc());
        let v = p.add_asset(Kind::Video, 4_000_000);
        let t = p.add_track(Kind::Video);
        let clip = p.put(v, t, 0);
        let whole = segments(&p);
        let right = p.run(Split { clip, at: p.at(50) }).unwrap().unwrap();
        let transition = Some(Transition { kind: TransitionKind::PushUp, len: 20 });
        p.run(SetTransition { clip: right, transition }).unwrap();
        assert_eq!(segments(&p), whole);
    }

    #[test]
    fn sound_does_not_reach_over_a_whole_clip() {
        // The picture in the middle lasts one frame, just as long as the first sound runs on.
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 2_000_000);
        let i = p.add_asset(Kind::Image, 0);
        let t = p.add_track(Kind::Video);
        let a = p.put(v, t, 0);
        p.run(TrimEnd { clip: a, at: p.at(30) }).unwrap();
        let still = p.put(i, t, p.at(30));
        p.run(TrimEnd { clip: still, at: p.at(31) }).unwrap();
        let b = p.put(v, t, p.at(31));
        p.run(SetTransition {
            clip: still,
            transition: Some(Transition { kind: TransitionKind::Blur, len: 9 }),
        })
        .unwrap();
        let first = segments(&p)[0];
        assert_eq!((first.end(), first.fade_out), (31 * 1600, 1600));
        p.run(SetTransition { clip: b, transition: Some(Transition { kind: TransitionKind::Blur, len: 9 }) })
            .unwrap();
        assert_eq!(segments(&p)[0], first);
    }

    #[test]
    fn sound_fades_beside_a_silent_picture() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 1_000_000);
        let i = p.add_asset(Kind::Image, 0);
        let t = p.add_track(Kind::Video);
        p.put(i, t, 0);
        p.put(v, t, p.at(90));
        p.put(i, t, p.at(120));
        let transition = Some(Transition { kind: TransitionKind::Blur, len: 10 });
        p.run(SetTransitions { track: t, transition }).unwrap();
        let [s] = &segments(&p)[..] else { panic!() };
        assert_eq!((s.start, s.end()), (90 * 1600, 120 * 1600));
        assert_eq!((s.fade_in, s.fade_out), (8000, 8000));
    }

    #[test]
    fn layers_follow_track_order() {
        let mut p = project(ntsc());
        let v = p.add_asset(Kind::Video, 5_000_000);
        let i = p.add_asset(Kind::Image, 0);
        let clip = p.run(InsertMedia { asset: v, track: None, at: 0, over: false }).unwrap().unwrap();
        p.run(TrimStart { clip, at: p.at(3) }).unwrap();
        let pic = p.run(InsertMedia { asset: i, track: None, at: 0, over: false }).unwrap().unwrap();
        let title = p.run(InsertText { style: style("t"), track: None, at: 0 }).unwrap().unwrap();
        assert_eq!(ids(&p, 2), [pic, title]);
        assert_eq!(ids(&p, 10), [clip, pic, title]);
        p.run(MoveTrack { track: p.track_of(title), to: 0 }).unwrap();
        assert_eq!(ids(&p, 10), [title, clip, pic]);
        // Frame 10 of the timeline shows frame 10 of the source: three were cut, three are empty.
        let Drawn::One(Layer { source, .. }) = &layers(&p, 10)[1] else { panic!() };
        assert_eq!(*source, LayerSource::Video { asset: v, target_us: 333_666 });
        p.run(SetTrack { track: p.track_of(pic), flag: TrackFlag::Visible, on: false }).unwrap();
        assert_eq!(ids(&p, 10), [title, clip]);
        p.run(SetTrack { track: p.track_of(clip), flag: TrackFlag::Muted, on: true }).unwrap();
        assert_eq!(ids(&p, 10), [title, clip], "mute is about sound only");
        assert!(ids(&p, 5000).is_empty());
    }

    #[test]
    fn clip_end_is_exclusive() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 1_000_000);
        let t = p.add_track(Kind::Video);
        let (a, b) = (p.put(v, t, 0), p.put(v, t, p.at(30)));
        assert_eq!(ids(&p, 29), [a]);
        assert_eq!(ids(&p, 30), [b]);
        assert_eq!(layers(&p, 60), []);
    }

    #[test]
    fn upcoming_lists_the_next_cuts() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 1_000_000);
        let t = p.add_track(Kind::Video);
        p.put(v, t, 0);
        let b = p.put(v, t, p.at(30));
        p.run(TrimStart { clip: b, at: p.at(36) }).unwrap();
        let i = p.add_asset(Kind::Image, 0);
        let still = p.add_track(Kind::Image);
        let c = p.put(i, still, p.at(34));
        let clips =
            |frame, within| upcoming(&p, frame, within).iter().map(|a| a.layer.clip).collect::<Vec<_>>();
        assert!(clips(10, 15).is_empty());
        assert_eq!(clips(21, 15), [c, b], "the nearest first, whichever track it is on");
        assert_eq!(clips(34, 15), [b]);
        assert!(clips(36, 15).is_empty());
        // Ready for its first frame, which is not the first one of the file.
        let soon = &upcoming(&p, 35, 1)[0];
        assert_eq!(soon.layer.source, LayerSource::Video { asset: v, target_us: 200_000 });
        assert_eq!((soon.at, soon.kind, soon.follows), (36, None, None));
    }

    #[test]
    fn a_clip_follows_the_one_before_if_hardly_anything_is_missing() {
        // The first clip ends with frame 39 of a film with twenty a second. The second begins at
        // frame `from` of the same or another one.
        let two = |same: bool, from: i64| {
            let mut p = project(fps(20));
            let v = p.add_asset(Kind::Video, 10_000_000);
            let w = p.add_asset(Kind::Video, 10_000_000);
            let t = p.add_track(Kind::Video);
            let a = p.put(v, t, 0);
            p.run(TrimEnd { clip: a, at: p.at(40) }).unwrap();
            let b = p.put(if same { v } else { w }, t, p.at(300));
            p.run(TrimStart { clip: b, at: p.at(300 + from) }).unwrap();
            p.run(MoveClip { clip: b, track: t, at: p.at(40) }).unwrap();
            (p, a, b)
        };
        let follows = |p: &Project, a: u32, b: u32| {
            let [soon] = &upcoming(p, 25, 20)[..] else { panic!("only one comes") };
            assert_eq!(soon.layer.clip, b);
            assert!(soon.follows.is_none_or(|before| before == a));
            soon.follows.is_some()
        };
        for (same, from, expected) in [
            (true, 40, true),
            (true, 43, true),
            (true, 44, false),
            (true, 39, false),
            (true, 0, false),
            (false, 40, false),
        ] {
            let (p, a, b) = two(same, from);
            assert_eq!(follows(&p, a, b), expected, "from {from} of the same film: {same}");
        }
        // The one before stays in the picture for a while.
        let (mut p, a, b) = two(true, 40);
        let transition = Some(Transition { kind: TransitionKind::Spin, len: 10 });
        p.run(SetTransition { clip: b, transition }).unwrap();
        assert!(!follows(&p, a, b));
        // Twice as fast it ends earlier, but with the same frame.
        let (mut p, a, b) = two(true, 40);
        p.run(SetSpeed { clip: a, speed: 2000 }).unwrap();
        assert_eq!(p.span(a), (0, 20, 0));
        assert!(follows(&p, a, b));
    }

    fn rect(x: f32, y: f32, w: f32, h: f32) -> Quad {
        Quad { x, y, w, h, turn: 0.0 }
    }

    #[test]
    fn portrait_video_fits_upright() {
        let (all, whole) = (Crop::default(), Pose::from(Placement::default()));
        assert_eq!(fit((1080, 1920), (1920, 1080), 90, all, whole), rect(0.0, 0.0, 1080.0, 1920.0));
        assert_eq!(fit((1920, 1080), (1920, 1080), 0, all, whole), rect(0.0, 0.0, 1920.0, 1080.0));
        // A portrait clip on a landscape canvas keeps its shape between two bars.
        assert_eq!(fit((1920, 1080), (1920, 1080), 270, all, whole), rect(656.25, 0.0, 607.5, 1080.0));
        let corner = Placement { x: 250, y: 250, scale: 500, ..Placement::default() };
        assert_eq!(fit((1920, 1080), (640, 360), 0, all, corner.into()), rect(0.0, 0.0, 960.0, 540.0));
    }

    #[test]
    fn what_a_crop_leaves_fits_the_canvas() {
        let whole = Pose::from(Placement::default());
        // The middle half of a wide picture is as high as before and half as wide.
        let crop = Crop { left: 250, right: 250, ..Crop::default() };
        assert_eq!(fit((1920, 1080), (1920, 1080), 0, crop, whole), rect(480.0, 0.0, 960.0, 1080.0));
        // Sides are those of the upright picture.
        let crop = Crop { top: 500, ..Crop::default() };
        assert_eq!(fit((1000, 1000), (1000, 500), 90, crop, whole), rect(0.0, 0.0, 1000.0, 1000.0));
        let turned = Placement { rotation: 300, ..Placement::default() };
        assert_eq!(fit((1920, 1080), (1920, 1080), 0, Crop::default(), turned.into()).turn, 30.0);
    }

    #[test]
    fn the_outline_is_where_a_clip_was_put() {
        let mut p = project(fps(30));
        let asset = Asset {
            kind: Kind::Video,
            duration_us: 1_000_000,
            width: 1920,
            height: 1080,
            rotation: 90,
            ..Asset::default()
        };
        let v = p.run(AddAsset { asset }).unwrap().unwrap();
        let film = p.run(InsertMedia { asset: v, track: None, at: 0, over: false }).unwrap().unwrap();
        assert_eq!(outline(&p, film, 0, (0, 0)), Some(rect(656.25, 0.0, 607.5, 1080.0)));
        // Where the keys take it, but not where it swings on its way.
        let cycle = Some(Cycle { kind: CycleKind::Swing, len: 10, from: 0 });
        p.run(SetMotion { clip: film, motion: Motion { cycle, ..Motion::default() } }).unwrap();
        for (f, x) in [(0, 0), (20, 1000)] {
            p.run(SetKey { clip: film, at: p.at(f), on: true }).unwrap();
            let placement = Placement { x, rotation: 900, ..Placement::default() };
            p.run(SetPlacement { clip: film, placement, at: p.at(f) }).unwrap();
        }
        let half_way = outline(&p, film, p.at(10), (0, 0)).unwrap();
        assert_eq!(half_way, Quad { turn: 90.0, ..rect(656.25, 0.0, 607.5, 1080.0) });
        // Text is as large as it was drawn.
        let title = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        assert_eq!(outline(&p, title, 0, (200, 80)), Some(rect(860.0, 500.0, 200.0, 80.0)));
        let sound = p.add_asset(Kind::Audio, 1_000_000);
        let sound = p.run(InsertMedia { asset: sound, track: None, at: 0, over: false }).unwrap().unwrap();
        assert_eq!((outline(&p, sound, 0, (1, 1)), outline(&p, 999, 0, (1, 1))), (None, None));
    }

    #[test]
    fn text_keeps_its_own_size() {
        let low = Pose::from(Placement { y: 900, ..Placement::default() });
        let q = place((1000, 1000), (300, 100), low);
        assert_eq!(q, rect(350.0, 850.0, 300.0, 100.0));
        let fine = place((1000, 1000), (600, 200), low);
        assert_eq!(fine.shrink(2.0), q, "drawn with twice the detail, it looks the same");
    }

    #[test]
    fn sounds_that_set_in_soon_are_known() {
        let sound = |clip: u32, start: i64, source_in: i64| {
            let (asset, len, speed, lead) = (1, 1000, 1000, 0);
            Segment { clip, asset, start, len, source_in, speed, lead, volume: 500, fade_in: 0, fade_out: 0 }
        };
        let soon = |segments: &[Segment], at: i64| -> Vec<u32> {
            starting(segments, at, 500).map(|s| s.clip).collect()
        };
        let apart = [sound(1, 0, 0), sound(2, 2000, 7000), sound(3, 2000, 0)];
        for (at, expected) in
            [(-1, &[1][..]), (0, &[]), (1499, &[]), (1500, &[2, 3]), (1999, &[2, 3]), (2000, &[])]
        {
            assert_eq!(soon(&apart, at), expected, "from {at}");
        }
        // The second goes on where the first ends, the third does not.
        let next = [sound(1, 0, 0), sound(2, 1000, 1000), sound(3, 1000, 1001)];
        assert_eq!(soon(&next, 900), [3]);
        let other = [sound(1, 0, 0), Segment { asset: 2, ..sound(2, 1000, 1000) }];
        assert_eq!(soon(&other, 900), [2]);
        // At another speed every sound has a beginning of its own.
        let faster = [sound(1, 0, 0), Segment { speed: 2000, ..sound(2, 1000, 1000) }];
        assert_eq!(soon(&faster, 900), [2]);
    }

    #[test]
    fn split_video_sound_is_one_seamless_segment() {
        for rate in FrameRate::PRESETS {
            let mut p = project(rate);
            let v = p.add_asset(Kind::Video, 10_000_000);
            let t = p.add_track(Kind::Video);
            let mut clip = p.put(v, t, p.at(7));
            p.run(TrimStart { clip, at: p.at(11) }).unwrap();
            let whole = segments(&p);
            for f in [50, 51, 88, 149] {
                clip = p.run(Split { clip, at: p.at(f) }).unwrap().unwrap();
            }
            assert_eq!(segments(&p), whole);
            assert_eq!(whole.len(), 1);
            assert_eq!(whole[0].start, p.at(11));
        }
    }

    #[test]
    fn sound_follows_mute_and_ignores_visibility() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 1_000_000);
        let a = p.add_asset(Kind::Audio, 1_000_000);
        let i = p.add_asset(Kind::Image, 0);
        let clip = p.run(InsertMedia { asset: v, track: None, at: p.at(3), over: false }).unwrap().unwrap();
        let sound = p.run(InsertMedia { asset: a, track: None, at: 0, over: false }).unwrap().unwrap();
        p.run(InsertMedia { asset: i, track: None, at: 0, over: false }).unwrap();
        let ids = |p: &Project| segments(p).iter().map(|s| s.clip).collect::<Vec<_>>();
        assert_eq!(ids(&p), [sound, clip]);
        assert_eq!((segments(&p)[1].start, segments(&p)[1].len), (4800, 48_000));
        p.run(SetTrack { track: p.track_of(clip), flag: TrackFlag::Visible, on: false }).unwrap();
        assert_eq!(ids(&p), [sound, clip]);
        p.run(SetTrack { track: p.track_of(clip), flag: TrackFlag::Muted, on: true }).unwrap();
        assert_eq!(ids(&p), [sound]);
    }
}
