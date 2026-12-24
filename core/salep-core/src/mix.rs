//! Adding up everything audible.

use std::f32::consts::FRAC_PI_2;

use crate::plan::Segment;

pub trait SoundSource {
    /// Fills `out` with stereo samples of the segment's source, starting at source sample `from`.
    fn read(&mut self, segment: &Segment, from: i64, out: &mut [f32]);
}

#[derive(Default)]
pub struct Mixer {
    scratch: Vec<f32>,
}

impl Mixer {
    /// Renders the interleaved stereo block that starts at timeline sample `at`.
    pub fn render(&mut self, segments: &[Segment], at: i64, out: &mut [f32], source: &mut impl SoundSource) {
        out.fill(0.0);
        let end = at + (out.len() / 2) as i64;
        for segment in segments {
            let (from, to) = (segment.start.max(at), segment.end().min(end));
            if from >= to {
                continue;
            }
            let range = (from - at) as usize * 2..(to - at) as usize * 2;
            self.scratch.clear();
            self.scratch.resize(range.len(), 0.0);
            source.read(segment, segment.source_in + from - segment.start, &mut self.scratch);
            fade(segment, from - segment.start, &mut self.scratch);
            for (o, s) in out[range].iter_mut().zip(&self.scratch) {
                *o += s;
            }
        }
        for sample in out {
            *sample = sample.clamp(-1.0, 1.0);
        }
    }
}

/// Turns down the ends of a segment, of which `samples` begin at position `at`. Two sounds that
/// pass over into each other this way stay equally loud together.
fn fade(segment: &Segment, at: i64, samples: &mut [f32]) {
    if segment.fade_in == 0 && segment.fade_out == 0 {
        return;
    }
    let level = |done: i64, of: i64| {
        if done < of {
            ((done as f32 + 0.5) / of as f32 * FRAC_PI_2).sin()
        } else {
            1.0
        }
    };
    for (i, pair) in (at..).zip(samples.chunks_exact_mut(2)) {
        let gain = level(i, segment.fade_in) * level(segment.len - 1 - i, segment.fade_out);
        pair.iter_mut().for_each(|s| *s *= gain);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Plays back the source position itself, so that a wrong offset shows up as a wrong value.
    struct Ramp;

    impl SoundSource for Ramp {
        fn read(&mut self, segment: &Segment, from: i64, out: &mut [f32]) {
            for (i, s) in out.chunks_mut(2).enumerate() {
                s[0] = (from + i as i64) as f32 / 1e4;
                s[1] = segment.clip as f32 / 1e4;
            }
        }
    }

    fn segment(clip: u32, start: i64, len: i64, source_in: i64) -> Segment {
        Segment { clip, asset: 1, start, len, source_in, fade_in: 0, fade_out: 0 }
    }

    #[test]
    fn blocks_join_without_seams() {
        let segments = [segment(1, 100, 400, 1000), segment(2, 500, 50, 0)];
        let mut mixer = Mixer::default();
        let mut whole = vec![0.0; 1200];
        mixer.render(&segments, 0, &mut whole, &mut Ramp);
        let mut parts = Vec::new();
        for (i, n) in [7usize, 93, 1, 399, 60, 40].iter().scan(0, |at, n| {
            let start = *at;
            *at += n;
            Some((start, *n))
        }) {
            let mut block = vec![9.0; n * 2];
            mixer.render(&segments, i as i64, &mut block, &mut Ramp);
            parts.extend(block);
        }
        assert_eq!(parts, whole);
        assert_eq!(whole[99 * 2], 0.0);
        assert_eq!(whole[100 * 2], 0.1);
        assert_eq!(whole[499 * 2], 0.1399);
        assert_eq!(whole[500 * 2], 0.0);
        assert_eq!(whole[501 * 2], 0.0001);
        assert_eq!(whole[550 * 2 + 1], 0.0);
    }

    /// One steady tone per clip, as strong as `loudness`.
    struct Steady(f32);

    impl SoundSource for Steady {
        fn read(&mut self, segment: &Segment, _: i64, out: &mut [f32]) {
            for s in out.chunks_mut(2) {
                (s[0], s[1]) = if segment.clip == 1 { (self.0, 0.0) } else { (0.0, self.0) };
            }
        }
    }

    #[test]
    fn fades_are_smooth_and_keep_the_loudness() {
        let first = Segment { fade_out: 1000, ..segment(1, 0, 3000, 0) };
        let second = Segment { fade_in: 1000, ..segment(2, 2000, 3000, 0) };
        let mut out = vec![0.0; 10_000];
        Mixer::default().render(&[first, second], 0, &mut out, &mut Steady(0.5));
        for (i, pair) in out.chunks(2).enumerate() {
            let loudness = (pair[0] * pair[0] + pair[1] * pair[1]).sqrt();
            assert!((loudness - 0.5).abs() < 1e-3, "sample {i}: {pair:?}");
        }
        for i in 1..5000 {
            for side in 0..2 {
                let step = (out[2 * i + side] - out[2 * i - 2 + side]).abs();
                assert!(step < 0.001, "a click at sample {i}: {step}");
            }
        }
        assert_eq!((out[1999 * 2], out[3000 * 2]), (0.5, 0.0));
        assert_eq!((out[1999 * 2 + 1], out[3000 * 2 + 1]), (0.0, 0.5));
    }

    #[test]
    fn a_fade_does_not_depend_on_the_blocks() {
        let faded = Segment { fade_in: 70, fade_out: 50, ..segment(1, 30, 200, 0) };
        let mut whole = vec![0.0; 600];
        Mixer::default().render(&[faded], 0, &mut whole, &mut Steady(1.0));
        let mut parts = vec![0.0; 600];
        for (i, block) in parts.chunks_mut(2 * 37).enumerate() {
            Mixer::default().render(&[faded], i as i64 * 37, block, &mut Steady(1.0));
        }
        assert_eq!(parts, whole);
        assert!(whole[30 * 2] > 0.0 && whole[30 * 2] < 0.02);
        assert_eq!(whole[150 * 2], 1.0);
    }

    #[test]
    fn overlapping_sound_adds_up_and_never_clips_over() {
        struct Loud;
        impl SoundSource for Loud {
            fn read(&mut self, _: &Segment, _: i64, out: &mut [f32]) {
                out.fill(0.4);
            }
        }
        let mut out = vec![0.0; 20];
        let mut mixer = Mixer::default();
        mixer.render(&[segment(1, 0, 10, 0), segment(2, 0, 10, 0)], 0, &mut out, &mut Loud);
        assert!(out.iter().all(|&v| (v - 0.8).abs() < 1e-6));
        let three = [segment(1, 0, 10, 0), segment(2, 0, 10, 0), segment(3, 0, 10, 0)];
        mixer.render(&three, 0, &mut out, &mut Loud);
        assert!(out.iter().all(|&v| v == 1.0));
    }
}
