//! How the sound of an exported film is laid out.

use salep_core::time::SAMPLE_RATE;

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
    fn sound_starts_with_the_film_and_has_no_gaps() {
        assert_eq!([0, 1].map(sound_packet_time), [None; 2]);
        assert_eq!(sound_packet_time(2), Some(0));
        assert_eq!(sound_packet_time(3), Some(21_333));
        // Exactly one hour, as 48 000 · 3600 samples fill 168 750 packets.
        assert_eq!(sound_packet_time(2 + 168_750), Some(3_600_000_000));
    }
}
