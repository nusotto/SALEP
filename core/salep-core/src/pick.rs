//! Choosing source frames for project frames, whatever the two frame rates are.

use crate::time::PTS_SLACK_US;

/// Beyond this it is quicker to seek than to decode every frame in between.
const MAX_CATCH_UP_US: i64 = 1_500_000;

/// Walks through decoded frames `(pts, T)` and hands out the newest one that is due.
pub struct FramePicker<T> {
    ahead: Option<(i64, T)>,
    /// The span of targets the frame on screen is right for starts here.
    shown_from: Option<i64>,
    ended: bool,
}

impl<T> Default for FramePicker<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> FramePicker<T> {
    pub fn new() -> Self {
        Self { ahead: None, shown_from: None, ended: false }
    }

    /// Forgets everything, as after a seek. Returns the frame that was read ahead, if any.
    pub fn reset(&mut self) -> Option<T> {
        let ahead = self.ahead.take();
        *self = Self::new();
        ahead.map(|(_, frame)| frame)
    }

    /// Whether `target_us` cannot be reached well by reading on.
    pub fn needs_seek(&self, target_us: i64) -> bool {
        let Some(from) = self.shown_from else { return false };
        let reached = self.ahead.as_ref().map_or(from, |(pts, _)| *pts);
        target_us < from || (!self.ended && target_us > reached + MAX_CATCH_UP_US)
    }

    /// The frame to put on screen for `target_us`, or `None` to keep the current one.
    ///
    /// `pull` yields decoded frames in order and `None` at the end; frames that are overtaken
    /// before they were ever shown go to `skip`.
    pub fn pick<E>(
        &mut self,
        target_us: i64,
        mut pull: impl FnMut() -> Result<Option<(i64, T)>, E>,
        mut skip: impl FnMut(T),
    ) -> Result<Option<T>, E> {
        let mut due: Option<(i64, T)> = None;
        loop {
            if self.ahead.is_none() && !self.ended {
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
        Ok(due.map(|(pts, frame)| {
            self.shown_from = Some((pts - PTS_SLACK_US).min(target_us));
            frame
        }))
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
            if let Some(i) = picker.pick(rate.frame_to_us(f), pull, |i| skipped.push(i)).unwrap() {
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
        picker.pick(1_000_000, || Ok::<_, ()>(frames.next()), |_| ()).unwrap();
        assert!(!picker.needs_seek(1_000_000));
        assert!(!picker.needs_seek(2_000_000));
        assert!(picker.needs_seek(900_000));
        assert!(picker.needs_seek(4_000_000));
        assert_eq!(picker.reset(), Some(31), "the frame read ahead must be given back");
        assert!(!picker.needs_seek(0));
    }

    #[test]
    fn errors_pass_through() {
        let mut picker = FramePicker::<u8>::new();
        assert_eq!(picker.pick(0, || Err("broken"), |_| ()), Err("broken"));
    }
}
