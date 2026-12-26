//! How fine pictures are kept, and how the sound of an exported film is laid out.

use salep_core::time::SAMPLE_RATE;

/// Every device can handle textures of this size.
const MAX_TEXTURE: u32 = 4096;

/// How many pixels the longer side of a picture may have for a film of this size. Twice as many as
/// the film has leaves room for zooming in.
pub fn picture_side(canvas: (u32, u32)) -> u32 {
    (canvas.0.max(canvas.1) * 2).min(MAX_TEXTURE)
}

/// The same for a screen that shows the film in this size. It does not change with every pixel, or
/// the pictures would be read again.
pub fn picture_side_on(screen: (u32, u32), canvas: (u32, u32)) -> u32 {
    const STEP: u32 = 512;
    (screen.0.max(screen.1) * 2).next_multiple_of(STEP).min(picture_side(canvas))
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
    fn pictures_are_twice_as_fine_as_they_can_be_seen() {
        assert_eq!(picture_side((1920, 1080)), 3840);
        assert_eq!(picture_side((1080, 1920)), 3840);
        assert_eq!(picture_side((3840, 2160)), 4096);
        assert_eq!(picture_side_on((1080, 608), (1920, 1080)), 2560);
        assert_eq!(picture_side_on((1080, 640), (1920, 1080)), 2560);
        assert_eq!(picture_side_on((540, 960), (1080, 1920)), 2048);
        // Never finer than for the film itself.
        assert_eq!(picture_side_on((1080, 608), (640, 360)), 1280);
        assert_eq!(picture_side_on((2560, 1440), (3840, 2160)), 4096);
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
