//! Finding room on a track.

/// Start of the free stretch of `len` units nearest to `want`; a tie goes to the earlier one.
///
/// `busy` holds `(start, end)` pairs sorted by start. `None` if there is no such stretch that ends
/// by `max_end`.
pub fn nearest_gap(busy: impl Iterator<Item = (i64, i64)>, want: i64, len: i64, max_end: i64) -> Option<i64> {
    let mut best: Option<i64> = None;
    let mut consider = |from: i64, to: i64| {
        let to = to.min(max_end);
        if to - from >= len {
            let start = want.clamp(from, to - len);
            if best.is_none_or(|b| (start - want).abs() < (b - want).abs()) {
                best = Some(start);
            }
        }
    };
    let mut cursor = 0;
    for (start, end) in busy {
        consider(cursor, start);
        cursor = cursor.max(end);
    }
    consider(cursor, max_end);
    best
}

#[cfg(test)]
mod tests {
    use super::nearest_gap;

    fn gap(busy: &[(i64, i64)], want: i64, len: i64) -> Option<i64> {
        nearest_gap(busy.iter().copied(), want, len, 1000)
    }

    #[test]
    fn picks_the_nearest_stretch_that_fits() {
        assert_eq!(gap(&[], 7, 5), Some(7));
        assert_eq!(gap(&[], -3, 5), Some(0));
        assert_eq!(gap(&[(10, 20)], 4, 5), Some(4));
        assert_eq!(gap(&[(10, 20)], 8, 5), Some(5));
        assert_eq!(gap(&[(10, 20)], 16, 5), Some(20));
        assert_eq!(gap(&[(10, 20), (22, 30)], 21, 5), Some(30));
        assert_eq!(gap(&[(10, 20), (30, 40)], 23, 10), Some(20));
    }

    #[test]
    fn stays_inside_the_timeline() {
        assert_eq!(gap(&[], 5000, 5), Some(995));
        assert_eq!(gap(&[(0, 995)], 5000, 5), Some(995));
        assert_eq!(gap(&[(0, 996)], 5000, 5), None);
        assert_eq!(gap(&[(0, 990), (1500, 1600)], 1300, 5), Some(995));
    }
}
