//! The size, speed and quality a film is written in, which need not be those of its project.

use crate::composition::{Composition, InvalidSize};
use crate::model::Project;
use crate::time::{FrameRate, SAMPLE_RATE};

const LOWEST: u64 = 2_000_000;
const HIGHEST: u64 = 80_000_000;

pub const AUDIO_BITRATE: u32 = 192_000;

/// Bits per second for H.264: 0.16 bits for every pixel shown, about 10 Mbit/s at 1080p30, times
/// `quality` in thousandths.
pub fn video_bitrate(size: (u32, u32), rate: FrameRate, quality: u32) -> u32 {
    let pixels = u64::from(size.0) * u64::from(size.1) * u64::from(rate.num()) / u64::from(rate.den());
    let usual = (pixels * 4 / 25).clamp(LOWEST, HIGHEST);
    (usual * u64::from(quality) / 1000).min(HIGHEST) as u32
}

/// About how many bytes a film of that many `samples` takes.
pub fn film_bytes(video_bitrate: u32, samples: i64) -> i64 {
    let bits = i128::from(video_bitrate + AUDIO_BITRATE) * i128::from(samples.max(0));
    (bits / i128::from(SAMPLE_RATE) / 8) as i64
}

/// Each frame of the film shows the project frame that is on the screen at that moment.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Target {
    canvas: Composition,
    /// How many frames the project has, at which rate.
    frames: i64,
    from: FrameRate,
}

impl Target {
    pub fn new(p: &Project, width: u32, height: u32, rate: FrameRate) -> Result<Self, InvalidSize> {
        let canvas = Composition::new(width, height, rate)?;
        Ok(Self { canvas, frames: p.duration_frames(), from: p.rate() })
    }

    pub fn size(&self) -> (u32, u32) {
        self.canvas.size()
    }

    pub fn rate(&self) -> FrameRate {
        self.canvas.rate()
    }

    /// How many frames the film has. The last may be over a little after the project.
    pub fn frames(&self) -> i64 {
        let (num, den) = self.ratio();
        (self.frames as i128 * den + num - 1).div_euclid(num) as i64
    }

    /// The project frame in frame `f` of the film.
    pub fn shown(&self, f: i64) -> i64 {
        let (num, den) = self.ratio();
        (f as i128 * num).div_euclid(den) as i64
    }

    /// How far the sound goes until frame `f` of the film is over.
    pub fn sound_until(&self, f: i64) -> i64 {
        self.rate().frame_to_sample(f + 1).min(self.from.frame_to_sample(self.frames))
    }

    /// Project frames for each frame of the film, as a fraction.
    fn ratio(&self) -> (i128, i128) {
        let (from, to) = (self.from, self.rate());
        (from.num() as i128 * to.den() as i128, from.den() as i128 * to.num() as i128)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::edit::Command::*;
    use crate::testkit::*;

    fn film(rate: FrameRate, frames: i64) -> Project {
        let mut p = project(rate);
        let clip = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        p.run(TrimEnd { clip, at: p.at(frames) }).unwrap();
        assert_eq!(p.duration_frames(), frames);
        p
    }

    fn shown(from: FrameRate, frames: i64, to: FrameRate) -> Vec<i64> {
        let target = Target::new(&film(from, frames), 1280, 720, to).unwrap();
        (0..target.frames()).map(|f| target.shown(f)).collect()
    }

    #[test]
    fn at_its_own_rate_a_film_has_the_frames_of_the_project() {
        for rate in FrameRate::PRESETS {
            assert_eq!(shown(rate, 1000, rate), (0..1000).collect::<Vec<_>>());
        }
    }

    #[test]
    fn another_rate_leaves_frames_out_or_repeats_them() {
        assert_eq!(shown(fps(60), 7, fps(30)), [0, 2, 4, 6]);
        assert_eq!(shown(fps(30), 3, fps(60)), [0, 0, 1, 1, 2, 2]);
        assert_eq!(shown(fps(30), 5, fps(24)), [0, 1, 2, 3]);
        assert_eq!(shown(fps(24), 4, fps(30)), [0, 0, 1, 2, 3]);
    }

    #[test]
    fn a_film_is_as_long_as_its_project_at_any_rate() {
        for from in FrameRate::PRESETS {
            for to in FrameRate::PRESETS {
                for frames in [1, 2, 89, 100_000] {
                    let p = film(from, frames.min(5000));
                    let target = Target::new(&p, 1920, 1080, to).unwrap();
                    let (last, end) = (target.frames() - 1, p.at(p.duration_frames()));
                    assert!(to.frame_to_sample(last) <= end && to.frame_to_sample(last + 1) >= end - 1);
                    assert_eq!(target.shown(0), 0);
                    assert!((0..p.duration_frames()).contains(&target.shown(last)));
                    assert_eq!(target.sound_until(last), end, "{from:?} to {to:?}");
                    // What is shown began by then and is not over.
                    for f in [last / 3, last / 2, last] {
                        let (at, shown) = (to.frame_to_us(f), target.shown(f));
                        assert!((from.frame_to_us(shown) - 1..=from.frame_to_us(shown + 1)).contains(&at));
                    }
                }
            }
        }
    }

    #[test]
    fn a_size_no_encoder_takes_is_refused() {
        assert!(Target::new(&film(fps(30), 2), 853, 480, fps(30)).is_err());
        assert!(Target::new(&film(fps(30), 2), 854, 480, fps(30)).is_ok());
    }

    #[test]
    fn bitrate_follows_size_and_speed() {
        let fps = |num, den| FrameRate::new(num, den).unwrap();
        assert_eq!(video_bitrate((1920, 1080), fps(30, 1), 1000), 9_953_280);
        assert_eq!(video_bitrate((1920, 1080), fps(60, 1), 1000), 19_906_560);
        assert_eq!(video_bitrate((1080, 1920), fps(30_000, 1001), 1000), 9_943_336);
        assert_eq!(video_bitrate((320, 240), fps(24, 1), 1000), 2_000_000);
        assert_eq!(video_bitrate((4096, 4096), fps(120, 1), 1000), 80_000_000);
    }

    #[test]
    fn quality_scales_the_bitrate() {
        let (size, rate) = ((1920, 1080), FrameRate::new(30, 1).unwrap());
        assert_eq!(video_bitrate(size, rate, 500), 4_976_640);
        assert_eq!(video_bitrate(size, rate, 2000), 19_906_560);
        assert_eq!(video_bitrate((320, 240), rate, 500), 1_000_000);
        assert_eq!(video_bitrate((4096, 4096), rate, 2000), 80_000_000, "no encoder takes more");
    }

    #[test]
    fn a_film_takes_what_its_picture_and_sound_take() {
        assert_eq!(film_bytes(7_808_000, SAMPLE_RATE), 1_000_000);
        assert_eq!(film_bytes(7_808_000, 90 * SAMPLE_RATE), 90_000_000);
        // A whole day of the best there is.
        assert_eq!(film_bytes(80_000_000, 86_400 * SAMPLE_RATE), 866_073_600_000);
        assert_eq!(film_bytes(80_000_000, 0), 0);
    }
}
