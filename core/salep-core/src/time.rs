//! Frame-accurate time. Positions are whole frames or whole 48 kHz samples, never seconds.
//!
//! Every conversion goes through `i128` and rounds in one documented direction, so the end of a
//! frame is always exactly the start of the next one and no error can accumulate.

use serde::{Deserialize, Serialize};

/// Audio positions are counted in samples at this rate.
pub const SAMPLE_RATE: i64 = 48_000;

/// Containers round timestamps (Matroska to the nearest millisecond), so a source frame may claim
/// to start up to half a millisecond later than it really does. Kept well under the 1 ms by which
/// one second of 29.97 fps differs from 30 whole frames.
pub const PTS_SLACK_US: i64 = 600;

const MAX_FPS: u32 = 240;

/// A constant frame rate as a reduced fraction, e.g. 30000/1001.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(try_from = "RawRate")]
pub struct FrameRate {
    num: u32,
    den: u32,
}

#[derive(Deserialize)]
struct RawRate {
    num: u32,
    den: u32,
}

impl TryFrom<RawRate> for FrameRate {
    type Error = &'static str;
    fn try_from(raw: RawRate) -> Result<Self, Self::Error> {
        FrameRate::new(raw.num, raw.den).ok_or("invalid frame rate")
    }
}

const fn preset(num: u32, den: u32) -> FrameRate {
    FrameRate { num, den }
}

impl FrameRate {
    pub const PRESETS: [FrameRate; 8] = [
        preset(24_000, 1001),
        preset(24, 1),
        preset(25, 1),
        preset(30_000, 1001),
        preset(30, 1),
        preset(50, 1),
        preset(60_000, 1001),
        preset(60, 1),
    ];

    /// Between 1 and 240 frames per second; anything else is `None`.
    pub fn new(num: u32, den: u32) -> Option<Self> {
        if den == 0 || num < den || num as u64 > MAX_FPS as u64 * den as u64 {
            return None;
        }
        let g = gcd(num, den);
        Some(Self { num: num / g, den: den / g })
    }

    pub fn num(self) -> u32 {
        self.num
    }

    pub fn den(self) -> u32 {
        self.den
    }

    /// First sample of frame `f`.
    pub fn frame_to_sample(self, f: i64) -> i64 {
        self.frame_to(f, SAMPLE_RATE)
    }

    pub fn frame_to_us(self, f: i64) -> i64 {
        self.frame_to(f, 1_000_000)
    }

    /// The same for a moment inside a frame, counted in thousandths of frames.
    pub fn thousandths_to_us(self, t: i64) -> i64 {
        let us = t as i128 * 1000 * self.den as i128;
        us.div_euclid(self.num as i128) as i64
    }

    pub fn frame_to_ns(self, f: i64) -> i64 {
        self.frame_to(f, 1_000_000_000)
    }

    /// The frame that contains sample `s`.
    pub fn sample_to_frame_floor(self, s: i64) -> i64 {
        // floor(f·R·den/num) <= s  ⇔  f·R·den < (s+1)·num
        let scale = SAMPLE_RATE as i128 * self.den as i128;
        (((s as i128 + 1) * self.num as i128 - 1).div_euclid(scale)) as i64
    }

    /// The first frame that starts at or after sample `s`.
    pub fn sample_to_frame_ceil(self, s: i64) -> i64 {
        self.sample_to_frame_floor(s - 1) + 1
    }

    /// The frame whose start is nearest to sample `s`; a tie goes to the later frame.
    pub fn sample_to_frame_round(self, s: i64) -> i64 {
        let f = self.sample_to_frame_floor(s);
        let before = s - self.frame_to_sample(f);
        let after = self.frame_to_sample(f + 1) - s;
        if before < after {
            f
        } else {
            f + 1
        }
    }

    /// Whole frames that fit in a source lasting `us` microseconds.
    pub fn us_to_frames(self, us: i64) -> i64 {
        if us <= 0 {
            return 0;
        }
        let num = (us + PTS_SLACK_US) as i128 * self.num as i128;
        num.div_euclid(1_000_000 * self.den as i128) as i64
    }

    /// The same instant on another frame grid, to the nearest frame.
    pub fn convert_frame(self, f: i64, to: FrameRate) -> i64 {
        let num = f as i128 * self.den as i128 * to.num as i128;
        let den = self.num as i128 * to.den as i128;
        (2 * num + den).div_euclid(2 * den) as i64
    }

    fn frame_to(self, f: i64, units_per_second: i64) -> i64 {
        let units = f as i128 * units_per_second as i128 * self.den as i128;
        units.div_euclid(self.num as i128) as i64
    }
}

fn gcd(a: u32, b: u32) -> u32 {
    if b == 0 {
        a
    } else {
        gcd(b, a % b)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rate(num: u32, den: u32) -> FrameRate {
        FrameRate::new(num, den).unwrap()
    }

    #[test]
    fn frame_sample_roundtrip() {
        for r in FrameRate::PRESETS {
            for f in (0..20_000).chain(5_000_000..5_001_000) {
                let s = r.frame_to_sample(f);
                assert_eq!(r.sample_to_frame_floor(s), f, "{r:?} floor {f}");
                assert_eq!(r.sample_to_frame_ceil(s), f, "{r:?} ceil {f}");
                assert_eq!(r.sample_to_frame_round(s), f, "{r:?} round {f}");
            }
        }
    }

    #[test]
    fn positions_inside_a_frame_resolve_to_its_edges() {
        for r in FrameRate::PRESETS {
            for f in [0, 1, 7, 1000, 123_457] {
                let (a, b) = (r.frame_to_sample(f), r.frame_to_sample(f + 1));
                assert_eq!(r.sample_to_frame_floor(b - 1), f);
                assert_eq!(r.sample_to_frame_ceil(a + 1), f + 1);
                assert_eq!(r.sample_to_frame_round(a + 1), f);
                assert_eq!(r.sample_to_frame_round(b - 1), f + 1);
            }
        }
    }

    #[test]
    fn known_values() {
        let ntsc = rate(30_000, 1001);
        assert_eq!(ntsc.frame_to_sample(1), 1601);
        assert_eq!(ntsc.frame_to_sample(5), 8008);
        assert_eq!(rate(30, 1).frame_to_sample(1), 1600);
        assert_eq!(rate(24_000, 1001).frame_to_sample(24_000), 1001 * SAMPLE_RATE);
        assert_eq!(rate(30, 1).frame_to_us(1), 33_333);
        assert_eq!(ntsc.frame_to_ns(30_000), 1_001_000_000_000);
        assert_eq!(ntsc.thousandths_to_us(1500), 50_050);
        for f in [0, 1, 7, 29_999, 1_078_921] {
            assert_eq!(ntsc.thousandths_to_us(f * 1000), ntsc.frame_to_us(f));
        }
    }

    #[test]
    fn boundaries_tile_without_gap() {
        let ntsc = rate(30_000, 1001);
        let mut total = 0;
        for f in 0..30_000 {
            let len = ntsc.frame_to_sample(f + 1) - ntsc.frame_to_sample(f);
            assert!(len == 1601 || len == 1602, "frame {f} is {len} samples");
            total += len;
        }
        assert_eq!(total, ntsc.frame_to_sample(30_000));
    }

    #[test]
    fn ten_hours_no_drift() {
        let ntsc = rate(30_000, 1001);
        let f = 1_078_921i64;
        assert_eq!(ntsc.frame_to_sample(f) as i128, f as i128 * 48_000 * 1001 / 30_000);
    }

    #[test]
    fn duration_tolerates_truncated_us() {
        assert_eq!(rate(30_000, 1001).us_to_frames(33_366), 1);
        assert_eq!(rate(30, 1).us_to_frames(10_000_000), 300);
        assert_eq!(rate(30_000, 1001).us_to_frames(1_000_000), 29);
        assert_eq!(rate(30, 1).us_to_frames(0), 0);
    }

    #[test]
    fn rate_is_reduced_and_validated() {
        assert_eq!(rate(60, 2), rate(30, 1));
        assert_eq!(FrameRate::new(30, 0), None);
        assert_eq!(FrameRate::new(0, 1), None);
        assert_eq!(FrameRate::new(1000, 1), None);
    }

    #[test]
    fn converting_between_rates_picks_the_nearest_frame() {
        assert_eq!(rate(30, 1).convert_frame(30, rate(60, 1)), 60);
        assert_eq!(rate(60, 1).convert_frame(61, rate(30, 1)), 31);
        assert_eq!(rate(25, 1).convert_frame(25, rate(30_000, 1001)), 30);
    }
}
