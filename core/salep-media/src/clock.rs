//! Where playing has got to, by what the speaker reports.

use std::time::Duration;

use salep_core::time::SAMPLE_RATE;

/// Wireless speakers may take a second or two to wake up.
const PATIENCE: Duration = Duration::from_secs(3);
/// How far a speaker's report may be off.
const SLACK: i64 = SAMPLE_RATE / 50;

/// How many samples are heard in this time.
pub fn samples(time: Duration) -> i64 {
    (time.as_nanos() * SAMPLE_RATE as u128 / 1_000_000_000) as i64
}

/// Whether a speaker can have played this many samples `since` it was asked to start. Some report
/// nonsense at first when they were asleep. Their clock may also run a little faster than ours.
pub fn possible(played: i64, since: Duration) -> bool {
    let most = samples(since);
    played <= most + most / 100 + SLACK
}

pub struct Clock {
    from: i64,
    furthest: i64,
    /// The speaker has played something, be it silence.
    ran: bool,
}

impl Clock {
    /// Starts at timeline sample `from`.
    pub fn new(from: i64) -> Self {
        Self { from, furthest: from, ran: false }
    }

    /// The timeline sample that is being heard, given how many samples have left the speaker, if
    /// that is known, and how many of them were `gaps`. Never goes back, which is why nothing is
    /// believed that is not [`possible`] `since` it was asked to start.
    pub fn advance(&mut self, played: Option<i64>, gaps: i64, since: Duration) -> i64 {
        if let Some(played) = played.filter(|n| *n > 0 && possible(*n, since)) {
            self.ran = true;
            self.furthest = self.furthest.max(self.from + played - gaps);
        }
        self.furthest
    }

    /// Whether to stop waiting for the speaker, `since` it was asked to start.
    pub fn never_ran(&self, since: Duration) -> bool {
        !self.ran && since > PATIENCE
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const SECOND: Duration = Duration::from_secs(1);

    #[test]
    fn follows_the_speaker_and_never_goes_back() {
        let mut clock = Clock::new(1000);
        assert_eq!(clock.advance(None, 0, SECOND), 1000);
        assert_eq!(clock.advance(Some(480), 0, SECOND), 1480);
        assert_eq!(clock.advance(Some(470), 0, SECOND), 1480);
        // Silence that filled in for late sound does not count.
        assert_eq!(clock.advance(Some(960), 100, SECOND), 1860);
    }

    #[test]
    fn a_speaker_that_just_woke_up_is_not_believed_everything() {
        let mut clock = Clock::new(1000);
        let since = Duration::from_millis(250);
        // It counts from when the phone was switched on, or goes on from the last sound it made.
        for nonsense in [3_600 * 48_000, 144_000, 24_000] {
            assert_eq!(clock.advance(Some(nonsense), 0, since), 1000);
        }
        // Nor has it played anything yet.
        assert!(clock.never_ran(Duration::from_secs(4)));
        assert_eq!(clock.advance(Some(2_400), 0, Duration::from_millis(300)), 3400);
        assert!(!clock.never_ran(Duration::from_secs(4)));
    }

    #[test]
    fn a_speaker_that_runs_a_little_fast_is_followed_for_hours() {
        let mut clock = Clock::new(0);
        let hours = Duration::from_secs(3 * 3600);
        let fast = 3 * 3600 * 48_010;
        assert_eq!(clock.advance(Some(fast), 0, hours), fast);
    }

    #[test]
    fn late_sound_is_not_a_dead_speaker() {
        let mut clock = Clock::new(0);
        assert_eq!(clock.advance(Some(480_000), 480_000, 10 * SECOND), 0);
        assert!(!clock.never_ran(10 * SECOND));
    }

    #[test]
    fn a_speaker_that_never_answers_is_given_up() {
        let mut clock = Clock::new(0);
        clock.advance(None, 0, SECOND);
        assert!(!clock.never_ran(2 * SECOND));
        assert!(clock.never_ran(4 * SECOND));
        clock.advance(Some(0), 0, 4 * SECOND);
        assert!(clock.never_ran(4 * SECOND));
    }
}
