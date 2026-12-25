//! Clips that run faster or slower than their source, or stand still.
//!
//! Where a clip is in its source is never stored as a fraction. It follows from where it set out
//! and how many units it has run since, so the pieces of a split clip agree on every one.

use crate::edit::{make_way, open_clip, sound_end, split, track_end, EditError, Grid, Result, STILL_SAMPLES};
use crate::magnet::Ties;
use crate::model::{Clip, Content, Kind, Project, Sound};
use crate::pose::Motion;

/// Speeds are in thousandths.
pub const NORMAL_SPEED: u32 = 1000;
pub const MIN_SPEED: u32 = 100;
pub const MAX_SPEED: u32 = 10_000;

/// How many units a clip has from its start back to the start of its source, and ahead to the end.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Reach {
    pub back: i64,
    pub ahead: i64,
}

impl Clip {
    /// Where in the source unit `k` of the clip is, in thousandths of a unit.
    pub fn position(&self, k: i64) -> i64 {
        self.source_in * 1000 + (self.run + k) * self.speed as i64
    }
}

impl Project {
    /// `None` for clips that can last forever, like pictures and titles.
    pub fn reach(&self, clip: &Clip) -> Option<Reach> {
        let n = self.source_len(clip)?;
        let speed = clip.speed as i64;
        (speed != 0).then(|| Reach {
            back: clip.run + clip.source_in * 1000 / speed,
            ahead: -((clip.source_in - n) * 1000).div_euclid(speed) - clip.run,
        })
    }

    /// Begins a clip `by` units further on, in its source and in how it moves.
    pub fn skip(&self, clip: &mut Clip, by: i64) {
        clip.move_keys(|at| at - by);
        clip.motion.skip(by);
        if self.reach(clip).is_none() {
            return;
        }
        if clip.speed == NORMAL_SPEED {
            clip.source_in += by;
        } else {
            clip.run += by;
        }
    }
}

/// The clip begins with the same picture as before and covers the same part of its source.
pub(crate) fn set_speed(p: &mut Project, ties: &mut Ties, id: u32, speed: u32) -> Result<Option<u32>> {
    let (t, c) = open_clip(p, id)?;
    let clip = &p.tracks[t].clips[c];
    let (Some(old), Some(source)) = (p.reach(clip), p.source_len(clip)) else {
        return Err(EditError::Incompatible);
    };
    let speed = speed.clamp(MIN_SPEED, MAX_SPEED);
    if speed == clip.speed {
        return Ok(Some(id));
    }
    let source_in = ((clip.position(0) + 500) / 1000).clamp(0, source - 1);
    let mut new = Clip { source_in, run: 0, speed, ..clip.clone() };
    let ahead = p.reach(&new).map_or(1, |r| r.ahead);
    new.len = if clip.len == old.ahead {
        ahead
    } else {
        let (len, was, is) = (clip.len as i128, clip.speed as i128, speed as i128);
        (((2 * len * was + is) / (2 * is)) as i64).clamp(1, ahead)
    };
    let track = &p.tracks[t];
    if track.kind == Kind::Audio && Grid::of(p, track) == Grid::Frame {
        let want = p.rate().sample_to_frame_round(new.end());
        if let Some(end) = sound_end(p.rate(), new.start, new.start + ahead, want) {
            new.len = end - new.start;
        }
    }
    if new.end() > track_end(p, track.kind).max(clip.end()) {
        return Err(EditError::Full);
    }
    let (was, len) = (clip.speed as i64, new.len);
    let is = speed as i64;
    let moment = |k: i64| (2 * k * was + is).div_euclid(2 * is);
    ties.inside(id, |k| moment(k).min(len));
    new.move_keys(moment);
    p.tracks[t].clips[c] = new;
    make_way(p, t, c + 1)?;
    Ok(Some(id))
}

/// Puts a still of the picture at `at` in there, and what comes after it later.
pub(crate) fn freeze(p: &mut Project, ties: &mut Ties, id: u32, at: i64) -> Result<Option<u32>> {
    let (t, c) = open_clip(p, id)?;
    let clip = &p.tracks[t].clips[c];
    let Content::Media { .. } = clip.content else { return Err(EditError::Incompatible) };
    if p.clip_kind(clip) != Some(Kind::Video) {
        return Err(EditError::Incompatible);
    }
    let frame = Grid::Frame.nearest(p.rate(), at);
    if !(clip.start..clip.end()).contains(&frame) {
        return Err(EditError::OutsideClip);
    }
    let mut still = Clip {
        placement: clip.placement_at(frame - clip.start),
        keys: Vec::new(),
        motion: Motion::default(),
        sound: Sound::default(),
        start: frame,
        len: p.rate().sample_to_frame_round(STILL_SAMPLES),
        source_in: clip.position(frame - clip.start) / 1000,
        run: 0,
        speed: 0,
        transition: None,
        ..clip.clone()
    };
    let (cut, len) = (frame - clip.start, still.len);
    let made = p.new_id();
    still.id = made;
    if cut == 0 {
        // The cut before it stays as it looks.
        still.transition = p.tracks[t].clips[c].transition.take();
        still.motion.enter = p.tracks[t].clips[c].motion.enter.take();
        p.tracks[t].clips.insert(c, still);
        make_way(p, t, c + 1)?;
    } else {
        split(p, ties, id, at)?;
        ties.inside(id, |k| if k < cut { k } else { k + len });
        p.tracks[t].clips.insert(c + 1, still);
        make_way(p, t, c + 2)?;
    }
    Ok(Some(made))
}

#[cfg(test)]
mod tests {
    use crate::composition::Composition;
    use crate::edit::{Command::*, EditError, TrackFlag, MAX_SAMPLE};
    use crate::model::{Clip, Kind, Project};
    use crate::plan::{layers, LayerSource};
    use crate::testkit::*;
    use crate::time::FrameRate;
    use crate::transition::{Transition, TransitionKind};

    const SEC: i64 = 1_000_000;

    /// A clip of a ten second video, from its start.
    fn film(rate: FrameRate) -> (Project, u32, u32) {
        let mut p = project(rate);
        let t = p.add_track(Kind::Video);
        let v = p.add_asset(Kind::Video, 10 * SEC);
        let clip = p.put(v, t, 0);
        (p, t, clip)
    }

    fn pace(p: &mut Project, clip: u32, speed: u32) {
        p.run(SetSpeed { clip, speed }).unwrap();
        assert_eq!(p.validate(), Ok(()));
    }

    /// The moment of the source that a frame shows, in microseconds.
    fn moment(p: &Project, frame: i64) -> Option<i64> {
        let drawn = layers(p, frame);
        let layer = drawn.first()?.layers().next()?;
        match layer.source {
            LayerSource::Video { target_us, .. } => Some(target_us),
            _ => panic!("no video"),
        }
    }

    #[test]
    fn a_faster_clip_is_shorter_and_skips_through_its_source() {
        let (mut p, _, clip) = film(fps(30));
        pace(&mut p, clip, 2000);
        assert_eq!(p.span(clip), (0, 150, 0));
        assert_eq!([0, 1, 75, 149].map(|f| moment(&p, f).unwrap()), [0, 66_666, 5_000_000, 9_933_333]);
        pace(&mut p, clip, 500);
        assert_eq!(p.span(clip), (0, 600, 0));
        assert_eq!([0, 1, 2, 599].map(|f| moment(&p, f).unwrap()), [0, 16_666, 33_333, 9_983_333]);
        pace(&mut p, clip, 1000);
        assert_eq!(p.span(clip), (0, 300, 0));
    }

    #[test]
    fn what_was_trimmed_stays_trimmed_at_another_speed() {
        let (mut p, _, clip) = film(fps(30));
        p.run(TrimStart { clip, at: p.at(60) }).unwrap();
        p.run(TrimEnd { clip, at: p.at(180) }).unwrap();
        pace(&mut p, clip, 4000);
        // Still from two seconds to six seconds of the source.
        assert_eq!(p.span(clip), (60, 30, 60));
        assert_eq!((moment(&p, 60), moment(&p, 89)), (Some(2_000_000), Some(5_866_666)));
        // The start can go back as far as the source does: 60 frames at four times the speed.
        p.run(TrimStart { clip, at: 0 }).unwrap();
        assert_eq!((p.clip(clip).start, p.clip(clip).len), (45, 45));
        assert_eq!(moment(&p, 45), Some(0));
        p.run(TrimEnd { clip, at: p.at(900) }).unwrap();
        assert_eq!(p.clip(clip).len, 75);
        assert_eq!(p.validate(), Ok(()));
    }

    #[test]
    fn a_split_clip_goes_on_exactly_where_it_was() {
        for rate in FrameRate::PRESETS {
            for speed in [100, 333, 500, 999, 1000, 1001, 1500, 3000, 7777, 10_000] {
                let (mut p, _, clip) = film(rate);
                p.run(TrimStart { clip, at: p.at(7) }).unwrap();
                pace(&mut p, clip, speed);
                let whole: Vec<_> = (0..p.duration_frames()).map(|f| moment(&p, f)).collect();
                let mut last = clip;
                for part in [0.1, 0.35, 0.36, 0.8] {
                    let at = p.at((whole.len() as f64 * part) as i64 + 7);
                    if let Ok(right) = p.run(Split { clip: last, at }) {
                        last = right.unwrap();
                    }
                }
                assert_ne!(last, clip);
                assert_eq!(p.validate(), Ok(()));
                let parts: Vec<_> = (0..p.duration_frames()).map(|f| moment(&p, f)).collect();
                assert_eq!(parts, whole, "{rate:?} at {speed}");
            }
        }
    }

    #[test]
    fn sound_changes_speed_too() {
        let mut p = project(ntsc());
        let t = p.add_track(Kind::Audio);
        let a = p.add_asset(Kind::Audio, 10 * SEC);
        let clip = p.put(a, t, 0);
        pace(&mut p, clip, 1500);
        // On the frame grid, as near as it gets to two thirds.
        let Clip { start, len, .. } = *p.clip(clip);
        assert_eq!((start, len), (0, p.at(p.rate().sample_to_frame_floor(len))));
        assert!((len - 320_000).abs() < 1602 * 2, "{len}");

        let mut p = project(ntsc());
        p.run(SetQuantize { on: false }).unwrap();
        let t = p.add_track(Kind::Audio);
        let a = p.add_asset(Kind::Audio, 10 * SEC);
        let clip = p.put(a, t, 777);
        pace(&mut p, clip, 1500);
        assert_eq!(p.span(clip), (777, 320_000, 0));
    }

    #[test]
    fn a_slower_clip_moves_the_next_ones_no_further_than_it_must() {
        let (mut p, t, clip) = film(fps(30));
        let v = p.add_asset(Kind::Video, SEC);
        let (near, next, far) = (p.put(v, t, p.at(310)), p.put(v, t, p.at(340)), p.put(v, t, p.at(2000)));
        let transition = Some(Transition { kind: TransitionKind::Blur, len: 5 });
        p.run(SetTransition { clip: next, transition }).unwrap();
        pace(&mut p, clip, 500);
        assert_eq!([clip, near, next, far].map(|c| p.clip(c).start), [0, 600, 630, 2000]);
        assert_eq!(p.clip(next).transition, transition, "they still touch");
        // Going back does not pull them: nothing says where they would belong.
        pace(&mut p, clip, 1000);
        assert_eq!([near, next, far].map(|c| p.clip(c).start), [600, 630, 2000]);
    }

    #[test]
    fn sound_makes_way_on_the_frame_grid() {
        let mut p = project(ntsc());
        let t = p.add_track(Kind::Audio);
        let a = p.add_asset(Kind::Audio, 2 * SEC);
        let clips: Vec<u32> = (0..4).map(|i| p.put(a, t, p.at(i * 59))).collect();
        pace(&mut p, clips[0], 700);
        let track = &p.tracks[0];
        for pair in track.clips.windows(2) {
            assert_eq!(pair[0].end(), pair[1].start);
        }
        for clip in &track.clips {
            let on_grid = |s| p.at(p.rate().sample_to_frame_floor(s)) == s;
            assert!(on_grid(clip.start) && on_grid(clip.end()), "{clip:?}");
        }
    }

    #[test]
    fn speed_has_bounds_and_needs_something_that_runs() {
        let (mut p, _, clip) = film(fps(30));
        for (asked, kept) in [(0, 100), (1, 100), (50_000, 10_000)] {
            pace(&mut p, clip, asked);
            assert_eq!(p.clip(clip).speed, kept);
        }
        let i = p.add_asset(Kind::Image, 0);
        let still = p.run(InsertMedia { asset: i, track: None, at: 0, over: false }).unwrap().unwrap();
        let title = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        for clip in [still, title] {
            assert_eq!(p.run(SetSpeed { clip, speed: 2000 }), Err(EditError::Incompatible));
        }
    }

    #[test]
    fn slowing_down_past_a_day_is_refused_as_a_whole() {
        let mut p = project(fps(30));
        let t = p.add_track(Kind::Video);
        let v = p.add_asset(Kind::Video, 5 * 3600 * SEC);
        let clip = p.put(v, t, 0);
        p.put(v, t, p.at(5 * 3600 * 30));
        let before = p.clone();
        assert_eq!(p.run(SetSpeed { clip, speed: 100 }), Err(EditError::Full));
        assert_eq!(p.run(SetSpeed { clip, speed: 250 }), Err(EditError::Full), "no room for the second");
        assert_eq!(p, before);
        pace(&mut p, clip, 300);
        assert!(p.at(p.duration_frames()) <= MAX_SAMPLE);
    }

    #[test]
    fn another_frame_rate_keeps_the_speed() {
        let (mut p, _, clip) = film(fps(60));
        pace(&mut p, clip, 1700);
        let right = p.run(Split { clip, at: p.at(101) }).unwrap().unwrap();
        let before = moment(&p, 200).unwrap();
        for rate in [ntsc(), fps(24), fps(50)] {
            let mut p = p.clone();
            let composition = Composition::new(1920, 1080, rate).unwrap();
            p.run(UpdateComposition { composition }).unwrap();
            assert_eq!(p.validate(), Ok(()));
            assert_eq!(p.clip(clip).end(), p.clip(right).start);
            let after = moment(&p, fps(60).convert_frame(200, rate)).unwrap();
            assert!((after - before).abs() < 120_000, "{rate:?}: {before} became {after}");
        }
    }

    #[test]
    fn freezing_puts_a_still_of_the_picture_under_the_playhead() {
        let (mut p, t, clip) = film(fps(30));
        let v = p.add_asset(Kind::Video, SEC);
        let later = p.put(v, t, p.at(310));
        let still = p.run(Freeze { clip, at: p.at(100) }).unwrap().unwrap();
        assert_eq!(p.validate(), Ok(()));
        assert_eq!(p.span(clip), (0, 100, 0));
        assert_eq!((p.clip(still).start, p.clip(still).len, p.clip(still).speed), (100, 90, 0));
        let right = p.tracks[0].clips[2].id;
        assert_eq!(p.span(right), (190, 200, 100));
        assert_eq!(p.clip(later).start, 390, "made way");
        for f in [100, 101, 150, 189, 190] {
            assert_eq!(moment(&p, f), Some(3_333_333));
        }
        // A still has no end of its own.
        p.run(DeleteClip { clip: right }).unwrap();
        p.run(TrimEnd { clip: still, at: p.at(380) }).unwrap();
        p.run(TrimStart { clip: still, at: p.at(120) }).unwrap();
        assert_eq!((p.clip(still).start, p.clip(still).len), (120, 260));
        assert_eq!(moment(&p, 379), Some(3_333_333));
        assert_eq!(p.run(SetSpeed { clip: still, speed: 500 }), Err(EditError::Incompatible));
        assert_eq!(p.validate(), Ok(()));
    }

    #[test]
    fn the_first_picture_can_stand_still_but_nothing_outside_the_clip() {
        let (mut p, t, clip) = film(fps(30));
        p.run(MoveClip { clip, track: t, at: p.at(5) }).unwrap();
        let still = p.run(Freeze { clip, at: p.at(5) }).unwrap().unwrap();
        assert_eq!((p.clip(still).start, p.span(clip)), (5, (95, 300, 0)));
        for f in [0, 94, 395] {
            assert_eq!(p.run(Freeze { clip, at: p.at(f) }), Err(EditError::OutsideClip));
        }
        let title = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        assert_eq!(p.run(Freeze { clip: title, at: p.at(5) }), Err(EditError::Incompatible));
        p.run(SetTrack { track: t, flag: TrackFlag::Locked, on: true }).unwrap();
        assert_eq!(p.run(Freeze { clip, at: p.at(100) }), Err(EditError::Locked));
        assert_eq!(p.run(SetSpeed { clip, speed: 2000 }), Err(EditError::Locked));
    }

    #[test]
    fn a_still_takes_over_the_cut_it_stands_on() {
        let (mut p, _, clip) = film(fps(30));
        let right = p.run(Split { clip, at: p.at(100) }).unwrap().unwrap();
        let transition = Some(Transition { kind: TransitionKind::Blur, len: 5 });
        p.run(SetTransition { clip: right, transition }).unwrap();
        let still = p.run(Freeze { clip: right, at: p.at(100) }).unwrap().unwrap();
        assert_eq!([still, right].map(|c| p.clip(c).transition), [transition, None]);
    }

    #[test]
    fn a_still_has_no_sound() {
        let (mut p, _, clip) = film(fps(30));
        p.run(Freeze { clip, at: p.at(100) }).unwrap();
        let heard: Vec<_> = crate::plan::segments(&p).iter().map(|s| (s.start, s.end())).collect();
        assert_eq!(heard, [(0, 160_000), (190 * 1600, 390 * 1600)]);
    }
}
