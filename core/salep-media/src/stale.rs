//! What to give up when a cache is full.

/// Of things that are kept, given as (which, when it was used last, whether it is busy), the one
/// that has been idle for longest, once there are `enough` of them. Everything in one frame is used
/// at the same time, so more than one can be the oldest; only the first of them goes.
pub fn spare(kept: impl IntoIterator<Item = (usize, u64, bool)>, enough: usize) -> Option<usize> {
    let kept: Vec<_> = kept.into_iter().collect();
    let idle = kept.iter().filter(|(_, _, busy)| !busy);
    let (oldest, ..) = idle.min_by_key(|(_, used, _)| *used)?;
    (kept.len() >= enough).then_some(*oldest)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn kept(used: &[u64], now: u64) -> Vec<(usize, u64, bool)> {
        used.iter().enumerate().map(|(i, &used)| (i, used, used == now)).collect()
    }

    #[test]
    fn one_goes_and_only_if_it_can_be_spared() {
        assert_eq!(spare(kept(&[5, 3, 4], 6), 3), Some(1));
        assert_eq!(spare(kept(&[5, 3, 4], 6), 4), None, "there is room");
        assert_eq!(spare(kept(&[], 6), 0), None);
        // All were in the last picture. The others will be in the next one too.
        assert_eq!(spare(kept(&[5; 8], 6), 8), Some(0));
        assert_eq!(spare(kept(&[6, 6, 5], 6), 3), Some(2));
        assert_eq!(spare(kept(&[6; 8], 6), 8), None);
    }

    #[test]
    fn what_is_busy_stays_however_old_it_is() {
        assert_eq!(spare([(4, 1, true), (7, 5, false), (9, 3, false)], 3), Some(9));
        assert_eq!(spare([(4, 1, true)], 1), None);
    }
}
