//! How loud a sound is from moment to moment, for drawing it.

use crate::time::SAMPLE_RATE;

/// One value stands for this many samples, which is a hundredth of a second.
pub const STEP: i64 = SAMPLE_RATE / 100;

/// The loudest sample of every step in interleaved stereo, up to 255.
pub fn peaks(samples: &[f32]) -> Vec<u8> {
    let loudest = |step: &[f32]| step.iter().fold(0.0f32, |most, s| most.max(s.abs()));
    samples.chunks(STEP as usize * 2).map(|step| (loudest(step) * 255.0).round() as u8).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_loudest_sample_of_either_side_counts() {
        let mut sound = vec![0.0; 960 * 3 + 2];
        sound[5] = 0.5;
        sound[960] = -1.0;
        sound[960 * 2 - 1] = 0.2;
        sound[960 * 3 + 1] = 7.0;
        assert_eq!(peaks(&sound), [128, 255, 0, 255]);
        assert!(peaks(&[]).is_empty());
    }
}
