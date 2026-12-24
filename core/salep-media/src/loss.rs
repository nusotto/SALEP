//! Which speakers have lost their device, such as a headset that was unplugged.
//!
//! The system reports a loss from a thread of its own, and may still do so when the speaker is long
//! closed. That is why it is handed a number and not an address: a late report finds nothing to
//! break.

use std::sync::atomic::{AtomicUsize, Ordering};

pub struct Losses {
    last: AtomicUsize,
    /// The newest speaker that was reported.
    lost: AtomicUsize,
}

impl Losses {
    pub const fn new() -> Self {
        Self { last: AtomicUsize::new(0), lost: AtomicUsize::new(0) }
    }

    /// The number of a new speaker, higher than any before it.
    pub fn join(&self) -> usize {
        self.last.fetch_add(1, Ordering::Relaxed) + 1
    }

    pub fn report(&self, speaker: usize) {
        self.lost.fetch_max(speaker, Ordering::Relaxed);
    }

    /// Also true for speakers older than one that was lost. Those are on their way out anyway.
    pub fn lost(&self, speaker: usize) -> bool {
        self.lost.load(Ordering::Relaxed) >= speaker
    }
}

impl Default for Losses {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_loss_is_noticed() {
        let losses = Losses::new();
        let speaker = losses.join();
        assert!(!losses.lost(speaker));
        losses.report(speaker);
        assert!(losses.lost(speaker));
    }

    #[test]
    fn a_late_report_leaves_the_next_speaker_alone() {
        let losses = Losses::new();
        let (old, new) = (losses.join(), losses.join());
        losses.report(old);
        assert!(!losses.lost(new));
    }

    #[test]
    fn a_late_report_does_not_cover_up_a_newer_one() {
        let losses = Losses::new();
        let (old, new) = (losses.join(), losses.join());
        losses.report(new);
        losses.report(old);
        assert!(losses.lost(new));
    }
}
