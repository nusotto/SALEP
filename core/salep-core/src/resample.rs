//! Any source rate and channel layout to 48 kHz stereo.

use std::f64::consts::PI;

use crate::time::SAMPLE_RATE;

/// Filter length in input samples when not reducing the rate.
const TAPS: usize = 32;

/// A polyphase windowed-sinc converter. The position in the source is a pair of integers, so a
/// long file neither drifts nor changes pitch.
pub struct Resampler {
    channels: usize,
    /// Output advances `step / phases` input samples per output sample.
    phases: usize,
    step: usize,
    taps: usize,
    filter: Vec<f32>,
    /// Stereo input still needed, starting `taps / 2 - 1` samples before the current position.
    held: Vec<[f32; 2]>,
    /// Current position relative to the start of `held`: whole samples and phase.
    index: usize,
    phase: usize,
    pushed: u64,
    produced: u64,
}

impl Resampler {
    pub fn new(rate: u32, channels: usize) -> Self {
        let rate = rate.max(1) as usize;
        let g = gcd(rate, SAMPLE_RATE as usize);
        let (phases, step) = (SAMPLE_RATE as usize / g, rate / g);
        let stretch = (step as f64 / phases as f64).max(1.0);
        let taps = ((TAPS as f64 * stretch).ceil() as usize).next_multiple_of(2);
        let filter = if phases == step { Vec::new() } else { design(phases, taps, stretch) };
        let mut r = Self {
            channels: channels.max(1),
            phases,
            step,
            taps,
            filter,
            held: Vec::new(),
            index: 0,
            phase: 0,
            pushed: 0,
            produced: 0,
        };
        r.reset();
        r
    }

    /// Starts over as if nothing had been pushed.
    pub fn reset(&mut self) {
        self.held.clear();
        self.held.resize(self.taps / 2 - 1, [0.0; 2]);
        (self.index, self.phase, self.pushed, self.produced) = (0, 0, 0, 0);
    }

    /// Feeds interleaved input and appends all stereo output it completes.
    pub fn push(&mut self, input: &[i16], out: &mut Vec<f32>) {
        let frames = input.chunks_exact(self.channels).map(fold_down);
        if self.filter.is_empty() {
            out.extend(frames.flatten());
            return;
        }
        let before = self.held.len();
        self.held.extend(frames);
        self.pushed += (self.held.len() - before) as u64;
        self.drain(out, u64::MAX);
    }

    /// Flushes the tail so that the output lasts exactly as long as the input did.
    pub fn finish(&mut self, out: &mut Vec<f32>) {
        if self.filter.is_empty() {
            return;
        }
        let total = (self.pushed * self.phases as u64).div_ceil(self.step as u64);
        self.held.resize(self.held.len() + self.taps, [0.0; 2]);
        self.drain(out, total);
        self.reset();
    }

    fn drain(&mut self, out: &mut Vec<f32>, limit: u64) {
        while self.index + self.taps <= self.held.len() && self.produced < limit {
            let weights = &self.filter[self.phase * self.taps..][..self.taps];
            let mut sum = [0f32; 2];
            for (w, s) in weights.iter().zip(&self.held[self.index..]) {
                sum[0] += w * s[0];
                sum[1] += w * s[1];
            }
            out.extend(sum);
            self.produced += 1;
            self.phase += self.step;
            self.index += self.phase / self.phases;
            self.phase %= self.phases;
        }
        let used = self.index.min(self.held.len());
        self.held.drain(..used);
        self.index -= used;
    }
}

/// One row of weights per phase, each adding up to one.
fn design(phases: usize, taps: usize, stretch: f64) -> Vec<f32> {
    let half = taps as f64 / 2.0;
    let cutoff = 0.94 / stretch;
    let mut filter = Vec::with_capacity(phases * taps);
    for phase in 0..phases {
        let centre = half - 1.0 + phase as f64 / phases as f64;
        let row: Vec<f64> = (0..taps)
            .map(|i| {
                let x = i as f64 - centre;
                let sinc = if x == 0.0 { 1.0 } else { (PI * x * cutoff).sin() / (PI * x * cutoff) };
                let w = (x / half).clamp(-1.0, 1.0);
                sinc * (0.42 + 0.5 * (PI * w).cos() + 0.08 * (2.0 * PI * w).cos())
            })
            .collect();
        let sum: f64 = row.iter().sum();
        filter.extend(row.iter().map(|v| (v / sum) as f32));
    }
    filter
}

fn fold_down(frame: &[i16]) -> [f32; 2] {
    let s = |i: usize| frame[i] as f32 / 32_768.0;
    match frame.len() {
        1 => [s(0); 2],
        // Front left, front right, centre, bass, back left, back right.
        6 | 8 => {
            let centre = s(2) * 0.707;
            [(s(0) + centre + s(4) * 0.707) * 0.6, (s(1) + centre + s(5) * 0.707) * 0.6]
        }
        _ => [s(0), s(1)],
    }
}

fn gcd(a: usize, b: usize) -> usize {
    if b == 0 {
        a
    } else {
        gcd(b, a % b)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tone(rate: u32, hz: f64, channels: usize) -> Vec<i16> {
        (0..rate)
            .flat_map(|i| {
                let v = (i as f64 * hz * std::f64::consts::TAU / rate as f64).sin() * 16_000.0;
                std::iter::repeat_n(v as i16, channels)
            })
            .collect()
    }

    fn convert(rate: u32, channels: usize, input: &[i16]) -> Vec<f32> {
        let mut r = Resampler::new(rate, channels);
        let mut out = Vec::new();
        for chunk in input.chunks(channels * 777) {
            r.push(chunk, &mut out);
        }
        r.finish(&mut out);
        out
    }

    fn crossings(stereo: &[f32]) -> usize {
        let left: Vec<f32> = stereo.iter().step_by(2).copied().collect();
        left.windows(2).filter(|w| (w[0] < 0.0) != (w[1] < 0.0)).count()
    }

    #[test]
    fn keeps_pitch_length_and_level() {
        for (rate, channels) in [(44_100, 1), (44_100, 2), (22_050, 1), (96_000, 2), (11_025, 1)] {
            let out = convert(rate, channels, &tone(rate, 1000.0, channels));
            let frames = out.len() / 2;
            assert!((47_999..=48_001).contains(&frames), "{rate}: {frames} frames");
            assert!((1998..=2002).contains(&crossings(&out)), "{rate}: {} crossings", crossings(&out));
            let peak = out[20_000..60_000].iter().fold(0f32, |m, v| m.max(v.abs()));
            assert!((peak - 16_000.0 / 32_768.0).abs() < 0.01, "{rate}: peak {peak}");
            assert!(out.chunks(2).all(|s| s[0] == s[1]));
        }
    }

    #[test]
    fn stays_aligned_in_time() {
        // A click halfway through must stay halfway through.
        let mut input = vec![0i16; 44_100];
        input[22_050] = 30_000;
        let out = convert(44_100, 1, &input);
        let loudest = (0..out.len() / 2).max_by(|a, b| out[a * 2].abs().total_cmp(&out[b * 2].abs()));
        assert_eq!(loudest, Some(24_000));
    }

    #[test]
    fn native_rate_is_untouched() {
        let input = tone(48_000, 440.0, 2);
        let out = convert(48_000, 2, &input);
        let expected: Vec<f32> = input.iter().map(|&v| v as f32 / 32_768.0).collect();
        assert_eq!(out, expected);
    }

    #[test]
    fn surround_folds_down_with_the_centre() {
        let mut frame = [0i16; 6];
        frame[2] = 20_000; // centre only
        let out = convert(48_000, 6, &frame.repeat(10));
        assert!(out.iter().all(|&v| v > 0.2 && v < 0.6), "{:?}", &out[..4]);
    }
}
