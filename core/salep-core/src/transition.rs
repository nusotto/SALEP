//! Ways to pass over from one clip to the next.

use serde::{Deserialize, Serialize};

use crate::model::Track;
use crate::time::{FrameRate, SAMPLE_RATE};

/// The longest anyone can ask for.
const MAX_SAMPLES: i64 = 3 * SAMPLE_RATE;

/// Directions say where the picture or the edge moves.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum TransitionKind {
    Crossfade,
    FadeBlack,
    FadeWhite,
    Blur,
    PushLeft,
    PushRight,
    PushUp,
    PushDown,
    WipeLeft,
    WipeRight,
    WipeUp,
    WipeDown,
    Circle,
    Clock,
    Door,
    Blinds,
    Zoom,
    Spin,
    Pixelate,
    Dissolve,
    Bounce,
    Jelly,
    Melt,
    Blink,
    Tumble,
    Fling,
    Leaf,
    Twirl,
    Nail,
    Page,
    Fold,
    Shatter,
}

impl TransitionKind {
    pub const ALL: [Self; 32] = {
        use TransitionKind::*;
        [
            Crossfade, FadeBlack, FadeWhite, Blur, PushLeft, PushRight, PushUp, PushDown, WipeLeft,
            WipeRight, WipeUp, WipeDown, Circle, Clock, Door, Blinds, Zoom, Spin, Pixelate, Dissolve, Bounce,
            Jelly, Melt, Blink, Tumble, Fling, Leaf, Twirl, Nail, Page, Fold, Shatter,
        ]
    };
}

/// Kept with the clip that comes in. The cut stays where it is, and the transition plays around it.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Transition {
    pub kind: TransitionKind,
    /// How many frames it was asked to last. Between shorter clips it lasts less.
    pub len: i64,
}

impl Transition {
    /// The nearest length that may be asked for.
    pub fn held(self, rate: FrameRate) -> Self {
        Self { len: self.len.clamp(1, max_len(rate)), ..self }
    }
}

/// The longest transition in frames.
pub fn max_len(rate: FrameRate) -> i64 {
    rate.sample_to_frame_round(MAX_SAMPLES)
}

/// A transition as it plays: both clips are in the picture from frame `start` until before `end`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Passage {
    pub kind: TransitionKind,
    pub start: i64,
    pub end: i64,
}

impl Passage {
    /// How far it has got at `frame`, between 0 for the clip before and 1 for the clip after. It
    /// is never quite at either, as the frames around it are already that.
    pub fn at(&self, frame: i64) -> Option<f32> {
        let inside = self.start <= frame && frame < self.end;
        inside.then(|| (frame - self.start + 1) as f32 / (self.end - self.start + 1) as f32)
    }
}

impl Track {
    /// Whether clip `i` follows the one before it without a gap.
    pub fn touches(&self, i: usize) -> bool {
        i > 0 && self.clips.get(i).is_some_and(|c| self.clips[i - 1].end() == c.start)
    }

    /// The longest a transition into clip `i` can last. Half of it falls on either side of the
    /// cut, so no two transitions ever meet inside a clip.
    pub fn room(&self, i: usize) -> i64 {
        if self.touches(i) {
            self.clips[i - 1].len.min(self.clips[i].len)
        } else {
            0
        }
    }

    /// How the picture passes over to clip `i`, unless that is a plain cut.
    pub fn passage(&self, i: usize) -> Option<Passage> {
        let clip = self.clips.get(i)?;
        let Transition { kind, len } = clip.transition?;
        let len = len.min(self.room(i));
        let start = clip.start - len / 2;
        (len > 0).then_some(Passage { kind, start, end: start + len })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::edit::Command::*;
    use crate::model::{Kind, Project};
    use crate::testkit::*;

    /// Clips of these lengths, one after another from frame 0.
    fn row(lens: &[i64]) -> (Project, Vec<u32>) {
        let mut p = project(fps(30));
        let t = p.add_track(Kind::Image);
        let still = p.add_asset(Kind::Image, 0);
        let mut at = 0;
        let clips = lens
            .iter()
            .map(|len| {
                let clip = p.put(still, t, p.at(at));
                at += len;
                p.run(TrimEnd { clip, at: p.at(at) }).unwrap();
                clip
            })
            .collect();
        (p, clips)
    }

    fn set(p: &mut Project, clip: u32, len: i64) {
        let transition = Some(Transition { kind: TransitionKind::Circle, len });
        p.run(SetTransition { clip, transition }).unwrap();
    }

    fn span(p: &Project, i: usize) -> Option<(i64, i64)> {
        p.tracks[0].passage(i).map(|w| (w.start, w.end))
    }

    #[test]
    fn it_plays_around_the_cut() {
        let (mut p, clips) = row(&[60, 60]);
        assert_eq!(span(&p, 1), None);
        set(&mut p, clips[1], 10);
        assert_eq!(span(&p, 1), Some((55, 65)));
        set(&mut p, clips[1], 11);
        assert_eq!(span(&p, 1), Some((55, 66)));
        set(&mut p, clips[1], 1);
        assert_eq!(span(&p, 1), Some((60, 61)));
        assert_eq!((span(&p, 0), span(&p, 2)), (None, None));
    }

    #[test]
    fn short_clips_shorten_it_only_while_they_are_short() {
        let (mut p, clips) = row(&[60, 7]);
        set(&mut p, clips[1], 30);
        assert_eq!(span(&p, 1), Some((57, 64)));
        p.run(TrimEnd { clip: clips[1], at: p.at(160) }).unwrap();
        assert_eq!(span(&p, 1), Some((45, 75)));
    }

    #[test]
    fn neighbours_never_run_into_each_other() {
        for lens in [[1, 1, 1], [5, 1, 9], [9, 4, 9], [9, 5, 9], [3, 40, 2], [40, 40, 40]] {
            for (first, second) in [(1, 1), (5, 5), (4, 90), (90, 4), (90, 90)] {
                let (mut p, clips) = row(&lens);
                set(&mut p, clips[1], first);
                set(&mut p, clips[2], second);
                let (a, b) = (span(&p, 1).unwrap(), span(&p, 2).unwrap());
                assert!(0 <= a.0 && a.0 < a.1 && a.1 <= b.0 && b.0 < b.1, "{lens:?}: {a:?} {b:?}");
                assert!(b.1 <= p.duration_frames());
            }
        }
    }

    #[test]
    fn it_moves_on_evenly_and_is_never_quite_at_either_end() {
        let (mut p, clips) = row(&[60, 60]);
        set(&mut p, clips[1], 4);
        let passage = p.tracks[0].passage(1).unwrap();
        let at: Vec<_> = (57..63).map(|f| passage.at(f)).collect();
        assert_eq!(at, [None, Some(0.2), Some(0.4), Some(0.6), Some(0.8), None]);
    }

    #[test]
    fn every_kind_is_there_once() {
        let mut names: Vec<_> =
            TransitionKind::ALL.iter().map(|k| serde_json::to_string(k).unwrap()).collect();
        names.sort();
        names.dedup();
        assert_eq!(names.len(), 32);
    }
}
