//! What to give up when a cache is full.

/// The one that has not been used for longest, unless it is needed `now`. Everything in one frame
/// is used at the same time, so more than one can be the oldest; only the first of them goes.
pub fn stalest(used: impl IntoIterator<Item = u64>, now: u64) -> Option<usize> {
    let oldest = used.into_iter().enumerate().min_by_key(|&(_, used)| used);
    oldest.filter(|&(_, used)| used < now).map(|(i, _)| i)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn one_goes_and_only_if_it_can_be_spared() {
        assert_eq!(stalest([5, 3, 4], 6), Some(1));
        assert_eq!(stalest([], 6), None);
        // All were in the last picture. The others will be in the next one too.
        assert_eq!(stalest([5; 8], 6), Some(0));
        assert_eq!(stalest([6, 6, 5], 6), Some(2));
        assert_eq!(stalest([6; 8], 6), None);
    }
}
