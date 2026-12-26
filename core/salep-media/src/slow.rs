//! What took so long that somebody saw the picture stand still, for the log.

use std::time::{Duration, Instant};

const SLOW: Duration = Duration::from_millis(100);
/// Enough to see that something is wrong without filling the log.
const PAUSE: Duration = Duration::from_secs(1);

#[derive(Default)]
pub struct Slow {
    told: Option<Instant>,
}

impl Slow {
    /// Whether to tell of something that was done at `now` and took this long.
    pub fn worth_telling(&mut self, took: Duration, now: Instant) -> bool {
        let worth = took > SLOW && self.told.is_none_or(|told| now - told >= PAUSE);
        if worth {
            self.told = Some(now);
        }
        worth
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_is_slow_is_told_once_a_second() {
        let ms = Duration::from_millis;
        let start = Instant::now();
        let mut slow = Slow::default();
        assert!(!slow.worth_telling(ms(100), start));
        assert!(slow.worth_telling(ms(101), start));
        assert!(!slow.worth_telling(ms(5_000), start + ms(999)));
        assert!(slow.worth_telling(ms(101), start + ms(1_000)));
    }
}
