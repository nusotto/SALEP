//! How much room an exported film gets.

use salep_core::time::FrameRate;

const LOWEST: u64 = 2_000_000;
const HIGHEST: u64 = 80_000_000;

pub const AUDIO_BITRATE: u32 = 192_000;

/// Bits per second for H.264: 0.16 bits for every pixel shown, about 10 Mbit/s at 1080p30.
pub fn video_bitrate(size: (u32, u32), rate: FrameRate) -> u32 {
    let pixels = u64::from(size.0) * u64::from(size.1) * u64::from(rate.num()) / u64::from(rate.den());
    (pixels * 4 / 25).clamp(LOWEST, HIGHEST) as u32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bitrate_follows_size_and_speed() {
        let fps = |num, den| FrameRate::new(num, den).unwrap();
        assert_eq!(video_bitrate((1920, 1080), fps(30, 1)), 9_953_280);
        assert_eq!(video_bitrate((1920, 1080), fps(60, 1)), 19_906_560);
        assert_eq!(video_bitrate((1080, 1920), fps(30_000, 1001)), 9_943_336);
        assert_eq!(video_bitrate((320, 240), fps(24, 1)), 2_000_000);
        assert_eq!(video_bitrate((4096, 4096), fps(120, 1)), 80_000_000);
    }
}
