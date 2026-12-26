//! Sound that runs faster or slower and keeps its pitch.
//!
//! What is heard is put together from short pieces of the source, each blended into the next. The
//! pieces are as long as ever, only the way from one to the next is longer or shorter. Each is
//! moved a little to where it goes on most like the one before (known as WSOLA).

use std::f32::consts::PI;

use crate::lanes::add_product;
use crate::mix::SoundSource;
use crate::plan::Segment;

/// How long two pieces are blended, in samples. A piece is twice as long.
const BLEND: usize = 960;
/// How far a piece may be moved either way. Enough for one wave of a deep voice.
pub(crate) const LEEWAY: i64 = 480;
/// The first search looks at every so many samples only.
const COARSE: usize = 4;
/// How many sums are kept in a comparison. With fewer, large cores would wait for them.
const LANES: usize = 16;
/// No sample is left out of either search.
const _: () = assert!(BLEND.is_multiple_of(LANES * COARSE));

/// The sound of one clip, read from its source once and in order.
pub struct Stretch {
    of: (u32, u32, i64, u32),
    /// How far into the stretched sound, counted like a segment's `lead`, `ready` begins.
    at: i64,
    ready: Vec<f32>,
    /// What the source goes on with after `ready`.
    tail: Vec<f32>,
    /// Source samples from `base` on.
    source: Vec<f32>,
    base: i64,
}

impl Stretch {
    pub fn new(segment: &Segment) -> Self {
        let (ready, tail, source) = Default::default();
        Self { of: identity(segment), at: i64::MIN, ready, tail, source, base: 0 }
    }

    pub fn belongs_to(&self, segment: &Segment) -> bool {
        self.of == identity(segment)
    }

    /// Fills `out` with what is heard from `k` samples after the start of the segment.
    pub fn read(&mut self, segment: &Segment, k: i64, out: &mut [f32], source: &mut impl SoundSource) {
        let mut at = segment.lead + k;
        let mut filled = 0;
        while filled < out.len() {
            let end = self.at.saturating_add((self.ready.len() / 2) as i64);
            if at < self.at || at > end {
                self.jump(segment, at, source);
            } else if at == end {
                self.next(segment, source);
            } else {
                let ready = &self.ready[(at - self.at) as usize * 2..];
                let count = ready.len().min(out.len() - filled);
                out[filled..filled + count].copy_from_slice(&ready[..count]);
                filled += count;
                at += (count / 2) as i64;
            }
        }
    }

    /// Starts afresh, as if everything had been in its place so far.
    fn jump(&mut self, segment: &Segment, at: i64, source: &mut impl SoundSource) {
        self.at = at;
        self.ready.clear();
        let from = segment.source_at(at - segment.lead);
        self.fetch(segment, from.min(due(segment, at)) - LEEWAY, from + BLEND as i64, source);
        let from = (from - self.base) as usize * 2;
        self.tail.clear();
        self.tail.extend_from_slice(&self.source[from..from + BLEND * 2]);
    }

    /// Puts the next piece together.
    fn next(&mut self, segment: &Segment, source: &mut impl SoundSource) {
        self.at += (self.ready.len() / 2) as i64;
        let due = due(segment, self.at);
        self.fetch(segment, due - LEEWAY, due + LEEWAY + 2 * BLEND as i64, source);
        let from = self.most_alike() * 2;
        let (piece, rest) = self.source[from..from + BLEND * 4].split_at(BLEND * 2);
        self.ready.clear();
        for (i, (old, new)) in self.tail.chunks_exact(2).zip(piece.chunks_exact(2)).enumerate() {
            let part = 0.5 - 0.5 * ((i as f32 + 0.5) / BLEND as f32 * PI).cos();
            self.ready.extend([0, 1].map(|side| old[side] + (new[side] - old[side]) * part));
        }
        self.tail.clear();
        self.tail.extend_from_slice(rest);
    }

    /// Where in `source` it sounds most like `tail`.
    fn most_alike(&self) -> usize {
        let mono = |of: &[f32], step: usize| -> Vec<f32> {
            of.chunks_exact(step * 2).map(|c| c.iter().sum()).collect()
        };
        let around = &self.source[..(2 * LEEWAY as usize + BLEND) * 2];
        let best = |tail: &[f32], source: &[f32], middle: usize, reach: usize| {
            // Where it should be wins unless another place is really better.
            let places = (middle.saturating_sub(reach)..=middle + reach).filter(|i| *i != middle);
            let mut best = (middle, likeness(tail, &source[middle..]));
            for i in places.filter(|i| i + tail.len() <= source.len()) {
                let score = likeness(tail, &source[i..]);
                if score > best.1 {
                    best = (i, score);
                }
            }
            best.0
        };
        let middle = LEEWAY as usize / COARSE;
        let rough = best(&mono(&self.tail, COARSE), &mono(around, COARSE), middle, middle);
        best(&mono(&self.tail, 1), &mono(around, 1), rough * COARSE, COARSE - 1)
    }

    /// Makes `source` reach from `from` to at least `to`. Before the start of a file it is silent.
    fn fetch(&mut self, segment: &Segment, from: i64, to: i64, source: &mut impl SoundSource) {
        let end = self.base + (self.source.len() / 2) as i64;
        if (self.base..=end).contains(&from) {
            self.source.drain(..(from - self.base) as usize * 2);
        } else {
            self.source.clear();
        }
        self.base = from;
        let have = self.source.len();
        let missing = from + (have / 2) as i64;
        self.source.resize(have.max((to - from) as usize * 2), 0.0);
        let silent = (-missing).clamp(0, to - missing) as usize * 2;
        let new = &mut self.source[have..];
        if silent < new.len() {
            source.read(segment, missing.max(0), &mut new[silent..]);
        }
    }
}

/// Where the piece begins that is to be heard from `at` on. Its middle is right on time, but
/// nothing from before the segment is wanted.
fn due(segment: &Segment, at: i64) -> i64 {
    let middle = BLEND as i64;
    (segment.source_at(at - segment.lead + middle) - middle).max(segment.source_at(0))
}

fn identity(segment: &Segment) -> (u32, u32, i64, u32) {
    (segment.clip, segment.asset, segment.source_in, segment.speed)
}

/// How much `b` moves like `a`, whichever of them is louder.
fn likeness(a: &[f32], b: &[f32]) -> f32 {
    let (mut product, mut power) = ([0.0; LANES], [0.0; LANES]);
    for (a, b) in a.chunks_exact(LANES).zip(b.chunks_exact(LANES)) {
        for i in 0..LANES {
            product[i] = add_product(product[i], a[i], b[i]);
            power[i] = add_product(power[i], b[i], b[i]);
        }
    }
    let (product, power): (f32, f32) = (product.iter().sum(), power.iter().sum());
    if power > 1e-6 {
        product / power.sqrt()
    } else {
        0.0
    }
}

#[cfg(test)]
mod tests {
    use crate::mix::{Mixer, SoundSource};
    use crate::plan::Segment;

    const TAU: f64 = std::f64::consts::TAU;
    const SPEEDS: [u32; 10] = [100, 250, 500, 900, 999, 1100, 1500, 2000, 4000, 10_000];

    struct Tone {
        hertz: f64,
        /// Silent before this source sample.
        from: i64,
        reads: Vec<(i64, i64)>,
    }

    impl Tone {
        fn new(hertz: f64) -> Self {
            Self { hertz, from: 0, reads: Vec::new() }
        }
    }

    impl SoundSource for Tone {
        fn read(&mut self, _: &Segment, from: i64, out: &mut [f32]) {
            assert!(from >= 0, "nothing comes before the start of a file");
            self.reads.push((from, from + (out.len() / 2) as i64));
            for (at, pair) in (from..).zip(out.chunks_exact_mut(2)) {
                let tone = (at as f64 * self.hertz / 48_000.0 * TAU).sin() * 0.5;
                pair.fill(if at < self.from { 0.0 } else { tone as f32 });
            }
        }
    }

    fn segment(speed: u32, len: i64) -> Segment {
        let (fade_in, fade_out, lead) = (0, 0, 0);
        Segment {
            clip: 1,
            asset: 1,
            start: 0,
            len,
            source_in: 5000,
            fade_in,
            fade_out,
            speed,
            lead,
            volume: 1000,
        }
    }

    /// The left side of what is heard.
    fn play(mixer: &mut Mixer, s: &Segment, from: i64, len: usize, source: &mut Tone) -> Vec<f32> {
        let mut heard = Vec::new();
        while heard.len() < len {
            let n = 480.min(len - heard.len());
            let mut block = vec![0.0; n * 2];
            mixer.render(&[*s], from + heard.len() as i64, &mut block, source);
            assert!(block.chunks_exact(2).all(|p| p[0] == p[1]));
            heard.extend(block.iter().step_by(2));
        }
        heard
    }

    #[test]
    fn pitch_and_loudness_stay_at_any_speed() {
        for speed in SPEEDS {
            for hertz in [110.0, 440.0, 1000.0, 5000.0] {
                let mut tone = Tone::new(hertz);
                let heard = play(&mut Mixer::default(), &segment(speed, 48_000), 0, 48_000, &mut tone);
                let rising = heard.windows(2).filter(|w| w[0] < 0.0 && w[1] >= 0.0).count() as f64;
                assert!((rising - hertz).abs() <= 2.0 + hertz * 0.005, "{hertz} Hz at {speed}: {rising}");
                let loud = (heard.iter().map(|s| s * s).sum::<f32>() / 48_000.0).sqrt();
                assert!((loud - 0.3536).abs() < 0.01, "{hertz} Hz at {speed}: {loud}");
                let steepest = (0.5 * hertz / 48_000.0 * TAU) as f32;
                let step = heard.windows(2).map(|w| (w[1] - w[0]).abs()).fold(0.0, f32::max);
                assert!(step <= steepest * 1.2 + 1e-4, "{hertz} Hz at {speed} clicks: {step}");
            }
        }
    }

    #[test]
    fn everything_is_heard_at_its_time() {
        for speed in SPEEDS {
            let mut tone = Tone { from: 29_000, ..Tone::new(1000.0) };
            let due = (24_000 * 1000 / i64::from(speed)) as usize;
            let mut mixer = Mixer::default();
            let from = due.saturating_sub(9600);
            let heard = play(&mut mixer, &segment(speed, 1 << 30), from as i64, 24_000, &mut tone);
            let begins = from + heard.iter().position(|s| s.abs() > 0.25).unwrap();
            // Half a piece, both of what is heard and of the source it takes longer or shorter over.
            assert!(
                begins.abs_diff(due) < 960 + 960_000 / speed as usize,
                "at {speed} due at {due} and heard at {begins}"
            );
        }
    }

    #[test]
    fn blocks_make_no_difference() {
        let s = segment(1700, 20_000);
        let whole = {
            let mut out = vec![0.0; 40_000];
            Mixer::default().render(&[s], 0, &mut out, &mut Tone::new(300.0));
            out
        };
        let mut parts = vec![0.0; 40_000];
        let (mut mixer, mut tone) = (Mixer::default(), Tone::new(300.0));
        for (i, block) in parts.chunks_mut(2 * 777).enumerate() {
            mixer.render(&[s], i as i64 * 777, block, &mut tone);
        }
        assert_eq!(parts, whole);
        assert!(tone.reads.windows(2).all(|w| w[1].0 >= w[0].1), "a file is read once, from front to back");
    }

    #[test]
    fn a_jump_starts_afresh() {
        let s = segment(2000, 1 << 30);
        let (mut mixer, mut tone) = (Mixer::default(), Tone::new(440.0));
        play(&mut mixer, &s, 0, 5000, &mut tone);
        tone.reads.clear();
        let heard = play(&mut mixer, &s, 480_000, 5000, &mut tone);
        assert!(tone.reads[0].0.abs_diff(5000 + 960_000) <= 960, "{:?}", tone.reads[0]);
        assert_eq!(heard, play(&mut Mixer::default(), &s, 480_000, 5000, &mut tone));
        // Back again, and to where nothing comes before.
        let early = Segment { source_in: 0, ..s };
        play(&mut mixer, &early, 0, 5000, &mut tone);
    }

    #[test]
    fn half_way_in_it_goes_on_from_there() {
        let mut tone = Tone::new(440.0);
        let s = Segment { lead: 48_000, start: 700, ..segment(500, 9000) };
        play(&mut Mixer::default(), &s, 0, 9000, &mut tone);
        assert!(tone.reads[0].0.abs_diff(5000 + 24_000) <= 960, "{:?}", tone.reads[0]);
    }

    #[test]
    fn two_clips_at_once_do_not_mix_up() {
        let (a, b) = (segment(1500, 9000), Segment { clip: 2, start: 300, ..segment(700, 9000) });
        let render = |all: &[Segment]| {
            let (mut mixer, mut out) = (Mixer::default(), vec![0.0; 16_000]);
            for (i, block) in out.chunks_mut(960).enumerate() {
                mixer.render(all, i as i64 * 480, block, &mut Tone::new(200.0));
            }
            out
        };
        let (one, other, both) = (render(&[a]), render(&[b]), render(&[a, b]));
        for ((x, y), sum) in one.iter().zip(&other).zip(both) {
            assert!(((x + y).clamp(-1.0, 1.0) - sum).abs() < 1e-6);
        }
    }

    #[test]
    fn silence_stays_silent() {
        let mut tone = Tone { from: i64::MAX, ..Tone::new(1.0) };
        let heard = play(&mut Mixer::default(), &segment(300, 48_000), 0, 48_000, &mut tone);
        assert!(heard.iter().all(|s| *s == 0.0));
    }
}
