//! Where playing has got to, by what the speaker reports.

use std::time::Duration;

/// Wireless speakers may take a second or two to wake up.
const PATIENCE: Duration = Duration::from_secs(3);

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
    /// that is known, and how many of them were `gaps`. Never goes back.
    pub fn advance(&mut self, played: Option<i64>, gaps: i64) -> i64 {
        if let Some(played) = played.filter(|n| *n > 0) {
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

    #[test]
    fn follows_the_speaker_and_never_goes_back() {
        let mut clock = Clock::new(1000);
        assert_eq!(clock.advance(None, 0), 1000);
        assert_eq!(clock.advance(Some(480), 0), 1480);
        assert_eq!(clock.advance(Some(470), 0), 1480);
        // Silence that filled in for late sound does not count.
        assert_eq!(clock.advance(Some(960), 100), 1860);
    }

    #[test]
    fn late_sound_is_not_a_dead_speaker() {
        let mut clock = Clock::new(0);
        assert_eq!(clock.advance(Some(480_000), 480_000), 0);
        assert!(!clock.never_ran(Duration::from_secs(10)));
    }

    #[test]
    fn a_speaker_that_never_answers_is_given_up() {
        let mut clock = Clock::new(0);
        clock.advance(None, 0);
        assert!(!clock.never_ran(Duration::from_secs(2)));
        assert!(clock.never_ran(Duration::from_secs(4)));
        clock.advance(Some(0), 0);
        assert!(clock.never_ran(Duration::from_secs(4)));
    }
}
