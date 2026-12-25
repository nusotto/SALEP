//! How a picture sits on the canvas from frame to frame: where it was put, the keys in between,
//! and how it comes, goes and moves about.

use std::f32::consts::TAU;

use serde::{Deserialize, Serialize};

use crate::model::{Clip, Kind, Placement, Project, Track};
use crate::time::{FrameRate, SAMPLE_RATE};

/// The longest a clip can take to come or go, and to go round once.
const MAX_MOVE: i64 = 3 * SAMPLE_RATE;
const MAX_CYCLE: i64 = 10 * SAMPLE_RATE;

/// Where a clip is to be at one moment. In between it moves evenly.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Key {
    /// Frames from the start of the clip. A trimmed clip keeps the keys that lie outside.
    pub at: i64,
    pub placement: Placement,
}

/// How a clip comes, goes, and moves about while it is there.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Motion {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub enter: Option<Move>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub leave: Option<Move>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cycle: Option<Cycle>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Move {
    pub kind: MoveKind,
    /// In frames.
    pub len: i64,
}

/// Directions say where the picture moves, and so does size.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum MoveKind {
    Fade,
    Rise,
    Drop,
    SlideLeft,
    SlideRight,
    Grow,
    Shrink,
    Spin,
    Pop,
    /// Letter by letter, for titles.
    Type,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Cycle {
    pub kind: CycleKind,
    /// Frames for one round.
    pub len: i64,
    /// How far into a round the clip begins, after a cut.
    #[serde(default, skip_serializing_if = "crate::model::is_default")]
    pub from: i64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum CycleKind {
    Pulse,
    Swing,
    Shake,
    Float,
    Blink,
    Turn,
}

impl Motion {
    /// The nearest that may be asked for.
    pub fn held(self, rate: FrameRate) -> Self {
        let most = |samples| rate.sample_to_frame_round(samples);
        let hold = |m: Move| Move { len: m.len.clamp(1, most(MAX_MOVE)), ..m };
        let cycle = self.cycle.map(|c| {
            let len = c.len.clamp(1, most(MAX_CYCLE));
            Cycle { len, from: c.from.rem_euclid(len), ..c }
        });
        Self { enter: self.enter.map(hold), leave: self.leave.map(hold), cycle }
    }

    /// The same motion counted in the frames of another rate.
    pub fn at_rate(self, old: FrameRate, new: FrameRate) -> Self {
        let convert = |m: Move| Move { len: old.convert_frame(m.len, new), ..m };
        let cycle = self.cycle.map(|c| Cycle {
            len: old.convert_frame(c.len, new),
            from: old.convert_frame(c.from, new),
            ..c
        });
        Self { enter: self.enter.map(convert), leave: self.leave.map(convert), cycle }.held(new)
    }

    pub fn writes(&self) -> bool {
        [self.enter, self.leave].iter().flatten().any(|m| m.kind == MoveKind::Type)
    }

    /// Begins `by` frames further on. What goes round does not start over for that.
    pub fn skip(&mut self, by: i64) {
        if let Some(cycle) = &mut self.cycle {
            cycle.from = (cycle.from + by).rem_euclid(cycle.len.max(1));
        }
    }
}

/// How a picture sits on the canvas in one frame.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Pose {
    /// Its centre and size, in thousandths like in a `Placement` but between them too.
    pub x: f32,
    pub y: f32,
    pub scale: f32,
    /// Clockwise degrees.
    pub turn: f32,
    /// From 0 to 1.
    pub opacity: f32,
    /// How much of a title is written so far, unless that is all of it.
    pub written: Option<f32>,
}

impl From<Placement> for Pose {
    fn from(p: Placement) -> Self {
        Self::between(p, p, 0.0)
    }
}

impl Pose {
    fn between(a: Placement, b: Placement, t: f32) -> Self {
        let mix = |a: i32, b: i32| a as f32 + (b as f32 - a as f32) * t;
        Self {
            x: mix(a.x, b.x),
            y: mix(a.y, b.y),
            scale: mix(a.scale, b.scale),
            turn: mix(a.rotation, b.rotation) / 10.0,
            opacity: mix(a.opacity, b.opacity) / 1000.0,
            written: None,
        }
    }

    fn rounded(self) -> Placement {
        Placement {
            x: self.x.round() as i32,
            y: self.y.round() as i32,
            scale: self.scale.round() as i32,
            rotation: (self.turn * 10.0).round() as i32,
            opacity: (self.opacity * 1000.0).round() as i32,
        }
    }

    /// `t` goes from 0, not there, to 1, in its place. `way` is -1 when it comes and 1 when it goes.
    fn moved(mut self, kind: MoveKind, t: f32, way: f32) -> Self {
        // Fast far away and slow near its place.
        let off = (1.0 - t).powi(3);
        let half = self.scale / 2.0;
        match kind {
            MoveKind::Fade => self.opacity *= t,
            MoveKind::Rise | MoveKind::Drop => {
                let down = if kind == MoveKind::Drop { way } else { -way };
                self.y += down * 250.0 * off;
                self.opacity *= t;
            }
            // All the way from beyond the edge, or to there.
            MoveKind::SlideLeft | MoveKind::SlideRight => {
                let right = if kind == MoveKind::SlideRight { way } else { -way };
                let edge = if right > 0.0 { 1000.0 + half } else { -half };
                self.x += (edge - self.x) * off;
            }
            MoveKind::Grow | MoveKind::Shrink => {
                let small = (kind == MoveKind::Grow) == (way < 0.0);
                if small {
                    self.scale *= 1.0 - off;
                } else {
                    self.scale *= 1.0 + 0.6 * off;
                    self.opacity *= t;
                }
            }
            MoveKind::Spin => {
                self.turn += way * 180.0 * off;
                self.scale *= 1.0 - 0.9 * off;
                self.opacity *= t;
            }
            MoveKind::Pop => {
                let back = t - 1.0;
                self.scale *= (1.0 + 2.7 * back.powi(3) + 1.7 * back.powi(2)).max(0.0);
                self.opacity *= (4.0 * t).min(1.0);
            }
            MoveKind::Type => self.written = Some(t),
        }
        self
    }

    /// `at` goes from 0 to 1 in one round and is at rest at both.
    fn cycled(mut self, kind: CycleKind, at: f32) -> Self {
        let wave = |times: f32| (at * times * TAU).sin();
        match kind {
            CycleKind::Pulse => self.scale *= 1.0 + 0.06 * (1.0 - (at * TAU).cos()),
            CycleKind::Swing => self.turn += 8.0 * wave(1.0),
            CycleKind::Shake => {
                self.x += 8.0 * wave(3.0);
                self.y += 8.0 * wave(5.0);
            }
            CycleKind::Float => self.y -= 15.0 * wave(1.0),
            CycleKind::Blink => self.opacity *= 0.5 + 0.5 * (at * TAU).cos(),
            CycleKind::Turn => self.turn += 360.0 * at,
        }
        self
    }
}

impl Clip {
    /// Where the keys, or else the clip itself, put it `k` frames after its start.
    fn put_at(&self, k: i64) -> Pose {
        let next = self.keys.partition_point(|key| key.at <= k);
        match (next.checked_sub(1).map(|i| &self.keys[i]), self.keys.get(next)) {
            (Some(a), Some(b)) => {
                Pose::between(a.placement, b.placement, (k - a.at) as f32 / (b.at - a.at) as f32)
            }
            (Some(key), None) | (None, Some(key)) => key.placement.into(),
            (None, None) => self.placement.into(),
        }
    }

    pub fn placement_at(&self, k: i64) -> Placement {
        self.put_at(k).rounded()
    }

    /// Moves the clip to `placement` at frame `k`. Once it has keys that takes another one.
    pub fn put(&mut self, k: i64, placement: Placement) {
        if self.keys.is_empty() {
            self.placement = placement;
        } else {
            self.set_key(k, placement);
        }
    }

    pub fn set_key(&mut self, at: i64, placement: Placement) {
        match self.keys.binary_search_by_key(&at, |k| k.at) {
            Ok(i) => self.keys[i].placement = placement,
            Err(i) => self.keys.insert(i, Key { at, placement }),
        }
    }

    /// Takes the key at `at` away. After the last one that can be seen it stays as it was there.
    pub fn drop_key(&mut self, at: i64) {
        if let Ok(i) = self.keys.binary_search_by_key(&at, |k| k.at) {
            let key = self.keys.remove(i);
            if !self.keys.iter().any(|k| (0..self.len).contains(&k.at)) {
                self.placement = key.placement;
                self.keys.clear();
            }
        }
    }

    /// Moves every key to `f` of its moment. Where two meet the earlier one stays.
    pub fn move_keys(&mut self, f: impl Fn(i64) -> i64) {
        self.keys.iter_mut().for_each(|k| k.at = f(k.at));
        self.keys.dedup_by_key(|k| k.at);
    }
}

/// How clip `i` of a track sits on the canvas in a frame. A transition may ask for frames beyond
/// its ends.
pub fn pose(track: &Track, i: usize, frame: i64) -> Pose {
    let clip = &track.clips[i];
    let k = frame - clip.start;
    let mut pose = clip.put_at(k);
    // An end with a transition already has its way to come or go.
    let enter = clip.motion.enter.filter(|_| track.passage(i).is_none());
    let leave = clip.motion.leave.filter(|_| track.passage(i + 1).is_none());
    let len = |m: Option<Move>| m.map_or(0, |m| m.len);
    let (mut coming, mut going) = (len(enter), len(leave));
    if coming + going > clip.len {
        coming = clip.len * coming / (coming + going);
        going = clip.len - coming;
    }
    let part = |done: i64, of: i64| (done + 1) as f32 / (of + 1) as f32;
    if let Some(Move { kind, .. }) = enter.filter(|_| (0..coming).contains(&k)) {
        pose = pose.moved(kind, part(k, coming), -1.0);
    }
    let left = clip.len - 1 - k;
    if let Some(Move { kind, .. }) = leave.filter(|_| (0..going).contains(&left)) {
        pose = pose.moved(kind, part(left, going), 1.0);
    }
    if let Some(cycle) = clip.motion.cycle {
        pose = pose.cycled(cycle.kind, (k + cycle.from).rem_euclid(cycle.len) as f32 / cycle.len as f32);
    }
    pose
}

impl Project {
    /// Where a clip was put at sample `at`, or at the nearest moment it is there.
    pub fn placement_at(&self, clip: u32, at: i64) -> Option<Placement> {
        let (t, c) = self.find_clip(clip)?;
        if self.tracks[t].kind == Kind::Audio {
            return None;
        }
        let clip = &self.tracks[t].clips[c];
        let frame = self.rate().sample_to_frame_round(at.max(0));
        Some(clip.placement_at((frame - clip.start).clamp(0, clip.len - 1)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::composition::Composition;
    use crate::edit::{Command::*, EditError};
    use crate::model::Crop;
    use crate::plan::{layers, Drawn, Layer};
    use crate::testkit::*;
    use crate::transition::{Transition, TransitionKind};

    fn put(x: i32, y: i32, scale: i32) -> Placement {
        Placement { x, y, scale, ..Placement::default() }
    }

    /// A title from frame 30 to frame 120, at 30 frames a second.
    fn title() -> (Project, u32) {
        let mut p = project(fps(30));
        let clip = p.run(InsertText { style: style("Merhaba"), track: None, at: p.at(30) }).unwrap().unwrap();
        (p, clip)
    }

    fn one(p: &Project, frame: i64) -> Layer {
        match &layers(p, frame)[..] {
            [Drawn::One(layer)] => layer.clone(),
            other => panic!("frame {frame}: {other:?}"),
        }
    }

    fn pose(p: &Project, frame: i64) -> Pose {
        one(p, frame).pose
    }

    fn moving(enter: Option<Move>, leave: Option<Move>) -> Motion {
        Motion { enter, leave, cycle: None }
    }

    fn some(kind: MoveKind, len: i64) -> Option<Move> {
        Some(Move { kind, len })
    }

    fn near(a: f32, b: f32) -> bool {
        (a - b).abs() < 0.01
    }

    #[test]
    fn it_sits_where_it_was_put() {
        let (mut p, clip) = title();
        let placement = Placement { x: 200, y: 300, scale: 1500, rotation: -455, opacity: 250 };
        p.run(SetPlacement { clip, placement, at: 0 }).unwrap();
        let expected = Pose { x: 200.0, y: 300.0, scale: 1500.0, turn: -45.5, opacity: 0.25, written: None };
        assert_eq!((pose(&p, 30), pose(&p, 119)), (expected, expected));
        // Nothing beyond reason.
        let far = Placement { x: 99_999, y: -99_999, scale: 0, rotation: 99_999, opacity: 9999 };
        p.run(SetPlacement { clip, placement: far, at: 0 }).unwrap();
        let kept = Placement { x: 2000, y: -1000, scale: 50, rotation: 36_000, opacity: 1000 };
        assert_eq!(p.clip(clip).placement, kept);
    }

    #[test]
    fn between_two_keys_it_moves_evenly() {
        let (mut p, clip) = title();
        p.run(SetKey { clip, at: p.at(40), on: true }).unwrap();
        let there = Placement { x: 900, y: 100, scale: 2000, rotation: 900, opacity: 0 };
        // With a key set, moving it somewhere else in another moment is another key.
        p.run(SetPlacement { clip, placement: there, at: p.at(60) }).unwrap();
        assert_eq!(p.clip(clip).keys.iter().map(|k| k.at).collect::<Vec<_>>(), [10, 30]);
        assert_eq!(pose(&p, 30), Pose::from(Placement::default()));
        assert_eq!(pose(&p, 40), Pose::from(Placement::default()));
        let half = Pose { x: 700.0, y: 300.0, scale: 1500.0, turn: 45.0, opacity: 0.5, written: None };
        assert_eq!(pose(&p, 50), half);
        // Finer than anything that can be stored.
        assert_eq!(pose(&p, 41).scale, 1050.0);
        assert_eq!(pose(&p, 41).turn, 4.5);
        assert_eq!((pose(&p, 60), pose(&p, 119)), (Pose::from(there), Pose::from(there)));
    }

    #[test]
    fn moving_it_on_a_key_changes_that_key() {
        let (mut p, clip) = title();
        p.run(SetKey { clip, at: p.at(40), on: true }).unwrap();
        p.run(SetPlacement { clip, placement: put(1, 2, 300), at: p.at(40) }).unwrap();
        assert_eq!(p.clip(clip).keys, [Key { at: 10, placement: put(1, 2, 300) }]);
        // Out of its time it counts as the nearest moment it is there.
        p.run(SetPlacement { clip, placement: put(5, 5, 500), at: p.at(500) }).unwrap();
        assert_eq!(p.clip(clip).keys[1], Key { at: 89, placement: put(5, 5, 500) });
    }

    #[test]
    fn a_new_key_and_the_last_one_to_go_keep_the_picture() {
        let (mut p, clip) = title();
        p.run(SetPlacement { clip, placement: put(100, 100, 1000), at: 0 }).unwrap();
        p.run(SetKey { clip, at: p.at(30), on: true }).unwrap();
        p.run(SetPlacement { clip, placement: put(300, 100, 1000), at: p.at(50) }).unwrap();
        p.run(SetKey { clip, at: p.at(35), on: true }).unwrap();
        assert_eq!(p.clip(clip).keys[1], Key { at: 5, placement: put(150, 100, 1000) });
        p.run(SetKey { clip, at: p.at(30), on: false }).unwrap();
        p.run(SetKey { clip, at: p.at(35), on: false }).unwrap();
        assert_eq!(pose(&p, 30).x, 300.0);
        p.run(SetKey { clip, at: p.at(50), on: false }).unwrap();
        assert_eq!((p.clip(clip).keys.len(), p.clip(clip).placement), (0, put(300, 100, 1000)));
        // There is no key to take away here, and no clip there.
        p.run(SetKey { clip, at: p.at(50), on: false }).unwrap();
        assert_eq!(p.run(SetKey { clip, at: p.at(120), on: true }), Err(EditError::OutsideClip));
        assert_eq!(p.run(SetKey { clip, at: p.at(29), on: true }), Err(EditError::OutsideClip));
    }

    #[test]
    fn without_a_key_in_sight_there_is_none() {
        let (mut p, clip) = title();
        for (f, x) in [(30, 0), (60, 300), (100, 700)] {
            p.run(SetKey { clip, at: p.at(f), on: true }).unwrap();
            p.run(SetPlacement { clip, placement: put(x, 500, 1000), at: p.at(f) }).unwrap();
        }
        p.run(TrimStart { clip, at: p.at(50) }).unwrap();
        p.run(TrimEnd { clip, at: p.at(90) }).unwrap();
        assert_eq!(pose(&p, 80).x, 500.0, "on its way to a key that was trimmed away");
        p.run(SetKey { clip, at: p.at(60), on: false }).unwrap();
        assert_eq!((pose(&p, 50).x, pose(&p, 80).x), (300.0, 300.0));
        assert!(p.clip(clip).keys.is_empty());
    }

    #[test]
    fn keys_stay_with_the_picture() {
        let (mut p, clip) = title();
        p.run(SetKey { clip, at: p.at(40), on: true }).unwrap();
        p.run(SetPlacement { clip, placement: put(900, 500, 1000), at: p.at(80) }).unwrap();
        let before: Vec<_> = (50..110).map(|f| pose(&p, f)).collect();
        p.run(TrimStart { clip, at: p.at(50) }).unwrap();
        p.run(TrimEnd { clip, at: p.at(110) }).unwrap();
        assert_eq!((50..110).map(|f| pose(&p, f)).collect::<Vec<_>>(), before);
        let right = p.run(Split { clip, at: p.at(61) }).unwrap().unwrap();
        assert_eq!((50..110).map(|f| pose(&p, f)).collect::<Vec<_>>(), before);
        assert_eq!(p.clip(right).keys.iter().map(|k| k.at).collect::<Vec<_>>(), [-21, 19]);
        p.run(MoveClip { clip: right, track: p.track_of(right), at: p.at(200) }).unwrap();
        assert_eq!(pose(&p, 200), before[11]);
        assert_eq!(p.validate(), Ok(()));
    }

    #[test]
    fn keys_keep_to_their_moment_at_another_speed_and_rate() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 4_000_000);
        let t = p.add_track(Kind::Video);
        let clip = p.put(v, t, 0);
        for (f, x) in [(0, 0), (60, 600), (61, 610)] {
            p.run(SetKey { clip, at: p.at(f), on: true }).unwrap();
            p.run(SetPlacement { clip, placement: put(x, 500, 1000), at: p.at(f) }).unwrap();
        }
        p.run(SetSpeed { clip, speed: 2000 }).unwrap();
        assert_eq!((pose(&p, 15).x, pose(&p, 30).x), (300.0, 600.0));
        let composition = Composition::new(1920, 1080, fps(60)).unwrap();
        p.run(UpdateComposition { composition }).unwrap();
        assert_eq!((pose(&p, 30).x, pose(&p, 60).x), (300.0, 600.0));
        // Two that meet become one.
        p.run(SetSpeed { clip, speed: 10_000 }).unwrap();
        assert_eq!(p.validate(), Ok(()));
        assert_eq!(p.clip(clip).keys.len(), 2);
    }

    #[test]
    fn it_comes_and_goes() {
        let (mut p, clip) = title();
        let motion = moving(some(MoveKind::Fade, 4), some(MoveKind::Fade, 9));
        p.run(SetMotion { clip, motion }).unwrap();
        for (i, opacity) in [0.2, 0.4, 0.6, 0.8, 1.0].into_iter().enumerate() {
            assert!(near(pose(&p, 30 + i as i64).opacity, opacity));
        }
        assert_eq!(pose(&p, 110).opacity, 1.0);
        assert!(near(pose(&p, 111).opacity, 0.9) && near(pose(&p, 119).opacity, 0.1));
    }

    #[test]
    fn every_way_ends_where_it_belongs() {
        use MoveKind::*;
        for kind in [Fade, Rise, Drop, SlideLeft, SlideRight, Grow, Shrink, Spin, Pop, Type] {
            let (mut p, clip) = title();
            let at_rest = pose(&p, 60);
            p.run(SetMotion { clip, motion: moving(some(kind, 20), some(kind, 20)) }).unwrap();
            assert_eq!(pose(&p, 60), at_rest, "{kind:?}");
            let steps: Vec<_> = (30..=50).map(|f| pose(&p, f)).collect();
            assert_ne!(steps[0], at_rest);
            assert_eq!(steps[20], at_rest);
            for (a, b) in steps.iter().zip(&steps[1..]) {
                let jump = (a.x - b.x).abs().max((a.y - b.y).abs()).max((a.scale - b.scale).abs());
                assert!(jump < 250.0 && (a.turn - b.turn).abs() < 30.0, "{kind:?} jumps: {a:?} {b:?}");
            }
            assert_ne!(pose(&p, 119), at_rest);
        }
        let first = |kind, leave: bool| {
            let (mut p, clip) = title();
            let m = some(kind, 20);
            p.run(SetMotion { clip, motion: if leave { moving(None, m) } else { moving(m, None) } }).unwrap();
            pose(&p, if leave { 119 } else { 30 })
        };
        // Names say where it moves, so what comes in to the left begins on the right.
        assert!(first(SlideLeft, false).x > 1300.0 && first(SlideLeft, true).x < -300.0);
        assert!(first(SlideRight, false).x < -300.0 && first(SlideRight, true).x > 1300.0);
        assert!(first(Rise, false).y > 600.0 && first(Rise, true).y < 400.0);
        assert!(first(Drop, false).y < 400.0 && first(Drop, true).y > 600.0);
        assert!(first(Grow, false).scale < 300.0 && first(Grow, true).scale > 1300.0);
        assert!(first(Shrink, false).scale > 1300.0 && first(Shrink, true).scale < 300.0);
        assert!(near(first(Type, false).written.unwrap(), 1.0 / 21.0));
    }

    #[test]
    fn a_pop_overshoots_a_little() {
        let (mut p, clip) = title();
        p.run(SetMotion { clip, motion: moving(some(MoveKind::Pop, 20), None) }).unwrap();
        let most = (30..50).map(|f| pose(&p, f).scale).fold(0.0, f32::max);
        assert!(most > 1050.0 && most < 1150.0, "{most}");
    }

    #[test]
    fn a_short_clip_shares_its_time() {
        let (mut p, clip) = title();
        p.run(TrimEnd { clip, at: p.at(39) }).unwrap(); // nine frames
        let motion = moving(some(MoveKind::Fade, 60), some(MoveKind::Fade, 30));
        p.run(SetMotion { clip, motion }).unwrap();
        let seen: Vec<_> = (30..39).map(|f| pose(&p, f).opacity).collect();
        assert!(seen[..6].is_sorted() && seen[6..].is_sorted_by(|a, b| a > b), "{seen:?}");
        assert!(near(seen[5], 6.0 / 7.0) && near(seen[8], 0.25), "{seen:?}");
        // It is only shorter for now.
        p.run(TrimEnd { clip, at: p.at(300) }).unwrap();
        assert_eq!(p.clip(clip).motion, motion);
    }

    #[test]
    fn a_transition_takes_the_place_of_coming_and_going() {
        let (mut p, clip) = title();
        let track = p.track_of(clip);
        let next =
            p.run(InsertText { style: style("b"), track: Some(track), at: p.at(120) }).unwrap().unwrap();
        let motion = moving(some(MoveKind::Fade, 10), some(MoveKind::Fade, 10));
        for clip in [clip, next] {
            p.run(SetMotion { clip, motion }).unwrap();
        }
        assert!(pose(&p, 119).opacity < 0.2 && pose(&p, 120).opacity < 0.2);
        let transition = Some(Transition { kind: TransitionKind::Crossfade, len: 2 });
        p.run(SetTransition { clip: next, transition }).unwrap();
        assert_eq!((pose(&p, 118).opacity, pose(&p, 121).opacity), (1.0, 1.0));
        assert!(pose(&p, 30).opacity < 0.2 && pose(&p, 209).opacity < 0.2, "the other ends are free");
    }

    #[test]
    fn something_that_goes_round_does_so_without_a_seam() {
        use CycleKind::*;
        for kind in [Pulse, Swing, Shake, Float, Blink, Turn] {
            let (mut p, clip) = title();
            let at_rest = pose(&p, 30);
            let motion = Motion { cycle: Some(Cycle { kind, len: 30, from: 0 }), ..Motion::default() };
            p.run(SetMotion { clip, motion }).unwrap();
            assert_eq!(pose(&p, 30), at_rest, "{kind:?} begins at rest");
            assert_ne!(pose(&p, 37), at_rest);
            let whole: Vec<_> = (30..120).map(|f| pose(&p, f)).collect();
            assert_eq!(whole[..30], whole[30..60], "{kind:?}");
            // Neither a cut nor a trimmed start makes it jump.
            p.run(Split { clip, at: p.at(47) }).unwrap();
            assert_eq!((30..120).map(|f| pose(&p, f)).collect::<Vec<_>>(), whole);
            p.run(TrimStart { clip, at: p.at(35) }).unwrap();
            assert_eq!((35..120).map(|f| pose(&p, f)).collect::<Vec<_>>(), whole[5..]);
        }
    }

    #[test]
    fn a_split_clip_comes_and_goes_once() {
        let (mut p, clip) = title();
        let motion = moving(some(MoveKind::Rise, 10), some(MoveKind::Grow, 10));
        p.run(SetMotion { clip, motion }).unwrap();
        let whole: Vec<_> = (30..120).map(|f| pose(&p, f)).collect();
        p.run(Split { clip, at: p.at(70) }).unwrap();
        assert_eq!((30..120).map(|f| pose(&p, f)).collect::<Vec<_>>(), whole);
    }

    #[test]
    fn a_still_looks_just_like_the_moment_it_shows() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 4_000_000);
        let t = p.add_track(Kind::Video);
        let clip = p.put(v, t, 0);
        p.run(SetKey { clip, at: 0, on: true }).unwrap();
        p.run(SetPlacement { clip, placement: put(900, 500, 1000), at: p.at(40) }).unwrap();
        let cycle = Some(Cycle { kind: CycleKind::Turn, len: 30, from: 0 });
        let motion = Motion { cycle, ..moving(some(MoveKind::Fade, 5), some(MoveKind::Fade, 5)) };
        p.run(SetMotion { clip, motion }).unwrap();
        let still = p.run(Freeze { clip, at: p.at(20) }).unwrap().unwrap();
        assert_eq!((p.clip(still).placement, p.clip(still).keys.len()), (put(700, 500, 1000), 0));
        assert_eq!(p.clip(still).motion, Motion::default());
        assert_eq!((pose(&p, 20).x, pose(&p, 109).x, pose(&p, 110).x), (700.0, 700.0, 700.0));
        let first = p.run(Freeze { clip, at: 0 }).unwrap().unwrap();
        assert_eq!(p.clip(first).motion.enter, motion.enter, "what comes first comes in");
        assert_eq!(p.clip(clip).motion.enter, None);
    }

    #[test]
    fn motion_lasts_from_a_frame_to_a_few_seconds_and_fits_what_it_moves() {
        let (mut p, clip) = title();
        let asked = Motion {
            cycle: Some(Cycle { kind: CycleKind::Swing, len: 9999, from: 0 }),
            ..moving(some(MoveKind::Type, -5), some(MoveKind::Drop, 9999))
        };
        p.run(SetMotion { clip, motion: asked }).unwrap();
        let kept = Motion {
            cycle: Some(Cycle { kind: CycleKind::Swing, len: 300, from: 0 }),
            ..moving(some(MoveKind::Type, 1), some(MoveKind::Drop, 90))
        };
        assert_eq!(p.clip(clip).motion, kept);
        let v = p.add_asset(Kind::Video, 4_000_000);
        let film = p.run(InsertMedia { asset: v, track: None, at: 0, over: false }).unwrap().unwrap();
        let typed = moving(None, some(MoveKind::Type, 9));
        assert_eq!(p.run(SetMotion { clip: film, motion: typed }), Err(EditError::Incompatible));
        let a = p.add_asset(Kind::Audio, 4_000_000);
        let sound = p.run(InsertMedia { asset: a, track: None, at: 0, over: false }).unwrap().unwrap();
        for command in [
            SetMotion { clip: sound, motion: Motion::default() },
            SetKey { clip: sound, at: 0, on: true },
            SetCrop { clip: sound, crop: Crop::default() },
            SetMirror { clip: sound, on: true },
            SetCrop { clip, crop: Crop::default() },
            SetMirror { clip, on: true },
        ] {
            assert_eq!(p.run(command.clone()), Err(EditError::Incompatible), "{command:?}");
        }
    }

    #[test]
    fn a_picture_can_be_cropped_and_mirrored() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 4_000_000);
        let clip = p.run(InsertMedia { asset: v, track: None, at: 0, over: false }).unwrap().unwrap();
        let crop = Crop { left: 100, top: 0, right: 250, bottom: 500 };
        p.run(SetCrop { clip, crop }).unwrap();
        p.run(SetMirror { clip, on: true }).unwrap();
        let layer = one(&p, 5);
        assert_eq!((layer.crop, layer.mirror), (crop, true));
        let right = p.run(Split { clip, at: p.at(10) }).unwrap().unwrap();
        assert_eq!((p.clip(right).crop, p.clip(right).mirror), (crop, true));
        // Something is always left of it.
        p.run(SetCrop { clip, crop: Crop { left: 700, top: 1000, right: 700, bottom: 0 } }).unwrap();
        assert_eq!(p.clip(clip).crop, Crop { left: 700, top: 950, right: 250, bottom: 0 });
        assert_eq!(p.validate(), Ok(()));
    }

    #[test]
    fn asking_where_it_is_leaves_motion_out() {
        let (mut p, clip) = title();
        p.run(SetKey { clip, at: p.at(30), on: true }).unwrap();
        p.run(SetPlacement { clip, placement: put(900, 500, 1000), at: p.at(70) }).unwrap();
        p.run(SetMotion { clip, motion: moving(some(MoveKind::SlideLeft, 60), None) }).unwrap();
        let x = |f| p.placement_at(clip, p.at(f)).map(|w| w.x);
        assert_eq!([0, 30, 50, 70, 500].map(x), [500, 500, 700, 900, 900].map(Some));
        assert_eq!(p.placement_at(999, 0), None);
    }
}
