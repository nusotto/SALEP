//! Every change a project can go through. A command either applies fully or leaves it untouched.
//!
//! Positions arrive in samples, whatever the track. Lining them up with the frame grid happens
//! here and nowhere else.

use std::collections::HashMap;

use serde::{Deserialize, Serialize};

use crate::composition::Composition;
use crate::magnet::{self, nearest_cut, Ties};
use crate::model::{Asset, Clip, Content, Crop, Kind, Placement, Project, Sound, TextStyle, Track};
use crate::place::nearest_gap;
use crate::pose::Motion;
use crate::retime;
use crate::sound;
use crate::time::{FrameRate, SAMPLE_RATE};
use crate::transition::Transition;

/// Editing puts nothing on the timeline past 24 hours.
pub const MAX_SAMPLE: i64 = 24 * 3600 * SAMPLE_RATE;

/// Up to version 0.2.0 clips could end up past that. This is far beyond where, and close enough
/// for every calculation.
pub const FAR_SAMPLE: i64 = 100 * MAX_SAMPLE;
/// Length of a new still or title.
pub(crate) const STILL_SAMPLES: i64 = 3 * SAMPLE_RATE;
/// The thickest line around letters, in thousandths of their height.
const MAX_OUTLINE: u16 = 200;
/// The longest name of a track, in characters.
const MAX_NAME: usize = 40;
/// A nudge on a sample-accurate track moves one millisecond.
const NUDGE_SAMPLES: i64 = SAMPLE_RATE / 1000;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase", rename_all_fields = "camelCase")]
pub enum Command {
    UpdateComposition {
        composition: Composition,
    },
    SetQuantize {
        on: bool,
    },
    SetMagnet {
        on: bool,
    },
    AddTrack {
        kind: Kind,
    },
    RemoveTrack {
        track: u32,
    },
    MoveTrack {
        track: u32,
        to: usize,
    },
    SetTrack {
        track: u32,
        flag: TrackFlag,
        on: bool,
    },
    /// Blank for one that goes by its label again.
    RenameTrack {
        track: u32,
        name: String,
    },
    AddAsset {
        asset: Asset,
    },
    InsertMedia {
        asset: u32,
        track: Option<u32>,
        at: i64,
        /// Above the main track instead of on it.
        #[serde(default)]
        over: bool,
    },
    InsertText {
        style: TextStyle,
        track: Option<u32>,
        at: i64,
    },
    MoveClip {
        clip: u32,
        track: u32,
        at: i64,
    },
    /// Moves a clip to a track of its own, which goes in at `to` among the others.
    LiftClip {
        clip: u32,
        to: usize,
        at: i64,
    },
    TrimStart {
        clip: u32,
        at: i64,
    },
    TrimEnd {
        clip: u32,
        at: i64,
    },
    Split {
        clip: u32,
        at: i64,
    },
    Nudge {
        clip: u32,
        by: i64,
    },
    DeleteClip {
        clip: u32,
    },
    SetText {
        clip: u32,
        style: TextStyle,
    },
    /// Where the clip is on the canvas. Once it has keys, that is only so at `at`.
    SetPlacement {
        clip: u32,
        placement: Placement,
        at: i64,
    },
    /// Holds on to where the clip is at `at`, or lets go of that again.
    SetKey {
        clip: u32,
        at: i64,
        on: bool,
    },
    SetMotion {
        clip: u32,
        motion: Motion,
    },
    SetCrop {
        clip: u32,
        crop: Crop,
    },
    SetMirror {
        clip: u32,
        on: bool,
    },
    SetSound {
        clip: u32,
        sound: Sound,
    },
    /// Puts the sound of a video on a track for sound and leaves the video silent.
    DetachSound {
        clip: u32,
    },
    /// In thousandths: 500 is slow motion, half as fast.
    SetSpeed {
        clip: u32,
        speed: u32,
    },
    /// Puts a still of the picture at `at` in between.
    Freeze {
        clip: u32,
        at: i64,
    },
    Duplicate {
        clip: u32,
    },
    /// How the picture passes over to `clip`; none for a plain cut.
    SetTransition {
        clip: u32,
        transition: Option<Transition>,
    },
    /// The same for every cut on a track.
    SetTransitions {
        track: u32,
        transition: Option<Transition>,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum TrackFlag {
    Visible,
    Locked,
    Muted,
    Subframe,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Edge {
    Start,
    End,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EditError {
    Locked,
    Incompatible,
    NotFound,
    OutsideClip,
    /// The track has no room left for this.
    Full,
    Invalid,
}

impl EditError {
    pub fn code(self) -> &'static str {
        match self {
            EditError::Locked => "locked",
            EditError::Incompatible => "incompatible",
            EditError::NotFound => "notFound",
            EditError::OutsideClip => "outsideClip",
            EditError::Full => "full",
            EditError::Invalid => "invalid",
        }
    }
}

pub(crate) type Result<T> = std::result::Result<T, EditError>;

/// The project after `command`, and the id of the track, asset or clip that made or changed.
pub fn apply(p: &Project, command: Command) -> Result<(Project, Option<u32>)> {
    let mut next = p.clone();
    let mut ties = Ties::of(p);
    let result = change(&mut next, &mut ties, command)?;
    ties.pull(&mut next)?;
    drop_loose_transitions(p, &mut next, &ties);
    drop_emptied_tracks(p, &mut next);
    Ok((next, result))
}

fn change(p: &mut Project, ties: &mut Ties, command: Command) -> Result<Option<u32>> {
    use Command::*;
    match command {
        UpdateComposition { composition } => {
            update_composition(p, composition);
            ties.let_go();
            Ok(None)
        }
        SetQuantize { on } => {
            p.quantize = on;
            Ok(None)
        }
        SetMagnet { on } => magnet::set(p, ties, on).map(|()| None),
        AddTrack { kind } => Ok(Some(add_track(p, kind))),
        RemoveTrack { track } => {
            let t = open_track(p, track)?;
            p.tracks.remove(t);
            Ok(None)
        }
        MoveTrack { track, to } => {
            let from = track_index(p, track)?;
            let moved = p.tracks.remove(from);
            let to = to.min(p.tracks.len());
            p.tracks.insert(to, moved);
            Ok(Some(track))
        }
        SetTrack { track, flag, on } => {
            let t = track_index(p, track)?;
            let track = &mut p.tracks[t];
            match flag {
                TrackFlag::Visible => track.visible = on,
                TrackFlag::Locked => track.locked = on,
                TrackFlag::Muted => track.muted = on,
                TrackFlag::Subframe if track.kind == Kind::Audio => track.subframe = on,
                TrackFlag::Subframe => return Err(EditError::Incompatible),
            }
            Ok(Some(track.id))
        }
        RenameTrack { track, name } => {
            let t = track_index(p, track)?;
            let name: String = name.trim().chars().take(MAX_NAME).collect();
            p.tracks[t].name = name.trim_end().into();
            Ok(Some(track))
        }
        AddAsset { asset } => {
            if asset.kind == Kind::Text || (asset.kind != Kind::Image && asset.duration_us <= 0) {
                return Err(EditError::Invalid);
            }
            let id = p.new_id();
            p.assets.push(Asset { id, ..asset });
            Ok(Some(id))
        }
        InsertMedia { asset, track, at, over } => {
            let kind = p.asset(asset).ok_or(EditError::NotFound)?.kind;
            let track = track.or_else(|| {
                let main = kind.is_picture() && p.magnet && !over;
                main.then(|| open_main_track(p)).flatten()
            });
            insert(p, kind, Content::Media { asset }, track, at)
        }
        InsertText { style, track, at } => {
            insert(p, Kind::Text, Content::Text { style: checked(style)? }, track, at)
        }
        MoveClip { clip, track, at } => move_clip(p, clip, track, at),
        LiftClip { clip, to, at } => {
            let (from, c) = open_clip(p, clip)?;
            let kind = p.clip_kind(&p.tracks[from].clips[c]).ok_or(EditError::NotFound)?;
            let new = new_track(p, kind);
            // The clip is to be seen and heard as before.
            let Track { visible, muted, subframe, .. } = p.tracks[from];
            let own = Track { visible, muted, subframe, ..new };
            let track = own.id;
            p.tracks.insert(to.min(p.tracks.len()), own);
            move_clip(p, clip, track, at)
        }
        Nudge { clip, by } => {
            let (t, c) = open_clip(p, clip)?;
            if p.main_track() == Some(t) {
                return Err(EditError::Incompatible);
            }
            let track = &p.tracks[t];
            let grid = Grid::of(p, track);
            let start = p.to_sample(track, track.clips[c].start);
            let step = if grid == Grid::Sample { NUDGE_SAMPLES } else { 1 };
            let want = (grid.nearest(p.rate(), start) + by.clamp(-1_000_000, 1_000_000) * step).max(0);
            let landing = land(p, track, Some(clip), want, &track.clips[c])?;
            relocate(p, clip, t, landing);
            Ok(Some(clip))
        }
        TrimStart { clip, at } => {
            let (t, c) = open_clip(p, clip)?;
            let start = trimmed(p, t, c, Edge::Start, at);
            let mut trimmed = p.tracks[t].clips[c].clone();
            let cut = start - trimmed.start;
            trimmed.start = start;
            trimmed.len -= cut;
            p.skip(&mut trimmed, cut);
            p.tracks[t].clips[c] = trimmed;
            ties.inside(clip, |k| (k - cut).max(0));
            Ok(Some(clip))
        }
        TrimEnd { clip, at } => {
            let (t, c) = open_clip(p, clip)?;
            let end = trimmed(p, t, c, Edge::End, at);
            let clip = &mut p.tracks[t].clips[c];
            clip.len = end - clip.start;
            ties.inside(clip.id, |k| k.min(clip.len));
            Ok(Some(clip.id))
        }
        Split { clip, at } => split(p, ties, clip, at).map(Some),
        DeleteClip { clip } => {
            let (t, c) = open_clip(p, clip)?;
            p.tracks[t].clips.remove(c);
            Ok(None)
        }
        SetText { clip, style } => {
            let style = checked(style)?;
            let (t, c) = open_clip(p, clip)?;
            match &mut p.tracks[t].clips[c].content {
                Content::Text { style: current } => *current = style,
                Content::Media { .. } => return Err(EditError::Incompatible),
            }
            Ok(Some(clip))
        }
        SetPlacement { clip, placement, at } => {
            let at = p.rate().sample_to_frame_round(at.clamp(0, FAR_SAMPLE));
            let seen = open_picture(p, clip)?;
            seen.put((at - seen.start).clamp(0, seen.len - 1), placement.held());
            Ok(Some(clip))
        }
        SetKey { clip, at, on } => {
            let at = p.rate().sample_to_frame_round(at.clamp(0, FAR_SAMPLE));
            let seen = open_picture(p, clip)?;
            let k = at - seen.start;
            if !(0..seen.len).contains(&k) {
                return Err(EditError::OutsideClip);
            }
            if on {
                seen.set_key(k, seen.placement_at(k));
            } else {
                seen.drop_key(k);
            }
            Ok(Some(clip))
        }
        SetMotion { clip, motion } => {
            let rate = p.rate();
            let seen = open_picture(p, clip)?;
            if motion.writes() && !matches!(seen.content, Content::Text { .. }) {
                return Err(EditError::Incompatible);
            }
            seen.motion = motion.held(rate);
            Ok(Some(clip))
        }
        SetCrop { clip, crop } => {
            open_media(p, clip)?.crop = crop.held();
            Ok(Some(clip))
        }
        SetMirror { clip, on } => {
            open_media(p, clip)?.mirror = on;
            Ok(Some(clip))
        }
        SetSound { clip, sound } => sound::set(p, clip, sound),
        DetachSound { clip } => sound::detach(p, clip),
        SetSpeed { clip, speed } => retime::set_speed(p, ties, clip, speed),
        Freeze { clip, at } => retime::freeze(p, ties, clip, at),
        Duplicate { clip } => {
            let (t, c) = open_clip(p, clip)?;
            let copy = Clip { transition: None, ..p.tracks[t].clips[c].clone() };
            let kind = p.clip_kind(&copy).ok_or(EditError::NotFound)?;
            if p.main_track() == Some(t) {
                let id = p.new_id();
                p.tracks[t].clips.insert(c + 1, Clip { id, ..copy });
                return Ok(Some(id));
            }
            let at = p.to_sample(&p.tracks[t], copy.end());
            let t = if fits(p, &p.tracks[t], &copy, at) { t } else { free_track(p, kind, &copy, at)? };
            place(p, t, copy, at).map(Some)
        }
        SetTransition { clip, transition } => {
            let (t, c) = open_clip(p, clip)?;
            if transition.is_some() {
                if p.tracks[t].kind == Kind::Audio {
                    return Err(EditError::Incompatible);
                }
                if !p.tracks[t].touches(c) {
                    return Err(EditError::Invalid);
                }
            }
            p.tracks[t].clips[c].transition = transition.map(|new| new.held(p.rate()));
            Ok(Some(clip))
        }
        SetTransitions { track, transition } => {
            let t = open_track(p, track)?;
            if p.tracks[t].kind == Kind::Audio {
                return Err(EditError::Incompatible);
            }
            let transition = transition.map(|new| new.held(p.rate()));
            // Clips without a cut lose theirs again right away.
            p.tracks[t].clips.iter_mut().for_each(|c| c.transition = transition);
            Ok(Some(track))
        }
    }
}

fn move_clip(p: &mut Project, clip: u32, track: u32, at: i64) -> Result<Option<u32>> {
    match land_move(p, clip, track, at)? {
        (t, Landing::At(start, len)) => relocate(p, clip, t, (start, len)),
        (t, Landing::Between(i)) => {
            let (from, c) = open_clip(p, clip)?;
            let moving = p.tracks[from].clips.remove(c);
            p.tracks[t].clips.insert(i, moving);
        }
    }
    Ok(Some(clip))
}

/// A track goes with its last clip, unless it is the main one or somebody gave it a name. One that
/// never had any is there to be filled.
fn drop_emptied_tracks(old: &Project, p: &mut Project) {
    let main = p.main;
    let had_clips = |id| old.track(id).is_some_and(|t| !t.clips.is_empty());
    p.tracks.retain(|t| !t.clips.is_empty() || Some(t.id) == main || !t.name.is_empty() || !had_clips(t.id));
}

/// A transition belongs to a cut between two clips, so it goes when they part.
fn drop_loose_transitions(old: &Project, p: &mut Project, ties: &Ties) {
    // Whom the clips with a transition came after.
    let mut after = HashMap::new();
    for track in &old.tracks {
        for (i, clip) in track.clips.iter().enumerate().skip(1) {
            if clip.transition.is_some() {
                after.insert(clip.id, track.clips[i - 1].id);
            }
        }
    }
    for track in &mut p.tracks {
        for i in 0..track.clips.len() {
            if track.clips[i].transition.is_none() {
                continue;
            }
            let was = after.get(&track.clips[i].id);
            if !track.touches(i) || was.is_some_and(|&was| !ties.ends_like(track.clips[i - 1].id, was)) {
                track.clips[i].transition = None;
            }
        }
    }
}

/// Where `MoveClip` would put the clip, as a sample.
pub fn resolve_move(p: &Project, clip: u32, track: u32, at: i64) -> Result<i64> {
    let (from, _) = open_clip(p, clip)?;
    match land_move(p, clip, track, at)? {
        (t, Landing::At(start, _)) if p.main_track() != Some(from) => Ok(p.to_sample(&p.tracks[t], start)),
        // The main track closes up, and that can move the others.
        _ => start_after(p, clip, Command::MoveClip { clip, track, at }),
    }
}

/// Where `LiftClip` would put the clip, as a sample.
pub fn resolve_lift(p: &Project, clip: u32, to: usize, at: i64) -> Result<i64> {
    start_after(p, clip, Command::LiftClip { clip, to, at })
}

/// Where the clip would start after `command`, as a sample.
fn start_after(p: &Project, clip: u32, command: Command) -> Result<i64> {
    let (next, _) = apply(p, command)?;
    let (t, c) = next.find_clip(clip).ok_or(EditError::NotFound)?;
    Ok(next.to_sample(&next.tracks[t], next.tracks[t].clips[c].start))
}

/// Where trimming would put that edge of the clip, as a sample. The start of a clip on the main
/// track can come out before the start of the film: only then does everything after it move on.
pub fn resolve_trim(p: &Project, clip: u32, edge: Edge, at: i64) -> Result<i64> {
    let (t, c) = open_clip(p, clip)?;
    Ok(p.to_sample(&p.tracks[t], trimmed(p, t, c, edge, at)))
}

/// What positions on a track line up with.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Grid {
    Frame,
    Sample,
}

impl Grid {
    pub(crate) fn of(p: &Project, track: &Track) -> Self {
        if p.sample_accurate(track) {
            Grid::Sample
        } else {
            Grid::Frame
        }
    }

    /// The grid line nearest to a sample.
    pub(crate) fn nearest(self, rate: FrameRate, at: i64) -> i64 {
        self.line(rate, at.max(0))
    }

    /// The same, also before the start of the film.
    fn line(self, rate: FrameRate, at: i64) -> i64 {
        let at = at.clamp(-FAR_SAMPLE, FAR_SAMPLE);
        match self {
            Grid::Frame => rate.sample_to_frame_round(at),
            Grid::Sample => at,
        }
    }
}

fn track_index(p: &Project, id: u32) -> Result<usize> {
    p.tracks.iter().position(|t| t.id == id).ok_or(EditError::NotFound)
}

fn open_track(p: &Project, id: u32) -> Result<usize> {
    let t = track_index(p, id)?;
    if p.tracks[t].locked {
        Err(EditError::Locked)
    } else {
        Ok(t)
    }
}

pub(crate) fn open_clip(p: &Project, id: u32) -> Result<(usize, usize)> {
    let (t, c) = p.find_clip(id).ok_or(EditError::NotFound)?;
    if p.tracks[t].locked {
        Err(EditError::Locked)
    } else {
        Ok((t, c))
    }
}

/// A clip that is seen and not heard.
fn open_picture(p: &mut Project, id: u32) -> Result<&mut Clip> {
    let (t, c) = open_clip(p, id)?;
    if p.tracks[t].kind == Kind::Audio {
        return Err(EditError::Incompatible);
    }
    Ok(&mut p.tracks[t].clips[c])
}

/// A clip that shows a video or a picture.
fn open_media(p: &mut Project, id: u32) -> Result<&mut Clip> {
    let clip = open_picture(p, id)?;
    match clip.content {
        Content::Media { .. } => Ok(clip),
        Content::Text { .. } => Err(EditError::Incompatible),
    }
}

fn checked(style: TextStyle) -> Result<TextStyle> {
    if style.text.trim().is_empty() {
        return Err(EditError::Invalid);
    }
    Ok(TextStyle { size: style.size.clamp(10, 500), outline: style.outline.min(MAX_OUTLINE), ..style })
}

/// The main track, new and below everything else if there is none yet; `None` while it is locked.
fn open_main_track(p: &mut Project) -> Option<u32> {
    if let Some(t) = p.main_track() {
        return Some(&p.tracks[t]).filter(|t| !t.locked).map(|t| t.id);
    }
    let track = new_track(p, Kind::Video);
    p.main = Some(track.id);
    p.tracks.insert(lowest_seen(p), track);
    p.main
}

/// Under everything that is seen.
fn lowest_seen(p: &Project) -> usize {
    p.tracks.iter().position(|t| t.kind != Kind::Audio).unwrap_or(p.tracks.len())
}

/// Adds a track where what goes on it can be seen: titles on top, and pictures over all others but
/// under the titles that lie over those. Sound has no z-order and goes to the bottom.
fn add_track(p: &mut Project, kind: Kind) -> u32 {
    let track = new_track(p, kind);
    let id = track.id;
    let to = match kind {
        Kind::Audio => 0,
        Kind::Text => p.tracks.len(),
        Kind::Video | Kind::Image => {
            p.tracks.iter().rposition(|t| t.kind.is_picture()).map_or_else(|| lowest_seen(p), |t| t + 1)
        }
    };
    p.tracks.insert(to, track);
    id
}

/// A track that is not among the others yet.
fn new_track(p: &mut Project, kind: Kind) -> Track {
    let id = p.new_id();
    let taken = |n: u32| p.tracks.iter().any(|t| t.kind == kind && t.number == n);
    let number = (1..).find(|&n| !taken(n)).unwrap_or(1);
    Track {
        id,
        kind,
        number,
        name: String::new(),
        visible: true,
        locked: false,
        muted: false,
        subframe: false,
        clips: vec![],
    }
}

fn insert(p: &mut Project, kind: Kind, content: Content, track: Option<u32>, at: i64) -> Result<Option<u32>> {
    let rate = p.rate();
    let mut clip = Clip::new(content);
    let still = rate.sample_to_frame_round(STILL_SAMPLES);
    clip.len = p.source_len(&clip).unwrap_or(still).min(track_end(p, kind));
    let t = match track {
        Some(id) => {
            let t = open_track(p, id)?;
            if !p.tracks[t].kind.accepts(kind) {
                return Err(EditError::Incompatible);
            }
            t
        }
        None => free_track(p, kind, &clip, at)?,
    };
    if kind == Kind::Audio && Grid::of(p, &p.tracks[t]) == Grid::Frame {
        // Sound that ends inside a frame gives up that last part to end on the grid.
        let whole = rate.frame_to_sample(rate.sample_to_frame_floor(clip.len));
        if whole > 0 {
            clip.len = whole;
        }
    }
    place(p, t, clip, at).map(Some)
}

/// Whether `clip` can go on `track` right where it is wanted.
fn fits(p: &Project, track: &Track, clip: &Clip, at: i64) -> bool {
    let want = Grid::of(p, track).nearest(p.rate(), at);
    land(p, track, None, want, clip).is_ok_and(|(start, _)| start == from_grid(p, track, want))
}

/// Whether pictures on the tracks above `t` lie over what `clip` would show there.
fn covered(p: &Project, t: usize, clip: &Clip, at: i64) -> bool {
    if p.tracks[t].kind == Kind::Audio {
        return false;
    }
    let start = Grid::Frame.nearest(p.rate(), at);
    let above = p.tracks[t + 1..].iter().filter(|t| t.kind.is_picture());
    above.flat_map(|t| &t.clips).any(|c| c.start < start + clip.len && start < c.end())
}

/// The uppermost track of a kind with room at `at` and nothing over it there, or else a new one.
pub(crate) fn free_track(p: &mut Project, kind: Kind, clip: &Clip, at: i64) -> Result<usize> {
    let free = |t: usize| {
        let track = &p.tracks[t];
        let open = track.kind == kind && !track.locked && Some(track.id) != p.main;
        open && fits(p, track, clip, at) && !covered(p, t, clip, at)
    };
    match (0..p.tracks.len()).rev().find(|&t| free(t)) {
        Some(t) => Ok(t),
        None => {
            let id = add_track(p, kind);
            track_index(p, id)
        }
    }
}

/// Puts a new clip on a track, as near to `at` as there is room.
pub(crate) fn place(p: &mut Project, t: usize, clip: Clip, at: i64) -> Result<u32> {
    let track = &p.tracks[t];
    let want = Grid::of(p, track).nearest(p.rate(), at);
    if p.main_track() == Some(t) {
        let i = nearest_cut(&track.clips, want);
        let id = p.new_id();
        p.tracks[t].clips.insert(i, Clip { id, ..clip });
        return Ok(id);
    }
    let (start, len) = land(p, track, None, want, &clip)?;
    let id = p.new_id();
    put(&mut p.tracks[t], Clip { id, start, len, ..clip });
    Ok(id)
}

/// Moves the clips from `i` on to later, each no further than the one before it needs.
pub(crate) fn make_way(p: &mut Project, t: usize, i: usize) -> Result<()> {
    let end = track_end(p, p.tracks[t].kind);
    for i in i.max(1)..p.tracks[t].clips.len() {
        let track = &p.tracks[t];
        let (from, clip) = (track.clips[i - 1].end(), &track.clips[i]);
        if clip.start >= from {
            continue;
        }
        let (start, len) = if track.kind == Kind::Audio && Grid::of(p, track) == Grid::Frame {
            on_frame(p, clip, p.rate().sample_to_frame_ceil(from))
        } else {
            (from, clip.len)
        };
        if start + len > end {
            return Err(EditError::Full);
        }
        let clip = &mut p.tracks[t].clips[i];
        (clip.start, clip.len) = (start, len);
    }
    Ok(())
}

fn put(track: &mut Track, clip: Clip) {
    let at = track.clips.partition_point(|c| c.start < clip.start);
    track.clips.insert(at, clip);
}

fn relocate(p: &mut Project, id: u32, to: usize, (start, len): (i64, i64)) {
    if let Some((t, c)) = p.find_clip(id) {
        let clip = p.tracks[t].clips.remove(c);
        put(&mut p.tracks[to], Clip { start, len, ..clip });
    }
}

fn from_grid(p: &Project, track: &Track, at: i64) -> i64 {
    match (track.kind, Grid::of(p, track)) {
        (Kind::Audio, Grid::Frame) => p.rate().frame_to_sample(at),
        _ => at,
    }
}

/// Where a clip comes to rest.
enum Landing {
    At(i64, i64),
    /// On the main track there are only places between clips.
    Between(usize),
}

fn land_move(p: &Project, clip: u32, track: u32, at: i64) -> Result<(usize, Landing)> {
    let (from, c) = open_clip(p, clip)?;
    let to = open_track(p, track)?;
    let moving = &p.tracks[from].clips[c];
    let kind = p.clip_kind(moving).ok_or(EditError::NotFound)?;
    let target = &p.tracks[to];
    if !target.kind.accepts(kind) {
        return Err(EditError::Incompatible);
    }
    let want = Grid::of(p, target).nearest(p.rate(), at);
    if p.main_track() == Some(to) {
        let others: Vec<Clip> = target.clips.iter().filter(|c| c.id != clip).cloned().collect();
        return Ok((to, Landing::Between(nearest_cut(&others, want))));
    }
    let (start, len) = land(p, target, Some(clip), want, moving)?;
    Ok((to, Landing::At(start, len)))
}

/// Where a track of this kind ends, in its unit.
pub(crate) fn track_end(p: &Project, kind: Kind) -> i64 {
    if kind == Kind::Audio {
        MAX_SAMPLE
    } else {
        p.rate().sample_to_frame_floor(MAX_SAMPLE)
    }
}

/// Start and length of `clip`, in the unit of `track`, when dropped at grid line `want`.
fn land(p: &Project, track: &Track, skip: Option<u32>, want: i64, clip: &Clip) -> Result<(i64, i64)> {
    let rate = p.rate();
    let others = track.clips.iter().filter(|c| Some(c.id) != skip).map(|c| (c.start, c.end()));
    if track.kind != Kind::Audio || Grid::of(p, track) == Grid::Sample {
        let start = nearest_gap(others, want, clip.len, track_end(p, track.kind)).ok_or(EditError::Full)?;
        return Ok((start, clip.len));
    }
    let (frames, _) = frames_of(p, clip);
    let others = others.map(|(s, e)| (rate.sample_to_frame_floor(s), rate.sample_to_frame_ceil(e)));
    let last = rate.sample_to_frame_floor(MAX_SAMPLE);
    let first = nearest_gap(others, want, frames, last).ok_or(EditError::Full)?;
    Ok(on_frame(p, clip, first))
}

/// How many frames a sound takes up on the frame grid, and whether it fills them all.
fn frames_of(p: &Project, clip: &Clip) -> (i64, bool) {
    let rate = p.rate();
    let nearest = rate.sample_to_frame_round(clip.len);
    let whole = nearest > 0 && (clip.len - rate.frame_to_sample(nearest)).abs() <= 1;
    (if whole { nearest } else { rate.sample_to_frame_ceil(clip.len) }, whole)
}

/// Start and length of a sound that begins with frame `first`. The same number of frames spans one
/// sample more or less depending on where it starts (1601 or 1602 at 29.97), so whole frames are
/// what counts and the length follows.
pub(crate) fn on_frame(p: &Project, clip: &Clip, first: i64) -> (i64, i64) {
    let rate = p.rate();
    let start = rate.frame_to_sample(first);
    let (frames, whole) = frames_of(p, clip);
    if !whole {
        return (start, clip.len);
    }
    let left = p.reach(clip).map_or(i64::MAX, |r| r.ahead);
    (start, (rate.frame_to_sample(first + frames) - start).min(left))
}

/// The end of a sound that begins at `start`, on the frame line nearest to `want` that is not
/// beyond `high`; `None` if there is no line in between.
pub(crate) fn sound_end(rate: FrameRate, start: i64, high: i64, want: i64) -> Option<i64> {
    // The source may fall one sample short of the grid line it was cut for.
    let last = rate.sample_to_frame_floor(high + 1);
    let first = rate.sample_to_frame_ceil(start + 1);
    (first <= last).then(|| rate.frame_to_sample(want.clamp(first, last)).min(high))
}

/// The new start or end of a clip, in the unit of its track, held back by the source, the
/// neighbours and a minimum length of one unit.
fn trimmed(p: &Project, t: usize, c: usize, edge: Edge, at: i64) -> i64 {
    let rate = p.rate();
    let track = &p.tracks[t];
    let clip = &track.clips[c];
    let reach = p.reach(clip);
    let grid = Grid::of(p, track);
    let want = grid.line(rate, at);
    let main = p.main_track() == Some(t);
    // On the main track the others make way, as long as the film gets no longer than it can.
    let spare = (track_end(p, track.kind) - track.clips.last().map_or(0, Clip::end)).max(0);
    let snap_audio = track.kind == Kind::Audio && grid == Grid::Frame;
    match edge {
        Edge::Start => {
            let previous =
                if main { clip.start - spare } else { c.checked_sub(1).map_or(0, |i| track.clips[i].end()) };
            let low = reach.map_or(previous, |r| previous.max(clip.start - r.back));
            let high = clip.end() - 1;
            if !snap_audio {
                return want.clamp(low, high);
            }
            let (low, high) = (rate.sample_to_frame_ceil(low), rate.sample_to_frame_floor(high));
            if low > high {
                clip.start
            } else {
                rate.frame_to_sample(want.clamp(low, high))
            }
        }
        Edge::End => {
            let max = track_end(p, track.kind).max(clip.end());
            let next =
                if main { clip.end() + spare } else { track.clips.get(c + 1).map_or(max, |n| n.start) };
            let high = reach.map_or(next, |r| next.min(clip.start + r.ahead)).max(clip.start + 1);
            if !snap_audio {
                return want.clamp(clip.start + 1, high);
            }
            sound_end(rate, clip.start, high, want).unwrap_or(clip.end())
        }
    }
}

pub(crate) fn split(p: &mut Project, ties: &mut Ties, left: u32, at: i64) -> Result<u32> {
    let (t, c) = open_clip(p, left)?;
    let track = &p.tracks[t];
    let at = from_grid(p, track, Grid::of(p, track).nearest(p.rate(), at));
    let clip = &track.clips[c];
    if at <= clip.start || at >= clip.end() {
        return Err(EditError::OutsideClip);
    }
    let cut = at - clip.start;
    let mut right = Clip { start: at, len: clip.len - cut, transition: None, ..clip.clone() };
    p.skip(&mut right, cut);
    right.motion.enter = None;
    right.sound.fade_in = 0;
    let id = p.new_id();
    right.id = id;
    let clips = &mut p.tracks[t].clips;
    clips[c].len = cut;
    clips[c].motion.leave = None;
    clips[c].sound.fade_out = 0;
    clips.insert(c + 1, right);
    ties.split(left, id);
    Ok(id)
}

/// Begins a clip earlier in its source, and shortens it if that is not enough, until it fits.
fn keep_inside(p: &Project, clip: &mut Clip) {
    clip.source_in = p.source_len(clip).map_or(0, |n| clip.source_in.min(n - 1));
    let Some(reach) = p.reach(clip) else { return };
    let over = clip.len - reach.ahead;
    p.skip(clip, if reach.back < 0 { -reach.back } else { -over.clamp(0, reach.back) });
    if let Some(reach) = p.reach(clip) {
        clip.len = clip.len.min(reach.ahead);
    }
}

/// Swaps the canvas. When the rate changes, picture clips move to the new frame grid so that cuts
/// that touched still touch; sound stays where it is.
fn update_composition(p: &mut Project, composition: Composition) {
    let (old, new) = (p.rate(), composition.rate());
    p.composition = composition;
    if old == new {
        return;
    }
    for t in 0..p.tracks.len() {
        if p.tracks[t].kind == Kind::Audio {
            continue;
        }
        let (mut old_end, mut new_end) = (0, 0);
        for c in 0..p.tracks[t].clips.len() {
            let mut clip = p.tracks[t].clips[c].clone();
            let touching = c > 0 && clip.start == old_end;
            old_end = clip.end();
            clip.start = if touching { new_end } else { old.convert_frame(clip.start, new).max(new_end) };
            clip.len = (old.convert_frame(old_end, new) - clip.start).max(1);
            clip.source_in = old.convert_frame(clip.source_in, new);
            clip.run = old.convert_frame(clip.run, new);
            clip.move_keys(|at| old.convert_frame(at, new));
            clip.motion = clip.motion.at_rate(old, new);
            keep_inside(p, &mut clip);
            clip.transition = clip.transition.map(|t| {
                let len = old.convert_frame(t.len, new);
                Transition { len, ..t }.held(new)
            });
            new_end = clip.end();
            p.tracks[t].clips[c] = clip;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::*;
    use crate::transition::TransitionKind;
    use Command::*;

    const SEC: i64 = 1_000_000;

    fn off(p: &mut Project) {
        p.run(SetQuantize { on: false }).unwrap();
    }

    fn set(p: &mut Project, track: u32, flag: TrackFlag, on: bool) {
        p.run(SetTrack { track, flag, on }).unwrap();
    }

    #[test]
    fn visual_moves_land_on_frames_whatever_the_setting() {
        for quantize in [true, false] {
            let mut p = project(ntsc());
            p.run(SetQuantize { on: quantize }).unwrap();
            let t = p.add_track(Kind::Video);
            let a = p.add_asset(Kind::Video, 2 * SEC);
            let c = p.put(a, t, 0);
            let near_10 = p.at(10) + 700;
            p.run(MoveClip { clip: c, track: t, at: near_10 }).unwrap();
            assert_eq!(p.clip(c).start, 10);
            let near_11 = p.at(10) + 900;
            p.run(MoveClip { clip: c, track: t, at: near_11 }).unwrap();
            assert_eq!(p.clip(c).start, 11);
        }
    }

    #[test]
    fn audio_snaps_only_when_quantized() {
        let mut p = project(ntsc());
        let t = p.add_track(Kind::Audio);
        let a = p.add_asset(Kind::Audio, 2 * SEC);
        let c = p.put(a, t, 0);
        let raw = p.at(10) + 123;

        p.run(MoveClip { clip: c, track: t, at: raw }).unwrap();
        assert_eq!(p.clip(c).start, p.at(10));

        set(&mut p, t, TrackFlag::Subframe, true);
        p.run(MoveClip { clip: c, track: t, at: raw }).unwrap();
        assert_eq!(p.clip(c).start, raw);

        set(&mut p, t, TrackFlag::Subframe, false);
        off(&mut p);
        p.run(MoveClip { clip: c, track: t, at: raw + 1 }).unwrap();
        assert_eq!(p.clip(c).start, raw + 1);
    }

    #[test]
    fn audio_trims_to_the_sample_when_free() {
        let mut p = project(fps(30));
        let t = p.add_track(Kind::Audio);
        let a = p.add_asset(Kind::Audio, 2 * SEC);
        let c = p.put(a, t, 0);
        p.run(TrimStart { clip: c, at: 1000 }).unwrap();
        assert_eq!(p.span(c), (1600, 96_000 - 1600, 1600));
        off(&mut p);
        p.run(TrimStart { clip: c, at: 1777 }).unwrap();
        p.run(TrimEnd { clip: c, at: 50_001 }).unwrap();
        assert_eq!(p.span(c), (1777, 50_001 - 1777, 1777));
    }

    #[test]
    fn drop_on_occupied_goes_to_nearest_gap() {
        let mut p = project(fps(30));
        let t = p.add_track(Kind::Video);
        let a = p.add_asset(Kind::Video, SEC); // 30 frames
        let first = p.put(a, t, p.at(0));
        let second = p.put(a, t, p.at(50));
        let third = p.put(a, t, p.at(100));
        assert_eq!((p.clip(first).start, p.clip(second).start), (0, 50));

        // Over the first clip: the 20-frame hole is too small, 80..100 as well; 130 is the room.
        p.run(MoveClip { clip: third, track: t, at: p.at(20) }).unwrap();
        assert_eq!(p.clip(third).start, 80);
        // Left and right gaps are equally near only in distance; the nearer one wins.
        p.run(MoveClip { clip: first, track: t, at: p.at(62) }).unwrap();
        assert_eq!(p.clip(first).start, 20);
    }

    const HOUR: i64 = 3600 * SEC;

    #[test]
    fn a_full_track_takes_nothing_more() {
        for kind in [Kind::Audio, Kind::Video] {
            for quantize in [true, false] {
                let mut p = project(ntsc());
                p.run(SetQuantize { on: quantize }).unwrap();
                let (full, other) = (p.add_track(kind), p.add_track(kind));
                let a = p.add_asset(kind, 10 * HOUR);
                p.put(a, full, 0);
                p.put(a, full, MAX_SAMPLE / 24 * 10 + 10_000);
                let clip = p.put(a, other, 0);
                let before = p.clone();
                // Only the last four hours are free.
                assert_eq!(p.run(MoveClip { clip, track: full, at: MAX_SAMPLE }), Err(EditError::Full));
                assert_eq!(resolve_move(&p, clip, full, MAX_SAMPLE), Err(EditError::Full));
                let insert = InsertMedia { asset: a, track: Some(full), at: MAX_SAMPLE, over: false };
                assert_eq!(p.run(insert), Err(EditError::Full));
                assert_eq!(p, before, "{kind:?}, quantize {quantize}");
            }
        }
    }

    #[test]
    fn without_room_on_a_track_new_media_gets_another() {
        let mut p = project(fps(30));
        let a = p.add_asset(Kind::Audio, 10 * HOUR);
        // One after the other, the way the app adds several files.
        for clips in 1..=5 {
            let at = p.tracks.iter().flat_map(|t| &t.clips).map(Clip::end).max().unwrap_or(0);
            p.run(InsertMedia { asset: a, track: None, at, over: false }).unwrap();
            assert_eq!(p.tracks.iter().map(|t| t.clips.len()).sum::<usize>(), clips);
            assert!(p.tracks.iter().flat_map(|t| &t.clips).all(|c| c.end() <= MAX_SAMPLE));
        }
    }

    #[test]
    fn a_file_of_more_than_a_day_is_cut_to_one() {
        for kind in [Kind::Audio, Kind::Video] {
            let mut p = project(ntsc());
            let a = p.add_asset(kind, 25 * HOUR);
            let clip =
                p.run(InsertMedia { asset: a, track: None, at: p.at(100), over: false }).unwrap().unwrap();
            let end = p.to_sample(&p.tracks[0], p.clip(clip).end());
            assert!((MAX_SAMPLE - 1602..=MAX_SAMPLE).contains(&end), "{kind:?} ends at {end}");
        }
    }

    #[test]
    fn adjacent_audio_never_overlaps_at_2997() {
        let mut p = project(ntsc());
        let t = p.add_track(Kind::Audio);
        let a = p.add_asset(Kind::Audio, 60 * SEC);
        let first = p.put(a, t, 0);
        p.run(TrimEnd { clip: first, at: p.at(10) }).unwrap();
        let second = p.put(a, t, p.at(300));
        p.run(TrimEnd { clip: second, at: p.at(317) }).unwrap();
        for f in 0..200 {
            p.run(MoveClip { clip: second, track: t, at: p.at(f + 10) }).unwrap();
            assert_eq!(p.clip(second).start, p.at(f + 10));
            assert_eq!(p.clip(second).end(), p.at(f + 27), "end left the grid at {f}");
            p.run(MoveClip { clip: first, track: t, at: p.at(f) }).unwrap();
            assert_eq!(p.clip(first).start, p.at(f), "neighbour pushed it away at {f}");
            assert_eq!(p.clip(first).end(), p.clip(second).start);
        }
    }

    #[test]
    fn split_partitions_exactly() {
        let mut p = project(ntsc());
        let t = p.add_track(Kind::Video);
        let a = p.add_asset(Kind::Video, 10 * SEC);
        let left = p.put(a, t, p.at(7));
        p.run(TrimStart { clip: left, at: p.at(12) }).unwrap();
        let (start, len, source_in) = p.span(left);
        let right = p.run(Split { clip: left, at: p.at(100) }).unwrap().unwrap();
        assert_eq!(p.span(left), (start, 100 - start, source_in));
        assert_eq!(p.span(right), (100, len - (100 - start), source_in + 100 - start));
        assert_eq!(p.track_of(right), t);
    }

    #[test]
    fn split_at_edges_or_outside_fails() {
        let mut p = project(fps(30));
        let t = p.add_track(Kind::Video);
        let a = p.add_asset(Kind::Video, SEC);
        let c = p.put(a, t, p.at(10));
        let before = p.clone();
        for f in [0, 9, 10, 40, 41] {
            assert_eq!(p.run(Split { clip: c, at: p.at(f) }), Err(EditError::OutsideClip), "frame {f}");
            assert_eq!(p, before);
        }
        assert!(p.run(Split { clip: c, at: p.at(39) }).is_ok());
    }

    #[test]
    fn trim_stops_at_source_and_neighbour() {
        let mut p = project(fps(30));
        let t = p.add_track(Kind::Video);
        let a = p.add_asset(Kind::Video, SEC);
        let left = p.put(a, t, 0);
        let right = p.put(a, t, p.at(40));
        // Past the end of the source.
        p.run(TrimEnd { clip: left, at: p.at(35) }).unwrap();
        assert_eq!(p.span(left), (0, 30, 0));
        // Before the first source frame.
        p.run(TrimStart { clip: right, at: p.at(35) }).unwrap();
        assert_eq!(p.span(right), (40, 30, 0));
        // Into the neighbour: a picture has no source limit, so only the neighbour stops it.
        let i = p.add_asset(Kind::Image, 0);
        let pic = p.put(i, t, p.at(70));
        p.run(TrimStart { clip: right, at: p.at(50) }).unwrap();
        p.run(TrimStart { clip: pic, at: p.at(60) }).unwrap();
        assert_eq!(p.clip(pic).start, 70);
        p.run(TrimStart { clip: right, at: p.at(20) }).unwrap();
        assert_eq!(p.span(right), (40, 30, 0));
    }

    #[test]
    fn trim_keeps_one_unit() {
        let mut p = project(fps(30));
        let t = p.add_track(Kind::Video);
        let a = p.add_asset(Kind::Video, SEC);
        let c = p.put(a, t, 0);
        p.run(TrimStart { clip: c, at: p.at(300) }).unwrap();
        assert_eq!(p.span(c), (29, 1, 29));
        p.run(TrimEnd { clip: c, at: 0 }).unwrap();
        assert_eq!(p.span(c), (29, 1, 29));
    }

    #[test]
    fn locked_track_rejects_every_clip_edit() {
        let mut p = project(fps(30));
        let t = p.add_track(Kind::Video);
        let free = p.add_track(Kind::Video);
        let words = p.add_track(Kind::Text);
        let a = p.add_asset(Kind::Video, SEC);
        let c = p.put(a, t, 0);
        let other = p.put(a, free, 0);
        let title = p.run(InsertText { style: style("hi"), track: Some(words), at: 0 }).unwrap().unwrap();
        set(&mut p, t, TrackFlag::Locked, true);
        set(&mut p, words, TrackFlag::Locked, true);
        let before = p.clone();
        let placement = Placement::default();
        for command in [
            InsertMedia { asset: a, track: Some(t), at: p.at(60), over: false },
            InsertText { style: style("x"), track: Some(words), at: p.at(200) },
            MoveClip { clip: c, track: t, at: p.at(5) },
            MoveClip { clip: c, track: free, at: p.at(60) },
            MoveClip { clip: other, track: t, at: p.at(60) },
            TrimStart { clip: c, at: p.at(5) },
            TrimEnd { clip: c, at: p.at(5) },
            Split { clip: c, at: p.at(5) },
            Nudge { clip: c, by: 1 },
            DeleteClip { clip: c },
            SetText { clip: title, style: style("no") },
            SetPlacement { clip: c, placement, at: 0 },
            SetKey { clip: c, at: 0, on: true },
            SetMotion { clip: c, motion: Motion::default() },
            SetCrop { clip: c, crop: Crop::default() },
            SetMirror { clip: c, on: true },
            RemoveTrack { track: t },
            SetTransition { clip: c, transition: None },
            SetTransitions { track: t, transition: None },
            SetSpeed { clip: c, speed: 500 },
            Freeze { clip: c, at: p.at(5) },
            Duplicate { clip: c },
            SetSound { clip: c, sound: Sound::default() },
            DetachSound { clip: c },
            LiftClip { clip: c, to: 0, at: 0 },
        ] {
            assert_eq!(p.run(command.clone()), Err(EditError::Locked), "{command:?}");
            assert_eq!(p, before);
        }
        set(&mut p, t, TrackFlag::Visible, false);
        set(&mut p, t, TrackFlag::Muted, true);
        p.run(MoveTrack { track: t, to: 2 }).unwrap();
        set(&mut p, t, TrackFlag::Locked, false);
        p.run(DeleteClip { clip: c }).unwrap();
    }

    #[test]
    fn vertical_move_checks_compatibility() {
        let mut p = project(fps(30));
        let video = p.add_track(Kind::Video);
        let image = p.add_track(Kind::Image);
        let text = p.add_track(Kind::Text);
        let audio = p.add_track(Kind::Audio);
        let a = p.add_asset(Kind::Video, SEC);
        let c = p.put(a, video, 0);
        for bad in [text, audio] {
            assert_eq!(p.run(MoveClip { clip: c, track: bad, at: 0 }), Err(EditError::Incompatible));
        }
        p.run(MoveClip { clip: c, track: image, at: p.at(3) }).unwrap();
        assert_eq!((p.track_of(c), p.clip(c).start), (image, 3));
        assert!(p.track(video).is_none(), "a track goes with its last clip");
    }

    #[test]
    fn move_track_changes_z() {
        let mut p = project(fps(30));
        let (a, b, c) = (p.add_track(Kind::Video), p.add_track(Kind::Text), p.add_track(Kind::Image));
        let order = |p: &Project| p.tracks.iter().map(|t| t.id).collect::<Vec<_>>();
        assert_eq!(order(&p), [a, c, b], "pictures go under the titles");
        p.run(MoveTrack { track: a, to: 2 }).unwrap();
        assert_eq!(order(&p), [c, b, a]);
        p.run(MoveTrack { track: a, to: 99 }).unwrap();
        assert_eq!(order(&p), [c, b, a]);
        // Sound has no z-order, so a new audio track goes under the pictures.
        let music = p.add_track(Kind::Audio);
        assert_eq!(order(&p), [music, c, b, a]);
    }

    #[test]
    fn a_new_layer_leaves_the_titles_in_sight() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, SEC);
        let title = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        let mut add = |over| {
            let clip = p.run(InsertMedia { asset: v, track: None, at: p.at(5), over }).unwrap().unwrap();
            p.track_of(clip)
        };
        let (first, second) = (add(false), add(true));
        let order: Vec<u32> = p.tracks.iter().map(|t| t.id).collect();
        assert_eq!(order, [first, second, p.track_of(title)]);
    }

    #[test]
    fn nothing_new_goes_on_a_track_that_is_covered_there() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, SEC);
        let i = p.add_asset(Kind::Image, 0);
        let title =
            |p: &mut Project, f| p.run(InsertText { style: style("a"), track: None, at: p.at(f) }).unwrap();
        let first = title(&mut p, 0).unwrap();
        let words = p.track_of(first);
        let layer =
            p.run(InsertMedia { asset: v, track: None, at: p.at(100), over: false }).unwrap().unwrap();
        let below = p.track_of(layer);
        // Someone puts the picture over the words by hand.
        p.run(MoveTrack { track: below, to: 9 }).unwrap();
        let hidden = title(&mut p, 105).unwrap();
        assert_ne!(p.track_of(hidden), words);
        assert_eq!(p.tracks.last().unwrap().id, p.track_of(hidden));
        // Where nothing lies over them, the words before are good enough.
        p.run(DeleteClip { clip: hidden }).unwrap();
        let free = title(&mut p, 130).unwrap();
        assert_eq!(p.track_of(free), words);

        // The same goes for pictures under pictures.
        p.run(InsertMedia { asset: i, track: None, at: p.at(300), over: false }).unwrap();
        let over = p.run(InsertMedia { asset: v, track: None, at: p.at(310), over: false }).unwrap().unwrap();
        assert_ne!(p.track_of(over), below);
        assert_eq!(p.clip(over).start, 310);
    }

    #[test]
    fn a_track_goes_with_its_last_clip() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, SEC);
        let (a, b, bare) = (p.add_track(Kind::Video), p.add_track(Kind::Video), p.add_track(Kind::Video));
        let (first, second) = (p.put(v, a, 0), p.put(v, b, 0));
        p.run(MoveClip { clip: second, track: a, at: p.at(30) }).unwrap();
        assert!(p.track(b).is_none());
        assert!(p.track(bare).is_some(), "it is there to be filled");
        p.run(RenameTrack { track: a, name: "Logo".into() }).unwrap();
        for clip in [first, second] {
            p.run(DeleteClip { clip }).unwrap();
        }
        assert!(p.track(a).is_some(), "a name is worth keeping");
        check(&p);
    }

    #[test]
    fn a_track_can_have_a_name() {
        let mut p = project(fps(30));
        let t = p.add_track(Kind::Video);
        set(&mut p, t, TrackFlag::Locked, true);
        let mut name = |name: &str| {
            p.run(RenameTrack { track: t, name: name.into() }).unwrap();
            p.track(t).unwrap().name.clone()
        };
        assert_eq!(name("  Alt yazı "), "Alt yazı");
        assert_eq!(name(&"ş".repeat(100)), "ş".repeat(40));
        assert_eq!(name(" "), "");
        assert_eq!(p.run(RenameTrack { track: 999, name: "x".into() }), Err(EditError::NotFound));
    }

    #[test]
    fn a_clip_between_two_tracks_gets_one_of_its_own() {
        let mut p = project(fps(30));
        let (t, clips) = row(&mut p, 2);
        let title = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        set(&mut p, t, TrackFlag::Muted, true);
        let lift = LiftClip { clip: clips[1], to: 1, at: p.at(12) + 100 };
        assert_eq!(resolve_lift(&p, clips[1], 1, p.at(12) + 100), Ok(p.at(12)));
        p.run(lift).unwrap();
        let own = p.track_of(clips[1]);
        assert_eq!(p.tracks.iter().map(|t| t.id).collect::<Vec<_>>(), [t, own, p.track_of(title)]);
        assert_eq!((p.clip(clips[1]).start, p.track(own).unwrap().kind), (12, Kind::Video));
        assert!(p.track(own).unwrap().muted, "it stays as silent as it was");
        // The only clip of a track takes its place along.
        p.run(LiftClip { clip: clips[1], to: 99, at: 0 }).unwrap();
        assert_eq!(p.tracks.iter().map(|t| t.id).collect::<Vec<_>>().len(), 3);
        assert_eq!(p.tracks.last().unwrap().id, p.track_of(clips[1]));
        set(&mut p, t, TrackFlag::Locked, true);
        assert_eq!(p.run(LiftClip { clip: clips[0], to: 0, at: 0 }), Err(EditError::Locked));
        check(&p);
    }

    #[test]
    fn tracks_are_numbered_per_kind() {
        let mut p = project(fps(30));
        let (a, b) = (p.add_track(Kind::Video), p.add_track(Kind::Video));
        let t = p.add_track(Kind::Text);
        let n = |p: &Project, id| p.track(id).unwrap().number;
        assert_eq!((n(&p, a), n(&p, b), n(&p, t)), (1, 2, 1));
        p.run(RemoveTrack { track: a }).unwrap();
        let c = p.add_track(Kind::Video);
        assert_eq!(n(&p, c), 1);
    }

    #[test]
    fn insert_without_a_track_uses_a_free_one_or_makes_one() {
        let mut p = project(fps(30));
        let a = p.add_asset(Kind::Video, SEC);
        let first = p.run(InsertMedia { asset: a, track: None, at: 0, over: false }).unwrap().unwrap();
        let t = p.track_of(first);
        let after = p.run(InsertMedia { asset: a, track: None, at: p.at(30), over: false }).unwrap().unwrap();
        assert_eq!(p.track_of(after), t);
        // The spot is taken: a new layer on top instead of a shift in time.
        let over = p.run(InsertMedia { asset: a, track: None, at: p.at(10), over: false }).unwrap().unwrap();
        assert_ne!(p.track_of(over), t);
        assert_eq!(p.clip(over).start, 10);
        assert_eq!(p.tracks.last().unwrap().id, p.track_of(over));
    }

    #[test]
    fn stills_and_titles_start_with_three_seconds() {
        let mut p = project(ntsc());
        let i = p.add_asset(Kind::Image, 0);
        let pic = p.run(InsertMedia { asset: i, track: None, at: 0, over: false }).unwrap().unwrap();
        let title = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        assert_eq!((p.clip(pic).len, p.clip(title).len), (90, 90));
        p.run(TrimEnd { clip: title, at: p.at(400) }).unwrap();
        assert_eq!(p.clip(title).len, 400);
        p.run(TrimStart { clip: title, at: p.at(10) }).unwrap();
        p.run(TrimStart { clip: title, at: p.at(2) }).unwrap();
        assert_eq!(p.span(title), (2, 398, 0));
    }

    #[test]
    fn foreign_fps_length_floors_to_project_frames() {
        let mut p = project(ntsc());
        let a = p.add_asset(Kind::Video, SEC); // 25 fps, one second
        let c = p.run(InsertMedia { asset: a, track: None, at: 0, over: false }).unwrap().unwrap();
        assert_eq!(p.clip(c).len, 29);
    }

    #[test]
    fn a_copy_goes_right_after_or_to_another_track() {
        let mut p = project(fps(30));
        let (t, clips) = row(&mut p, 2);
        p.run(TrimStart { clip: clips[1], at: p.at(40) }).unwrap();
        let copy = p.run(Duplicate { clip: clips[1] }).unwrap().unwrap();
        assert_eq!((p.track_of(copy), p.span(copy)), (t, (60, 20, 10)));
        // Its place is taken now.
        let above = p.run(Duplicate { clip: clips[1] }).unwrap().unwrap();
        assert_ne!(p.track_of(above), t);
        assert_eq!(p.span(above), (60, 20, 10));
        let title = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        let again = p.run(Duplicate { clip: title }).unwrap().unwrap();
        assert_eq!((p.track_of(again), p.span(again)), (p.track_of(title), (90, 90, 0)));
        assert_eq!(p.clip(again).content, p.clip(title).content);
        set(&mut p, t, TrackFlag::Locked, true);
        assert_eq!(p.run(Duplicate { clip: clips[0] }), Err(EditError::Locked));
    }

    #[test]
    fn a_copied_sound_stays_on_the_grid() {
        let mut p = project(ntsc());
        let a = p.add_asset(Kind::Audio, SEC);
        let mut clip =
            p.run(InsertMedia { asset: a, track: None, at: p.at(3), over: false }).unwrap().unwrap();
        for _ in 0..5 {
            let end = p.clip(clip).end();
            clip = p.run(Duplicate { clip }).unwrap().unwrap();
            let start = p.clip(clip).start;
            assert_eq!((start, start), (end, p.at(p.rate().sample_to_frame_floor(start))));
        }
        assert_eq!(p.tracks.len(), 1);
    }

    #[test]
    fn nudge_steps_one_unit() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, SEC);
        let a = p.add_asset(Kind::Audio, SEC);
        let clip = p.run(InsertMedia { asset: v, track: None, at: 0, over: false }).unwrap().unwrap();
        let sound = p.run(InsertMedia { asset: a, track: None, at: 0, over: false }).unwrap().unwrap();
        p.run(Nudge { clip, by: 2 }).unwrap();
        p.run(Nudge { clip, by: -1 }).unwrap();
        assert_eq!(p.clip(clip).start, 1);
        p.run(Nudge { clip: sound, by: 1 }).unwrap();
        assert_eq!(p.clip(sound).start, 1600);
        off(&mut p);
        p.run(Nudge { clip: sound, by: -1 }).unwrap();
        assert_eq!(p.clip(sound).start, 1600 - 48);
        p.run(Nudge { clip, by: -9 }).unwrap();
        assert_eq!(p.clip(clip).start, 0);
    }

    #[test]
    fn rate_change_keeps_adjacent_cuts_adjacent() {
        let mut p = project(fps(60));
        let t = p.add_track(Kind::Video);
        let a = p.add_asset(Kind::Video, 10 * SEC);
        let first = p.put(a, t, 0);
        let mut last = first;
        for f in [101, 203, 333, 334, 335, 477] {
            last = p.run(Split { clip: last, at: p.at(f) }).unwrap().unwrap();
        }
        let composition = Composition::new(1280, 720, FrameRate::new(24_000, 1001).unwrap()).unwrap();
        p.run(UpdateComposition { composition }).unwrap();
        let clips = &p.tracks[0].clips;
        assert_eq!(clips.len(), 7);
        for pair in clips.windows(2) {
            assert_eq!(pair[0].end(), pair[1].start);
        }
        assert_eq!(p.composition.width(), 1280);
        check(&p);
    }

    #[test]
    fn rate_change_leaves_no_hole_when_a_source_runs_short() {
        let mut p = project(fps(25));
        let t = p.add_track(Kind::Video);
        let a = p.add_asset(Kind::Video, SEC);
        let first = p.put(a, t, 0);
        let second = p.put(a, t, p.at(25));
        let composition = Composition::new(1920, 1080, ntsc()).unwrap();
        p.run(UpdateComposition { composition }).unwrap();
        // One second is 29.97 frames: the source has 29 whole ones although the cut was at 30.
        assert_eq!(p.span(first), (0, 29, 0));
        assert_eq!(p.clip(second).start, 29);
        check(&p);
    }

    #[test]
    fn times_beyond_a_day_are_refused_instead_of_overflowing() {
        let mut p = project(fps(30));
        let a = p.add_asset(Kind::Image, 0);
        let c = p.run(InsertMedia { asset: a, track: None, at: i64::MAX, over: false }).unwrap().unwrap();
        assert!(p.clip(c).end() < i64::MAX / 1_000_000);
        p.run(TrimEnd { clip: c, at: i64::MAX }).unwrap();
        p.run(Nudge { clip: c, by: i64::MIN }).unwrap();
        check(&p);
    }

    /// One second long clips, one after another from the start of a new track.
    fn row(p: &mut Project, count: i64) -> (u32, Vec<u32>) {
        let t = p.add_track(Kind::Video);
        let a = p.add_asset(Kind::Video, SEC);
        let frames = p.rate().us_to_frames(SEC);
        (t, (0..count).map(|i| p.put(a, t, p.at(i * frames))).collect())
    }

    /// Makes a command for a track and its clips.
    type Change = fn(&Project, u32, &[u32]) -> Command;

    fn wipe(len: i64) -> Option<Transition> {
        Some(Transition { kind: TransitionKind::WipeLeft, len })
    }

    #[test]
    fn a_transition_sits_on_a_cut_and_moves_nothing() {
        let mut p = project(fps(30));
        let (_, clips) = row(&mut p, 2);
        let before = p.clone();
        p.run(SetTransition { clip: clips[1], transition: wipe(15) }).unwrap();
        assert_eq!(p.clip(clips[1]).transition, wipe(15));
        assert_eq!((p.span(clips[0]), p.span(clips[1])), (before.span(clips[0]), before.span(clips[1])));
        assert_eq!(p.duration_frames(), before.duration_frames());
        check(&p);
        p.run(SetTransition { clip: clips[1], transition: None }).unwrap();
        assert_eq!(p, before);
    }

    #[test]
    fn a_transition_needs_two_pictures_that_touch() {
        let mut p = project(fps(30));
        let (t, clips) = row(&mut p, 2);
        let set = |clip| SetTransition { clip, transition: wipe(10) };
        assert_eq!(p.run(set(clips[0])), Err(EditError::Invalid), "nothing before it");
        assert_eq!(p.run(set(999)), Err(EditError::NotFound));
        p.run(MoveClip { clip: clips[1], track: t, at: p.at(31) }).unwrap();
        assert_eq!(p.run(set(clips[1])), Err(EditError::Invalid), "a gap in between");
        // There is nothing to take away either, and that is no mistake.
        p.run(SetTransition { clip: clips[1], transition: None }).unwrap();

        let song = p.add_asset(Kind::Audio, SEC);
        let music = p.add_track(Kind::Audio);
        p.put(song, music, 0);
        let second = p.put(song, music, p.at(30));
        assert_eq!(p.run(set(second)), Err(EditError::Incompatible));
        assert_eq!(
            p.run(SetTransitions { track: music, transition: wipe(10) }),
            Err(EditError::Incompatible)
        );
    }

    #[test]
    fn a_transition_lasts_from_one_frame_to_three_seconds() {
        let mut p = project(ntsc());
        let (_, clips) = row(&mut p, 2);
        for (asked, kept) in [(i64::MIN, 1), (0, 1), (12, 12), (90, 90), (i64::MAX, 90)] {
            p.run(SetTransition { clip: clips[1], transition: wipe(asked) }).unwrap();
            assert_eq!(p.clip(clips[1]).transition, wipe(kept), "asked for {asked}");
        }
    }

    #[test]
    fn every_cut_of_a_track_gets_the_same_transition_at_once() {
        let mut p = project(fps(30));
        let (t, clips) = row(&mut p, 5);
        let (_, others) = row(&mut p, 2);
        p.run(DeleteClip { clip: clips[2] }).unwrap();
        let of = |p: &Project, id: u32| p.clip(id).transition;
        p.run(SetTransitions { track: t, transition: wipe(8) }).unwrap();
        assert_eq!([0, 1, 3, 4].map(|i| of(&p, clips[i])), [None, wipe(8), None, wipe(8)]);
        assert_eq!(of(&p, others[1]), None, "another track is left alone");
        p.run(SetTransitions { track: t, transition: None }).unwrap();
        assert!(clips.iter().filter(|c| p.find_clip(**c).is_some()).all(|c| of(&p, *c).is_none()));
    }

    #[test]
    fn a_transition_goes_when_its_cut_does() {
        let changes: [Change; 6] = [
            |_, _, c| DeleteClip { clip: c[0] },
            |p, _, c| TrimEnd { clip: c[0], at: p.at(20) },
            |p, _, c| TrimStart { clip: c[1], at: p.at(40) },
            |p, t, c| MoveClip { clip: c[1], track: t, at: p.at(200) },
            |p, t, c| MoveClip { clip: c[0], track: t, at: p.at(200) },
            // Next to another clip now, but that is another cut.
            |p, t, c| MoveClip { clip: c[1], track: t, at: p.at(90) },
        ];
        for (i, change) in changes.into_iter().enumerate() {
            let mut p = project(fps(30));
            let (t, clips) = row(&mut p, 3);
            p.run(SetTransition { clip: clips[1], transition: wipe(10) }).unwrap();
            p.run(change(&p.clone(), t, &clips)).unwrap();
            assert!(p.tracks[0].clips.iter().all(|c| c.transition.is_none()), "change {i}: {p:#?}");
            check(&p);
        }
    }

    #[test]
    fn a_transition_stays_while_its_cut_does() {
        let changes: [Change; 5] = [
            |p, t, c| MoveClip { clip: c[1], track: t, at: p.at(30) },
            |p, _, c| TrimStart { clip: c[0], at: p.at(9) },
            |p, _, c| TrimEnd { clip: c[1], at: p.at(50) },
            |p, _, c| Split { clip: c[0], at: p.at(12) },
            |_, _, c| DeleteClip { clip: c[2] },
        ];
        for (i, change) in changes.into_iter().enumerate() {
            let mut p = project(fps(30));
            let (t, clips) = row(&mut p, 3);
            p.run(SetTransition { clip: clips[1], transition: wipe(10) }).unwrap();
            p.run(change(&p.clone(), t, &clips)).unwrap();
            assert_eq!(p.clip(clips[1]).transition, wipe(10), "change {i}");
            check(&p);
        }
    }

    #[test]
    fn a_split_makes_a_plain_cut() {
        let mut p = project(fps(30));
        let (_, clips) = row(&mut p, 3);
        p.run(SetTransition { clip: clips[1], transition: wipe(10) }).unwrap();
        p.run(SetTransition { clip: clips[2], transition: wipe(6) }).unwrap();
        let right = p.run(Split { clip: clips[1], at: p.at(45) }).unwrap().unwrap();
        let kept = [clips[1], right, clips[2]].map(|c| p.clip(c).transition);
        assert_eq!(kept, [wipe(10), None, wipe(6)]);
    }

    #[test]
    fn a_transition_keeps_its_time_at_another_rate() {
        let mut p = project(fps(60));
        let (_, clips) = row(&mut p, 3);
        p.run(SetTransition { clip: clips[1], transition: wipe(30) }).unwrap();
        p.run(SetTransition { clip: clips[2], transition: wipe(1) }).unwrap();
        let composition = Composition::new(1920, 1080, FrameRate::new(24, 1).unwrap()).unwrap();
        p.run(UpdateComposition { composition }).unwrap();
        assert_eq!([1, 2].map(|i| p.clip(clips[i]).transition), [wipe(12), wipe(1)]);
        check(&p);
    }

    fn check(p: &Project) {
        assert_eq!(p.validate(), Ok(()), "{p:#?}");
    }

    fn some_motion(a: i64, b: i64) -> Motion {
        use crate::pose::{Cycle, CycleKind, Move, MoveKind};
        Motion {
            enter: (a % 2 == 0).then_some(Move { kind: MoveKind::Rise, len: a }),
            leave: (a % 3 == 0).then_some(Move { kind: MoveKind::Pop, len: b }),
            cycle: (b % 2 == 0).then_some(Cycle { kind: CycleKind::Turn, len: b, from: a }),
        }
    }

    /// Any sequence of commands leaves tracks sorted, free of overlap and inside their source.
    #[test]
    fn invariants_hold() {
        let mut seed = 0x9E37_79B9_7F4A_7C15u64;
        let mut roll = move |n: i64| {
            seed ^= seed << 13;
            seed ^= seed >> 7;
            seed ^= seed << 17;
            (seed % n as u64) as i64
        };
        for round in 0..20 {
            let mut p = project(FrameRate::PRESETS[round % 8]);
            p.magnet = round % 3 > 0;
            let media: Vec<u32> = [
                (Kind::Video, 2_345_678),
                (Kind::Video, 40_000),
                (Kind::Image, 0),
                (Kind::Audio, 1_234_567),
                (Kind::Audio, 9_000),
            ]
            .map(|(k, d)| p.add_asset(k, d))
            .to_vec();
            let mut applied = 0;
            for _ in 0..1000 {
                let clips: Vec<u32> = p.tracks.iter().flat_map(|t| t.clips.iter().map(|c| c.id)).collect();
                let tracks: Vec<u32> = p.tracks.iter().map(|t| t.id).collect();
                let clip = *clips.get(roll(clips.len().max(1) as i64) as usize).unwrap_or(&0);
                let track = *tracks.get(roll(tracks.len().max(1) as i64) as usize).unwrap_or(&0);
                let at = roll(500_000) - 20_000;
                let asset = media[roll(media.len() as i64) as usize];
                let transition = Transition { kind: TransitionKind::ALL[roll(32) as usize], len: roll(100) };
                let transition = (roll(4) > 0).then_some(transition);
                let command = match roll(36) {
                    0 | 1 => InsertMedia { asset, track: None, at, over: roll(2) == 0 },
                    2 => InsertMedia { asset, track: Some(track), at, over: false },
                    3 => InsertText { style: style("t"), track: None, at },
                    4..=6 => MoveClip { clip, track, at },
                    7 | 8 => TrimStart { clip, at },
                    9 | 10 => TrimEnd { clip, at },
                    11 => Split { clip, at },
                    12 => Nudge { clip, by: roll(9) - 4 },
                    13 => DeleteClip { clip },
                    14 => SetQuantize { on: roll(2) == 0 },
                    16 | 17 => SetTransition { clip, transition },
                    18 => SetTransitions { track, transition },
                    19 | 20 => SetSpeed { clip, speed: [100, 333, 1000, 1700, 10_000][roll(5) as usize] },
                    21 => Freeze { clip, at },
                    22 => Duplicate { clip },
                    23 => SetMagnet { on: roll(3) > 0 },
                    24 => SetTrack { track, flag: TrackFlag::Locked, on: roll(4) == 0 },
                    26 | 27 => SetKey { clip, at, on: roll(4) > 0 },
                    28 => SetPlacement {
                        clip,
                        placement: Placement { x: roll(999) as i32, ..Placement::default() },
                        at,
                    },
                    29 => SetMotion { clip, motion: some_motion(roll(100), roll(200)) },
                    30 | 31 => {
                        let sound = Sound { volume: roll(2500) as u16, fade_in: roll(90_000), fade_out: at };
                        SetSound { clip, sound }
                    }
                    32 => DetachSound { clip },
                    33 | 34 => LiftClip { clip, to: roll(5) as usize, at },
                    35 => RenameTrack { track, name: ["", "Logo"][roll(2) as usize].into() },
                    25 if roll(9) == 0 => RemoveTrack { track },
                    _ => MoveTrack { track, to: roll(5) as usize },
                };
                let before = p.clone();
                let shown = match command {
                    MoveClip { clip, track, at } => Some(resolve_move(&p, clip, track, at)),
                    LiftClip { clip, to, at } => Some(resolve_lift(&p, clip, to, at)),
                    _ => None,
                };
                match p.run(command.clone()) {
                    Ok(_) => applied += 1,
                    Err(_) => assert_eq!(p, before, "failed command changed the project"),
                }
                assert_eq!(p.validate(), Ok(()), "after {command:?}");
                for track in before.tracks.iter().filter(|t| t.locked) {
                    let now = p.track(track.id).expect("a locked track stays");
                    assert_eq!(now.clips, track.clips, "{command:?} moved something on a locked track");
                }
                let lost = |c: &&Clip| p.find_clip(c.id).is_none();
                let lost = before.tracks.iter().flat_map(|t| &t.clips).filter(lost).count();
                match command {
                    DeleteClip { .. } => assert!(lost < 2),
                    RemoveTrack { .. } => {}
                    _ => assert_eq!(lost, 0, "{command:?} lost a clip"),
                }
                if let (Some(Ok(shown)), true) = (shown, p != before) {
                    let (t, c) = p.find_clip(clip).unwrap();
                    assert_eq!(shown, p.to_sample(&p.tracks[t], p.tracks[t].clips[c].start));
                }
                if let (MoveClip { clip, .. }, true) = (&command, p != before) {
                    let (t, c) = p.find_clip(*clip).unwrap();
                    let start = p.tracks[t].clips[c].start;
                    if p.tracks[t].kind == Kind::Audio && p.quantize {
                        let rate = p.rate();
                        assert_eq!(rate.frame_to_sample(rate.sample_to_frame_floor(start)), start);
                    }
                }
            }
            assert!(applied > 300, "only {applied} commands applied");
        }
    }
}
