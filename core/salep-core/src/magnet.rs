//! The main track leaves no gaps, and what started over one of its clips stays with that clip.
//!
//! None of that is stored. Before a command the arrangement says which clip belongs to which, and
//! after it the main track closes up and takes the others along.

use crate::edit::{make_way, on_frame, track_end, EditError, Grid, Result};
use crate::model::{Clip, Kind, Project};

/// What clips started over before a command, by which they find their place after it.
pub(crate) struct Ties {
    main: Option<u32>,
    ties: Vec<Tie>,
    /// The clips of the main track in their old order.
    order: Vec<u32>,
    /// Clips that a split made, each with the one it was cut from.
    pieces: Vec<(u32, u32)>,
}

struct Tie {
    clip: u32,
    to: Anchor,
    /// Where it started: a frame, and for sound the samples from there.
    frame: i64,
    rest: i64,
}

#[derive(Clone, Copy)]
enum Anchor {
    /// So many frames into a clip of the main track.
    Clip(u32, i64),
    /// So many frames after the end of the main track.
    End(i64),
}

impl Ties {
    pub fn of(p: &Project) -> Self {
        let mut all = Self { main: p.main, ties: Vec::new(), order: Vec::new(), pieces: Vec::new() };
        let Some(m) = p.main_track() else { return all };
        let main = &p.tracks[m].clips;
        all.order = main.iter().map(|c| c.id).collect();
        let Some(last) = main.last() else { return all };
        for track in p.tracks.iter().filter(|t| Some(t.id) != p.main && !t.locked) {
            for clip in &track.clips {
                let (frame, rest) = match track.kind {
                    // Music that plays from the start belongs to the film and not to a clip.
                    Kind::Audio if clip.start == 0 => continue,
                    Kind::Audio => {
                        let frame = p.rate().sample_to_frame_floor(clip.start);
                        (frame, clip.start - p.rate().frame_to_sample(frame))
                    }
                    _ => (clip.start, 0),
                };
                // Over a gap it belongs to the clip that comes next.
                let to = match main.iter().find(|c| frame < c.end()) {
                    Some(under) => Anchor::Clip(under.id, (frame - under.start).max(0)),
                    None => Anchor::End(frame - last.end()),
                };
                all.ties.push(Tie { clip: clip.id, to, frame, rest });
            }
        }
        all
    }

    /// Lets go of everything, for a command that places all clips itself.
    pub fn let_go(&mut self) {
        self.ties.clear();
    }

    /// Something inside a clip of the main track changes places: `f` says where frame `k` goes.
    pub fn inside(&mut self, clip: u32, f: impl Fn(i64) -> i64) {
        for tie in &mut self.ties {
            if let Anchor::Clip(id, k) = &mut tie.to {
                if *id == clip {
                    *k = f(*k);
                }
            }
        }
    }

    pub fn split(&mut self, left: u32, right: u32) {
        self.pieces.push((right, left));
        if let Some(i) = self.order.iter().position(|&c| c == left) {
            self.order.insert(i + 1, right);
        }
    }

    /// Whether the end of `clip` is what the end of `was` used to be.
    pub fn ends_like(&self, clip: u32, was: u32) -> bool {
        clip == was || self.pieces.contains(&(clip, was))
    }

    /// Closes the gaps of the main track and moves everything else accordingly.
    pub fn pull(&self, p: &mut Project) -> Result<()> {
        if !p.magnet {
            p.main = None;
            return Ok(());
        }
        let Some(m) = p.main_track() else {
            // Nothing may move because of that, so only a track without gaps will do.
            p.main = p.tracks.iter().find(|t| t.kind.is_picture() && gapless(&t.clips)).map(|t| t.id);
            return Ok(());
        };
        let main = &mut p.tracks[m].clips;
        let before = main.iter().map(Clip::end).max().unwrap_or(0);
        close_up(main);
        let end = main.last().map_or(0, Clip::end);
        if end > track_end(p, Kind::Video).max(before) {
            return Err(EditError::Full);
        }
        if self.main != p.main || end == 0 {
            return Ok(());
        }
        for t in 0..p.tracks.len() {
            if t != m {
                self.follow(p, m, t)?;
            }
        }
        Ok(())
    }

    /// Takes the clips of track `t` along with the main track `m`.
    fn follow(&self, p: &mut Project, m: usize, t: usize) -> Result<()> {
        let main = &p.tracks[m].clips;
        let end = self.order.iter().filter_map(|id| main.iter().find(|c| c.id == *id)).map(Clip::end).max();
        let track = &p.tracks[t];
        let on_grid = track.kind == Kind::Audio && Grid::of(p, track) == Grid::Frame;
        let mut clips = track.clips.clone();
        let mut moved = false;
        // Where the clip before ended, and where it ends now.
        let mut before = (-1, -1);
        for clip in &mut clips {
            let (was, was_end) = (clip.start, clip.end());
            if let Some(tie) = self.ties.iter().find(|tie| tie.clip == clip.id) {
                let frame = match tie.to {
                    Anchor::Clip(id, k) => match main.iter().find(|c| c.id == id) {
                        Some(under) => under.start + k,
                        None => self.cut_of(main, id),
                    },
                    Anchor::End(past) => end.unwrap_or(0) + past,
                };
                if frame != tie.frame {
                    moved = true;
                    if track.kind != Kind::Audio {
                        clip.start = frame;
                    } else if on_grid && tie.rest == 0 {
                        (clip.start, clip.len) = on_frame(p, clip, frame);
                    } else {
                        clip.start = p.rate().frame_to_sample(frame) + tie.rest;
                        // Frames differ by a sample. That must not tear a split sound apart.
                        if was == before.0 && (clip.start - before.1).abs() <= 1 {
                            clip.start = before.1;
                        }
                    }
                }
            }
            before = (was_end, clip.end());
        }
        if !moved {
            return Ok(());
        }
        let limit = track_end(p, track.kind).max(track.clips.last().map_or(0, Clip::end));
        clips.sort_by_key(|c| c.start);
        if clips.iter().any(|c| c.end() > limit) {
            return Err(EditError::Full);
        }
        p.tracks[t].clips = clips;
        make_way(p, t, 1)
    }

    /// Where a clip that is gone from the main track used to begin.
    fn cut_of(&self, main: &[Clip], id: u32) -> i64 {
        let before = self.order.iter().take_while(|c| **c != id);
        before.filter_map(|id| main.iter().find(|c| c.id == *id)).map(Clip::end).max().unwrap_or(0)
    }
}

pub(crate) fn gapless(clips: &[Clip]) -> bool {
    clips.iter().scan(0, |at, c| Some(c.start == std::mem::replace(at, c.end()))).all(|ok| ok)
}

pub(crate) fn close_up(clips: &mut [Clip]) {
    let mut at = 0;
    for clip in clips {
        clip.start = at;
        at = clip.end();
    }
}

/// The index at which a clip goes in that is wanted at frame `want`. Halfway through another clip
/// is after that one.
pub(crate) fn nearest_cut(clips: &[Clip], want: i64) -> usize {
    let mut best = (want.abs(), 0);
    let mut at = 0;
    for (i, clip) in clips.iter().enumerate() {
        at += clip.len;
        let off = (at - want).abs();
        if off <= best.0 {
            best = (off, i + 1);
        }
    }
    best.1
}

/// Turns the magnet on, which makes the lowest pictures the main track, or off.
pub(crate) fn set(p: &mut Project, ties: &mut Ties, on: bool) -> Result<()> {
    if on == p.magnet {
        return Ok(());
    }
    p.magnet = on;
    let lowest = p.tracks.iter().find(|t| t.kind.is_picture());
    if on && lowest.is_some_and(|t| t.locked && !gapless(&t.clips)) {
        return Err(EditError::Locked);
    }
    p.main = lowest.filter(|_| on).map(|t| t.id);
    *ties = Ties::of(p);
    Ok(())
}

#[cfg(test)]
mod tests {
    use crate::composition::Composition;
    use crate::edit::{resolve_lift, resolve_move, resolve_trim, Command::*, Edge, EditError, TrackFlag};
    use crate::model::{Kind, Project};
    use crate::testkit::*;
    use crate::transition::{Transition, TransitionKind};

    const SEC: i64 = 1_000_000;

    /// One second long clips, one after another on the main track, at 30 frames a second.
    fn film(count: usize) -> (Project, Vec<u32>) {
        let mut p = Project::new("test", Composition::new(1920, 1080, fps(30)).unwrap());
        let v = p.add_asset(Kind::Video, SEC);
        // Wherever they are wanted, they line up.
        let clips = (0..count).map(|i| add(&mut p, v, 500 * i as i64)).collect();
        (p, clips)
    }

    fn add(p: &mut Project, asset: u32, frame: i64) -> u32 {
        let at = p.at(frame);
        p.run(InsertMedia { asset, track: None, at, over: false }).unwrap().unwrap()
    }

    fn title(p: &mut Project, frame: i64) -> u32 {
        let at = p.at(frame);
        p.run(InsertText { style: style("a"), track: None, at }).unwrap().unwrap()
    }

    fn main_track(p: &Project) -> Vec<u32> {
        assert_eq!(p.validate(), Ok(()));
        p.track(p.main.unwrap()).unwrap().clips.iter().map(|c| c.id).collect()
    }

    fn start(p: &Project, clip: u32) -> i64 {
        p.clip(clip).start
    }

    #[test]
    fn clips_line_up_on_the_main_track() {
        let (p, clips) = film(3);
        assert_eq!(main_track(&p), clips);
        assert_eq!(clips.iter().map(|&c| start(&p, c)).collect::<Vec<_>>(), [0, 30, 60]);
        assert_eq!(p.tracks.len(), 1);
    }

    #[test]
    fn new_media_goes_in_at_the_nearest_cut() {
        let (mut p, clips) = film(2);
        let i = p.add_asset(Kind::Image, 0);
        let still = add(&mut p, i, 40);
        assert_eq!(main_track(&p), [clips[0], still, clips[1]]);
        assert_eq!((start(&p, still), start(&p, clips[1])), (30, 120));
        let front = add(&mut p, i, 3);
        assert_eq!(main_track(&p)[0], front);
        // Halfway through a clip is after it.
        let (mut p, clips) = film(2);
        let i = p.add_asset(Kind::Image, 0);
        let still = add(&mut p, i, 15);
        assert_eq!(main_track(&p), [clips[0], still, clips[1]]);
    }

    #[test]
    fn a_layer_above_leaves_the_main_track_alone() {
        let (mut p, clips) = film(3);
        let v = p.add_asset(Kind::Video, SEC);
        let mut layer = |frame: i64| {
            p.run(InsertMedia { asset: v, track: None, at: frame * 1600, over: true }).unwrap().unwrap()
        };
        let (a, b, c) = (layer(40), layer(80), layer(50));
        assert_eq!(main_track(&p), clips);
        assert_eq!([a, b, c].map(|c| start(&p, c)), [40, 80, 50]);
        assert_eq!(p.track_of(a), p.track_of(b));
        assert_eq!(p.tracks.last().unwrap().id, p.track_of(c), "no room there, so one more on top");
    }

    #[test]
    fn whatever_makes_a_clip_shorter_or_longer_leaves_no_gap() {
        let starts = |p: &Project| main_track(p).into_iter().map(|c| start(p, c)).collect::<Vec<_>>();
        let (p, clips) = film(3);
        let after = |command| {
            let mut p = p.clone();
            p.run(command).unwrap();
            starts(&p)
        };
        assert_eq!(after(DeleteClip { clip: clips[0] }), [0, 30]);
        assert_eq!(after(TrimEnd { clip: clips[0], at: p.at(10) }), [0, 10, 40]);
        assert_eq!(after(TrimStart { clip: clips[1], at: p.at(40) }), [0, 30, 50]);
        assert_eq!(after(SetSpeed { clip: clips[1], speed: 500 }), [0, 30, 90]);
        assert_eq!(after(SetSpeed { clip: clips[1], speed: 3000 }), [0, 30, 40]);
        assert_eq!(after(Freeze { clip: clips[1], at: p.at(40) }), [0, 30, 40, 130, 150]);
        assert_eq!(after(Freeze { clip: clips[0], at: 0 }), [0, 90, 120, 150]);
        assert_eq!(after(Duplicate { clip: clips[0] }), [0, 30, 60, 90]);
        assert_eq!(after(Split { clip: clips[2], at: p.at(70) }), [0, 30, 60, 70]);
    }

    #[test]
    fn a_trimmed_edge_does_not_care_about_the_neighbours() {
        let (mut p, clips) = film(3);
        p.run(TrimEnd { clip: clips[1], at: p.at(40) }).unwrap();
        assert_eq!(p.span(clips[2]), (40, 30, 0));
        p.run(TrimEnd { clip: clips[1], at: p.at(500) }).unwrap();
        assert_eq!((p.span(clips[1]), start(&p, clips[2])), ((30, 30, 0), 60));

        p.run(TrimStart { clip: clips[1], at: p.at(50) }).unwrap();
        assert_eq!(p.span(clips[1]), (30, 10, 20));
        // Its start is dragged to the left and stays where it was in the film.
        assert_eq!(resolve_trim(&p, clips[1], Edge::Start, p.at(-300)), Ok(p.at(10)));
        p.run(TrimStart { clip: clips[1], at: p.at(15) }).unwrap();
        assert_eq!((p.span(clips[1]), start(&p, clips[2])), ((30, 25, 5), 55));

        // Before the start of the film there is room too.
        p.run(TrimStart { clip: clips[0], at: p.at(12) }).unwrap();
        assert_eq!(resolve_trim(&p, clips[0], Edge::Start, p.at(-7)), Ok(p.at(-7)));
        p.run(TrimStart { clip: clips[0], at: p.at(-7) }).unwrap();
        assert_eq!(p.span(clips[0]), (0, 25, 5));
        let i = p.add_asset(Kind::Image, 0);
        let still = add(&mut p, i, 0);
        p.run(TrimStart { clip: still, at: p.at(-60) }).unwrap();
        assert_eq!(p.span(still), (0, 150, 0));
        assert_eq!(p.validate(), Ok(()));
    }

    #[test]
    fn dragging_changes_the_order() {
        let (p, clips) = film(4);
        let main = p.main.unwrap();
        let after = |clip: usize, frame: i64| {
            let mut p = p.clone();
            let at = p.at(frame);
            let shown = resolve_move(&p, clips[clip], main, at).unwrap();
            p.run(MoveClip { clip: clips[clip], track: main, at }).unwrap();
            assert_eq!(shown, p.at(start(&p, clips[clip])), "shown where it lands");
            main_track(&p).iter().map(|c| clips.iter().position(|d| c == d).unwrap()).collect::<Vec<_>>()
        };
        assert_eq!(after(0, 10), [0, 1, 2, 3]);
        assert_eq!(after(0, 16), [1, 0, 2, 3]);
        assert_eq!(after(0, 9000), [1, 2, 3, 0]);
        assert_eq!(after(3, 0), [3, 0, 1, 2]);
        assert_eq!(after(2, 14), [2, 0, 1, 3]);
        assert_eq!(after(2, 16), [0, 2, 1, 3]);
    }

    #[test]
    fn clips_come_and_go_between_the_main_track_and_others() {
        let (mut p, clips) = film(3);
        let above = p.add_track(Kind::Video);
        p.run(MoveClip { clip: clips[1], track: above, at: p.at(45) }).unwrap();
        assert_eq!(main_track(&p), [clips[0], clips[2]]);
        assert_eq!([clips[1], clips[2]].map(|c| start(&p, c)), [45, 30], "where it was dropped");
        p.run(MoveClip { clip: clips[1], track: p.main.unwrap(), at: p.at(5) }).unwrap();
        assert_eq!(main_track(&p), [clips[1], clips[0], clips[2]]);
        assert!(p.track(above).is_none());
        // A step to the side means nothing where there are no gaps.
        assert_eq!(p.run(Nudge { clip: clips[1], by: 1 }), Err(EditError::Incompatible));
    }

    #[test]
    fn a_clip_of_the_main_track_can_become_a_layer() {
        let (mut p, clips) = film(3);
        let t = title(&mut p, 65);
        assert_eq!(resolve_lift(&p, clips[0], 1, p.at(20)), Ok(p.at(20)));
        p.run(LiftClip { clip: clips[0], to: 1, at: p.at(20) }).unwrap();
        assert_eq!(main_track(&p), clips[1..]);
        assert_eq!([clips[0], clips[1], clips[2], t].map(|c| start(&p, c)), [20, 0, 30, 35]);
        assert_eq!(p.tracks[1].id, p.track_of(clips[0]));
    }

    #[test]
    fn a_title_stays_with_the_clip_it_started_over() {
        let (mut p, clips) = film(3);
        let t = title(&mut p, 40); // ten frames into the second clip
        let after = |command| {
            let mut p = p.clone();
            p.run(command).unwrap();
            assert_eq!(p.validate(), Ok(()));
            start(&p, t)
        };
        let main = p.main.unwrap();
        assert_eq!(after(DeleteClip { clip: clips[0] }), 10);
        assert_eq!(after(Duplicate { clip: clips[0] }), 70);
        assert_eq!(after(MoveClip { clip: clips[1], track: main, at: 0 }), 10);
        assert_eq!(after(MoveClip { clip: clips[1], track: main, at: p.at(500) }), 70);
        assert_eq!(after(TrimEnd { clip: clips[0], at: p.at(20) }), 30);
        // The very moment of the clip, if that is still there.
        assert_eq!(after(TrimStart { clip: clips[1], at: p.at(36) }), 34);
        assert_eq!(after(TrimStart { clip: clips[1], at: p.at(45) }), 30);
        assert_eq!(after(TrimEnd { clip: clips[1], at: p.at(35) }), 35);
        assert_eq!(after(TrimEnd { clip: clips[1], at: p.at(41) }), 40);
        assert_eq!(after(SetSpeed { clip: clips[1], speed: 500 }), 50);
        assert_eq!(after(SetSpeed { clip: clips[1], speed: 2000 }), 35);
        assert_eq!(after(Freeze { clip: clips[1], at: p.at(35) }), 130);
        assert_eq!(after(Freeze { clip: clips[1], at: p.at(45) }), 40);
        assert_eq!(after(Split { clip: clips[1], at: p.at(35) }), 40);
        // Its clip is gone, so it goes to the cut.
        assert_eq!(after(DeleteClip { clip: clips[1] }), 30);
        // Nothing to do with it.
        assert_eq!(after(DeleteClip { clip: clips[2] }), 40);
        assert_eq!(after(SetSpeed { clip: clips[2], speed: 100 }), 40);
    }

    #[test]
    fn ties_hold_after_a_split() {
        let (mut p, clips) = film(2);
        let t = title(&mut p, 20);
        let right = p.run(Split { clip: clips[0], at: p.at(15) }).unwrap().unwrap();
        p.run(MoveClip { clip: right, track: p.main.unwrap(), at: p.at(500) }).unwrap();
        assert_eq!(main_track(&p), [clips[0], clips[1], right]);
        assert_eq!(start(&p, t), 50);
    }

    #[test]
    fn a_still_can_be_trimmed_at_its_start_too() {
        let (mut p, _) = film(0);
        let i = p.add_asset(Kind::Image, 0);
        add(&mut p, i, 0);
        let t = title(&mut p, 50);
        p.run(TrimStart { clip: main_track(&p)[0], at: p.at(20) }).unwrap();
        assert_eq!(start(&p, t), 30);
        p.run(TrimStart { clip: main_track(&p)[0], at: p.at(-5) }).unwrap();
        assert_eq!(start(&p, t), 35);
    }

    #[test]
    fn music_from_the_start_stays_and_other_sound_goes_along() {
        for quantize in [true, false] {
            let mut p = Project::new("test", Composition::new(1920, 1080, ntsc()).unwrap());
            p.run(SetQuantize { on: quantize }).unwrap();
            let v = p.add_asset(Kind::Video, SEC);
            let clips = [0, 500, 900].map(|f| add(&mut p, v, f));
            let song = p.add_asset(Kind::Audio, 20 * SEC);
            let music = p.run(InsertMedia { asset: song, track: None, at: 0, over: false }).unwrap().unwrap();
            let ding = p.add_asset(Kind::Audio, 350_000);
            let at = p.at(33) + if quantize { 0 } else { 777 };
            let sound = p.run(InsertMedia { asset: ding, track: None, at, over: false }).unwrap().unwrap();
            let before = (p.span(music), p.span(sound));
            assert_eq!(start(&p, sound), at);
            p.run(DeleteClip { clip: clips[0] }).unwrap();
            assert_eq!(p.span(music), before.0);
            assert_eq!(start(&p, sound), at - p.at(33) + p.at(4));
            assert_eq!(p.validate(), Ok(()));
            p.run(Duplicate { clip: clips[1] }).unwrap();
            assert_eq!(start(&p, sound), at - p.at(33) + p.at(4));
            add(&mut p, v, 0);
            assert_eq!(p.span(sound), before.1, "there and back again");
        }
    }

    #[test]
    fn split_sound_stays_in_one_piece() {
        let mut p = Project::new("test", Composition::new(1920, 1080, ntsc()).unwrap());
        p.run(SetQuantize { on: false }).unwrap();
        let v = p.add_asset(Kind::Video, SEC);
        let first = add(&mut p, v, 0);
        add(&mut p, v, 500);
        let a = p.add_asset(Kind::Audio, SEC);
        let at = p.at(31) + 5;
        let left = p.run(InsertMedia { asset: a, track: None, at, over: false }).unwrap().unwrap();
        let mut last = left;
        for by in [1601, 5000, 9999, 20_000] {
            last = p.run(Split { clip: last, at: at + by }).unwrap().unwrap();
        }
        let pieces = crate::plan::segments(&p).len();
        for frame in (1..29).rev() {
            p.run(TrimEnd { clip: first, at: p.at(frame) }).unwrap();
            assert_eq!(crate::plan::segments(&p).len(), pieces, "torn at {frame}");
        }
    }

    #[test]
    fn what_comes_after_the_film_moves_with_its_end() {
        let (mut p, clips) = film(3);
        let (right_after, later) = (title(&mut p, 90), title(&mut p, 200));
        p.run(DeleteClip { clip: clips[1] }).unwrap();
        assert_eq!([right_after, later].map(|t| start(&p, t)), [60, 170]);
        p.run(DeleteClip { clip: clips[2] }).unwrap();
        assert_eq!([right_after, later].map(|t| start(&p, t)), [30, 140]);
        p.run(Split { clip: clips[0], at: p.at(10) }).unwrap();
        assert_eq!([right_after, later].map(|t| start(&p, t)), [30, 140]);
        p.run(Freeze { clip: clips[0], at: p.at(5) }).unwrap();
        assert_eq!([right_after, later].map(|t| start(&p, t)), [120, 230]);
        // More film goes under it.
        let v = p.add_asset(Kind::Video, SEC);
        add(&mut p, v, 5000);
        assert_eq!([right_after, later].map(|t| start(&p, t)), [120, 230]);
    }

    #[test]
    fn titles_that_would_meet_make_way_in_order() {
        let (mut p, clips) = film(4);
        let titles = [35, 45, 55, 100i64].map(|f| {
            let t = title(&mut p, 1000 + f * 20);
            p.run(TrimEnd { clip: t, at: p.at(1000 + f * 20 + 8) }).unwrap();
            t
        });
        let track = p.track_of(titles[0]);
        for (t, f) in titles.iter().zip([35, 45, 55, 100]) {
            p.run(MoveClip { clip: *t, track, at: p.at(f) }).unwrap();
        }
        assert_eq!(titles.map(|t| start(&p, t)), [35, 45, 55, 100]);
        p.run(DeleteClip { clip: clips[1] }).unwrap();
        // Three came to the cut at 30, the last one stays with its clip.
        assert_eq!(titles.map(|t| start(&p, t)), [30, 38, 46, 70]);
        assert_eq!(p.validate(), Ok(()));
    }

    #[test]
    fn a_locked_track_never_moves() {
        let (mut p, clips) = film(3);
        let t = title(&mut p, 40);
        let track = p.track_of(t);
        p.run(SetTrack { track, flag: TrackFlag::Locked, on: true }).unwrap();
        p.run(DeleteClip { clip: clips[0] }).unwrap();
        assert_eq!(start(&p, t), 40);
        let main = p.main.unwrap();
        p.run(SetTrack { track: main, flag: TrackFlag::Locked, on: true }).unwrap();
        for command in [
            DeleteClip { clip: clips[1] },
            MoveClip { clip: clips[1], track: main, at: 0 },
            SetMagnet { on: true },
        ] {
            let result = p.run(command.clone());
            assert!(matches!(result, Err(EditError::Locked) | Ok(None)), "{command:?}: {result:?}");
            assert_eq!(main_track(&p), [clips[1], clips[2]]);
        }
        // New media goes above instead.
        let v = p.add_asset(Kind::Video, SEC);
        let clip = add(&mut p, v, 0);
        assert_ne!(p.track_of(clip), main);
    }

    #[test]
    fn switched_off_nothing_moves_by_itself() {
        let (mut p, clips) = film(3);
        let t = title(&mut p, 40);
        p.run(SetMagnet { on: false }).unwrap();
        assert_eq!((p.magnet, p.main), (false, None));
        p.run(DeleteClip { clip: clips[0] }).unwrap();
        p.run(TrimStart { clip: clips[1], at: p.at(50) }).unwrap();
        assert_eq!([clips[1], clips[2], t].map(|c| start(&p, c)), [50, 60, 40]);
        // On again the gap closes. The title was over it, so it goes to the cut.
        p.run(SetMagnet { on: true }).unwrap();
        assert_eq!([clips[1], clips[2], t].map(|c| start(&p, c)), [0, 10, 0]);
        assert_eq!(main_track(&p), [clips[1], clips[2]]);
    }

    #[test]
    fn a_locked_track_with_gaps_cannot_become_the_main_one() {
        let (mut p, clips) = film(2);
        p.run(SetMagnet { on: false }).unwrap();
        p.run(DeleteClip { clip: clips[0] }).unwrap();
        let track = p.track_of(clips[1]);
        p.run(SetTrack { track, flag: TrackFlag::Locked, on: true }).unwrap();
        assert_eq!(p.run(SetMagnet { on: true }), Err(EditError::Locked));
    }

    #[test]
    fn without_its_main_track_a_film_gets_another_at_the_bottom() {
        let (mut p, _) = film(3);
        let v = p.add_asset(Kind::Video, SEC);
        let t = title(&mut p, 40);
        let above = p.run(InsertMedia { asset: v, track: None, at: p.at(45), over: true }).unwrap().unwrap();
        let song = p.add_asset(Kind::Audio, SEC);
        let sound =
            p.run(InsertMedia { asset: song, track: None, at: p.at(50), over: false }).unwrap().unwrap();
        p.run(RemoveTrack { track: p.main.unwrap() }).unwrap();
        assert_eq!(p.main, None);
        assert_eq!([t, above].map(|c| start(&p, c)), [40, 45], "the rest stays");
        let clip = add(&mut p, v, 500);
        assert_eq!(main_track(&p), [clip]);
        let order: Vec<u32> = p.tracks.iter().map(|t| t.id).collect();
        assert_eq!(order, [sound, clip, above, t].map(|c| p.track_of(c)));
        assert_eq!([t, above].map(|c| start(&p, c)), [40, 45], "nothing was over an empty track");
    }

    #[test]
    fn an_emptied_main_track_leaves_the_rest_where_it_is() {
        let (mut p, clips) = film(1);
        let titles = [5, 100].map(|f| title(&mut p, f));
        p.run(DeleteClip { clip: clips[0] }).unwrap();
        assert_eq!(titles.map(|t| start(&p, t)), [5, 100]);
        assert!(p.main.is_some());
        assert!(p.track(p.main.unwrap()).unwrap().clips.is_empty());
    }

    #[test]
    fn the_main_track_keeps_its_part_in_any_order() {
        let (mut p, clips) = film(2);
        let above = p.add_track(Kind::Video);
        let main = p.main.unwrap();
        p.run(MoveTrack { track: main, to: 1 }).unwrap();
        assert_eq!(p.main, Some(main));
        p.run(DeleteClip { clip: clips[0] }).unwrap();
        assert_eq!((start(&p, clips[1]), p.tracks[0].id), (0, above));
    }

    #[test]
    fn a_transition_belongs_to_two_clips() {
        let (mut p, clips) = film(4);
        let main = p.main.unwrap();
        let transition = Some(Transition { kind: TransitionKind::Blur, len: 5 });
        p.run(SetTransitions { track: main, transition }).unwrap();
        let with = |p: &Project| {
            main_track(p).into_iter().filter(|&c| p.clip(c).transition.is_some()).collect::<Vec<_>>()
        };
        assert_eq!(with(&p), clips[1..]);
        let after = |command| {
            let mut p = p.clone();
            p.run(command).unwrap();
            with(&p)
        };
        assert_eq!(after(DeleteClip { clip: clips[1] }), [clips[3]]);
        assert_eq!(after(MoveClip { clip: clips[0], track: main, at: p.at(35) }), [clips[3]]);
        assert_eq!(after(TrimEnd { clip: clips[1], at: p.at(40) }), clips[1..]);
        assert_eq!(after(TrimStart { clip: clips[1], at: p.at(40) }), clips[1..]);
        assert_eq!(after(SetSpeed { clip: clips[1], speed: 2000 }), clips[1..]);
        assert_eq!(after(Split { clip: clips[1], at: p.at(40) }), clips[1..]);
        assert_eq!(after(Freeze { clip: clips[1], at: p.at(40) }), clips[1..]);
        assert_eq!(after(Duplicate { clip: clips[1] }), [clips[1], clips[3]]);
    }

    #[test]
    fn a_day_is_the_limit_here_too() {
        let (mut p, clips) = film(1);
        let hours = p.add_asset(Kind::Video, 10 * 3600 * SEC);
        add(&mut p, hours, 9000);
        add(&mut p, hours, 9_000_000);
        let t = title(&mut p, 40);
        let before = p.clone();
        for command in [
            InsertMedia { asset: hours, track: None, at: 0, over: false },
            SetSpeed { clip: main_track(&p)[1], speed: 400 },
            Duplicate { clip: main_track(&p)[1] },
        ] {
            assert_eq!(p.run(command), Err(EditError::Full));
            assert_eq!(p, before);
        }
        // A title can be the one without room.
        p.run(MoveClip { clip: t, track: p.track_of(t), at: p.at(24 * 3600 * 30 - 95) }).unwrap();
        assert_eq!(p.run(Duplicate { clip: clips[0] }), Err(EditError::Full));
    }

    #[test]
    fn another_frame_rate_moves_no_one_by_itself() {
        let (mut p, _) = film(3);
        let t = title(&mut p, 40);
        let composition = Composition::new(1080, 1920, fps(60)).unwrap();
        p.run(UpdateComposition { composition }).unwrap();
        assert_eq!(start(&p, t), 80);
        let starts: Vec<_> = main_track(&p).into_iter().map(|c| start(&p, c)).collect();
        assert_eq!(starts, [0, 60, 120]);
    }

    #[test]
    fn a_file_with_gaps_on_its_main_track_is_damaged() {
        let (p, _) = film(2);
        let text = crate::store::save(&p);
        assert_eq!(crate::store::load(&text).unwrap(), p);
        let mut bad = p.clone();
        bad.tracks[0].clips[1].start = 31;
        assert!(bad.validate().is_err());
        let mut bad = p.clone();
        bad.main = Some(999);
        assert!(bad.validate().is_err());
        let mut bad = p.clone();
        bad.magnet = false;
        assert!(bad.validate().is_err());
    }
}
