//! How much room an exported film gets, and how its sound is laid out.

use salep_core::time::{FrameRate, SAMPLE_RATE};

const LOWEST: u64 = 2_000_000;
const HIGHEST: u64 = 80_000_000;

pub const AUDIO_BITRATE: u32 = 192_000;

/// Bits per second for H.264: 0.16 bits for every pixel shown, about 10 Mbit/s at 1080p30.
pub fn video_bitrate(size: (u32, u32), rate: FrameRate) -> u32 {
    let pixels = u64::from(size.0) * u64::from(size.1) * u64::from(rate.num()) / u64::from(rate.den());
    (pixels * 4 / 25).clamp(LOWEST, HIGHEST) as u32
}

/// When sound packet number `index` of the encoder is due, in microseconds, or `None` for the two
/// it begins with. They hold no sound yet, and kept in the film they would delay all the rest.
pub fn sound_packet_time(index: i64) -> Option<i64> {
    const RUN_UP: i64 = 2;
    const SAMPLES: i64 = 1024;
    let packet = index - RUN_UP;
    (packet >= 0).then(|| packet * SAMPLES * 1_000_000 / SAMPLE_RATE)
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

    #[test]
    fn sound_starts_with_the_film_and_has_no_gaps() {
        assert_eq!([0, 1].map(sound_packet_time), [None; 2]);
        assert_eq!(sound_packet_time(2), Some(0));
        assert_eq!(sound_packet_time(3), Some(21_333));
        // Exactly one hour, as 48 000 · 3600 samples fill 168 750 packets.
        assert_eq!(sound_packet_time(2 + 168_750), Some(3_600_000_000));
    }
}
