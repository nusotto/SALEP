//! Choosing source frames for project frames, whatever the two frame rates are.

use crate::time::PTS_SLACK_US;

/// Beyond this it is quicker to seek than to decode every frame in between.
const MAX_CATCH_UP_US: i64 = 1_500_000;
/// Nobody sees that so much is left out while it is decoded.
pub const HARDLY_ANYTHING_US: i64 = 150_000;

/// Walks through decoded frames `(pts, T)` and hands out the newest one that is due.
pub struct FramePicker<T> {
    ahead: Option<(i64, T)>,
    /// The span of targets the frame on screen is right for starts here. Without that frame it is
    /// where reading on starts.
    shown_from: Option<i64>,
    /// The time of the frame on screen, which a seek does not take away.
    on_screen: Option<i64>,
    /// What the last seek was for. There was no better place to begin for anything up to here.
    sought: i64,
    ended: bool,
}

impl<T> Default for FramePicker<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> FramePicker<T> {
    pub fn new() -> Self {
        Self { ahead: None, shown_from: None, on_screen: None, sought: i64::MIN, ended: false }
    }

    /// Starts over, as after a seek for `target_us`. Returns the frame that was read ahead, if any.
    pub fn reset(&mut self, target_us: i64) -> Option<T> {
        let ahead = self.ahead.take();
        *self = Self { on_screen: self.on_screen, sought: target_us, ..Self::new() };
        ahead.map(|(_, frame)| frame)
    }

    /// Whether `target_us` cannot be reached well by reading on.
    pub fn needs_seek(&self, target_us: i64) -> bool {
        let (Some(from), Some(reached)) = (self.shown_from, self.reached()) else { return false };
        target_us < from || (!self.ended && target_us > reached.max(self.sought) + MAX_CATCH_UP_US)
    }

    /// Up to where everything has been decoded.
    fn reached(&self) -> Option<i64> {
        self.ahead.as_ref().map(|(pts, _)| *pts).or(self.shown_from)
    }

    /// How much has to be decoded before `target_us` is there, not counting what goes unnoticed.
    /// `None` if that takes a seek.
    pub fn way_to(&self, target_us: i64) -> Option<i64> {
        let left_out = if self.ended { 0 } else { target_us - self.reached()? };
        (!self.needs_seek(target_us)).then(|| (left_out - HARDLY_ANYTHING_US).max(0))
    }

    /// The frame to put on screen for `target_us`, or `None` to keep the current one.
    ///
    /// `pull` yields decoded frames in order and `None` at the end; frames that are overtaken
    /// before they were ever shown go to `skip`. As soon as `go_on` says no, what has been found so
    /// far has to do: it is handed out if it is nearer than the frame on screen, and picking goes on
    /// from there the next time.
    pub fn pick<E>(
        &mut self,
        target_us: i64,
        mut pull: impl FnMut() -> Result<Option<(i64, T)>, E>,
        mut skip: impl FnMut(T),
        mut go_on: impl FnMut() -> bool,
    ) -> Result<Option<T>, E> {
        let mut due: Option<(i64, T)> = None;
        let mut on_the_way = false;
        loop {
            if self.ahead.is_none() && !self.ended {
                if due.is_some() && !go_on() {
                    on_the_way = true;
                    break;
                }
                match pull() {
                    Ok(Some(next)) => self.ahead = Some(next),
                    Ok(None) => self.ended = true,
                    Err(e) => {
                        if let Some((_, frame)) = due {
                            skip(frame);
                        }
                        return Err(e);
                    }
                }
            }
            match self.ahead.take() {
                Some(next) if next.0 <= target_us + PTS_SLACK_US => {
                    if let Some((_, overtaken)) = due.replace(next) {
                        skip(overtaken);
                    }
                }
                // Nothing is on screen yet and the source starts late: better early than empty.
                Some(next) if due.is_none() && self.shown_from.is_none() => {
                    due = Some(next);
                    break;
                }
                later => {
                    self.ahead = later;
                    break;
                }
            }
        }
        let Some((pts, frame)) = due else { return Ok(None) };
        self.shown_from = Some((pts - PTS_SLACK_US).min(target_us));
        let distance = |pts: i64| (pts - target_us).abs();
        if on_the_way && self.on_screen.is_some_and(|shown| distance(shown) <= distance(pts)) {
            self.ahead = Some((pts, frame));
            return Ok(None);
        }
        self.on_screen = Some(pts);
        Ok(Some(frame))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::time::FrameRate;

    /// Runs project frames `0..n` against a source and returns the source frame shown at each.
    fn play(pts: &[i64], rate: FrameRate, n: i64) -> Vec<usize> {
        let mut picker = FramePicker::new();
        let mut source = pts.iter().copied().enumerate();
        let mut skipped = Vec::new();
        let mut now = usize::MAX;
        let mut shown = Vec::new();
        for f in 0..n {
            let pull = || Ok::<_, ()>(source.next().map(|(i, pts)| (pts, i)));
            assert!(!picker.needs_seek(rate.frame_to_us(f)));
            if let Some(i) = picker.pick(rate.frame_to_us(f), pull, |i| skipped.push(i), || true).unwrap() {
                now = i;
            }
            shown.push(now);
        }
        assert!(shown.iter().all(|i| !skipped.contains(i)));
        shown
    }

    fn rounded(rate: FrameRate, n: i64) -> Vec<i64> {
        (0..n).map(|f| (rate.frame_to_ns(f) + 500) / 1000).collect()
    }

    #[test]
    fn same_rate_shows_every_frame_once() {
        for r in FrameRate::PRESETS {
            assert_eq!(play(&rounded(r, 5000), r, 5000), (0..5000).collect::<Vec<_>>(), "{r:?}");
            // Matroska keeps whole milliseconds only.
            let ms: Vec<i64> = rounded(r, 5000).iter().map(|us| (us + 500) / 1000 * 1000).collect();
            assert_eq!(play(&ms, r, 5000), (0..5000).collect::<Vec<_>>(), "{r:?} in ms");
        }
    }

    #[test]
    fn sixty_to_thirty_takes_every_other_frame() {
        let [r60, r30] = [FrameRate::PRESETS[7], FrameRate::PRESETS[4]];
        assert_eq!(play(&rounded(r60, 2000), r30, 1000), (0..1000).map(|f| f * 2).collect::<Vec<_>>());
        assert_eq!(play(&rounded(r30, 500), r60, 1000), (0..1000).map(|f| f / 2).collect::<Vec<_>>());
    }

    #[test]
    fn film_in_thirty_repeats_evenly() {
        let shown = play(&rounded(FrameRate::PRESETS[1], 100), FrameRate::PRESETS[4], 10);
        assert_eq!(shown, [0, 0, 1, 2, 3, 4, 4, 5, 6, 7]);
    }

    #[test]
    fn variable_rate_shows_the_newest_due_frame() {
        let pts = [0, 10_000, 90_000, 95_000, 300_000];
        let shown = play(&pts, FrameRate::PRESETS[4], 12);
        // Project frames start every 33.3 ms.
        assert_eq!(shown, [0, 1, 1, 3, 3, 3, 3, 3, 3, 4, 4, 4]);
    }

    #[test]
    fn late_first_frame_is_shown_at_once() {
        assert_eq!(play(&[80_000, 120_000], FrameRate::PRESETS[4], 5), [0, 0, 0, 0, 1]);
    }

    #[test]
    fn seeks_back_and_far_ahead_only() {
        let mut picker = FramePicker::new();
        let mut frames = (0..).map(|i| (i * 33_333, i));
        picker.pick(1_000_000, || Ok::<_, ()>(frames.next()), |_| (), || true).unwrap();
        assert!(!picker.needs_seek(1_000_000));
        assert!(!picker.needs_seek(2_000_000));
        assert!(picker.needs_seek(900_000));
        assert!(picker.needs_seek(4_000_000));
        assert_eq!(picker.reset(0), Some(31), "the frame read ahead must be given back");
        assert!(!picker.needs_seek(0));
    }

    #[test]
    fn the_way_is_as_long_as_what_is_left_out() {
        let mut search = Search { picker: FramePicker::new(), next: 50, skipped: Vec::new() };
        assert_eq!(search.picker.way_to(at(50)), None, "nothing has been decoded yet");
        assert_eq!(search.go(50, i64::MAX), (Some(50), true));
        // Frame 51 has been decoded as well.
        for (n, way) in [
            (49, None),
            (50, Some(0)),
            (51, Some(0)),
            (54, Some(0)),
            (55, Some(10_000)),
            (71, Some(650_000)),
            (89, None),
        ] {
            assert_eq!(search.picker.way_to(at(n)), way, "to {n}");
        }
        // After the last frame there is nothing left to decode.
        assert_eq!(search.picker.pick(at(60), || Ok::<_, ()>(None), |_| (), || true), Ok(Some(51)));
        assert_eq!(search.picker.way_to(at(1000)), Some(0));
    }

    #[test]
    fn errors_pass_through() {
        let mut picker = FramePicker::<u8>::new();
        assert_eq!(picker.pick(0, || Err("broken"), |_| (), || true), Err("broken"));
    }

    /// Frame `n` of a film with 25 of them in a second.
    const fn at(n: i64) -> i64 {
        n * 40_000
    }

    /// A film to look for frames in, like a decoder: after a seek it begins at a certain frame.
    struct Search {
        picker: FramePicker<i64>,
        next: i64,
        skipped: Vec<i64>,
    }

    impl Search {
        /// Has `n` on the screen.
        fn showing(n: i64) -> Self {
            let mut search = Self { picker: FramePicker::new(), next: n, skipped: Vec::new() };
            assert_eq!(search.go(n, i64::MAX), (Some(n), true));
            search
        }

        fn seek(&mut self, from: i64, target: i64) {
            assert!(self.picker.needs_seek(at(target)));
            self.picker.reset(at(target));
            self.next = from;
        }

        /// Goes for `target` and lets go after so many frames. Returns what to show and whether that is it.
        fn go(&mut self, target: i64, patience: i64) -> (Option<i64>, bool) {
            let Self { picker, next, skipped } = self;
            let (first, arrived) = (*next, std::cell::Cell::new(true));
            let next = std::cell::Cell::from_mut(next);
            let pull = || Ok::<_, ()>(Some((at(next.get()), next.replace(next.get() + 1))));
            let go_on = || {
                arrived.set(next.get() - first < patience);
                arrived.get()
            };
            let shown = picker.pick(at(target), pull, |n| skipped.push(n), go_on).unwrap();
            assert!(shown.is_none_or(|n| !skipped.contains(&n)));
            (shown, arrived.get())
        }
    }

    #[test]
    fn letting_go_on_the_way_changes_nothing_in_the_end() {
        for patience in 1..=60 {
            let mut search = Search::showing(200);
            search.seek(0, 60);
            let (mut shown, mut rounds) = (200, 0);
            loop {
                let (picture, arrived) = search.go(60, patience);
                if let Some(n) = picture {
                    assert!((n - 60).abs() < (shown - 60_i64).abs(), "{n} is no nearer than {shown}");
                    shown = n;
                }
                rounds += 1;
                if arrived {
                    break;
                }
                assert!(!search.picker.needs_seek(at(60)), "it would begin again and again");
            }
            assert_eq!(shown, 60, "letting go after {patience}");
            assert!(rounds >= 60 / patience, "{rounds} rounds of {patience}");
        }
    }

    #[test]
    fn what_is_nearer_shows_on_the_way() {
        let mut search = Search::showing(10);
        search.seek(60, 90);
        assert_eq!(search.go(90, 5), (Some(64), false));
        assert_eq!(search.go(90, 5), (Some(69), false));
        // The finger turns back, but not as far as the search has got.
        assert_eq!(search.go(72, 50), (Some(72), true));
    }

    #[test]
    fn going_back_does_not_show_what_is_further_away() {
        let mut search = Search::showing(95);
        search.seek(60, 90);
        assert_eq!(search.go(90, 5), (None, false));
        assert!(search.picker.needs_seek(at(63)));
        assert!(!search.picker.needs_seek(at(64)));
        assert!(!search.picker.needs_seek(at(70)));
        assert_eq!(search.go(64, 5), (Some(64), true), "it was kept");
        assert_eq!(search.go(65, 5), (Some(65), true));
    }

    #[test]
    fn a_long_search_does_not_begin_again() {
        let mut search = Search::showing(1000);
        search.seek(0, 300);
        assert_eq!(search.go(300, 5), (Some(4), false));
        // The seek for 300 has got to 0, so there is no better place in between.
        assert!(!search.picker.needs_seek(at(300)));
        assert!(!search.picker.needs_seek(at(200)));
        assert!(!search.picker.needs_seek(at(330)));
        // Further on there may be one.
        assert!(search.picker.needs_seek(at(400)));
    }
}
