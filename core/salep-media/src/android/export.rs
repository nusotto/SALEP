//! Writes the finished film: H.264 or HEVC pictures and AAC sound in an MP4 file.

use std::os::fd::{AsRawFd, OwnedFd};
use std::ptr::{null_mut, NonNull};
use std::sync::Arc;

use ndk_sys as ndk;
use salep_core::mix::Mixer;
use salep_core::model::Project;
use salep_core::output::{Target, AUDIO_BITRATE};
use salep_core::time::SAMPLE_RATE;

use super::scene::Scene;
use super::sound::{Score, Sounds};
use super::sys::{check, BufferInfo, Codec, Format, Output, CODEC_CONFIG, END_OF_STREAM};
use super::window::Window;
use crate::quality::sound_packet_time;
use crate::{Error, Host, Result};

const AAC_LC: i32 = 2;

pub struct Settings<'a> {
    /// The encoder to use, by its system name.
    pub codec: &'a str,
    /// `video/avc` or `video/hevc`.
    pub mime: &'a str,
    pub bitrate: u32,
    pub target: Target,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Outcome {
    Finished,
    Cancelled,
    /// A clip could not be read. A film without it would not be the one that was asked for.
    Unreadable,
}

/// Renders the whole project into `file`. `progress` gets the number of finished frames and that of
/// all, and says whether to go on.
pub fn export(
    host: Arc<dyn Host>,
    p: &Project,
    file: OwnedFd,
    settings: &Settings,
    mut progress: impl FnMut(i64, i64) -> bool,
) -> Result<Outcome> {
    let target = settings.target;
    let (rate, frames) = (target.rate(), target.frames());
    if frames == 0 {
        return Err(Error::new("the project is empty"));
    }
    let picture = Codec::encoder(&video_format(settings)?, Some(settings.codec))?;
    let window = input_window(&picture)?;
    picture.start()?;
    let score = Arc::new(Score::new(p));
    let sound = if score.segments.is_empty() { None } else { Some(SoundTrack::new(host.clone(), score)?) };
    let mut film = Film::new(file, 1 + usize::from(sound.is_some()))?;
    let (mut picture, mut sound) = (Track::new(picture, 0), sound);

    let mut scene = Scene::new(host)?;
    let screen = scene.open(&window)?;
    let end = target.sound_until(frames);
    let mut result = Ok(Outcome::Finished);
    for frame in 0..frames {
        if !progress(frame, frames) {
            result = Ok(Outcome::Cancelled);
            break;
        }
        scene.draw(p, target.shown(frame), target.size(), &|| true);
        let step = scene.show(&screen, Some(rate.frame_to_ns(frame))).and_then(|()| {
            scene.look_ahead(p, target.shown(frame), true);
            picture.drain(&mut film, 0)?;
            match &mut sound {
                Some(sound) => sound.fill(&mut film, target.sound_until(frame), end),
                None => Ok(()),
            }
        });
        if let Err(e) = step {
            result = Err(e);
            break;
        }
        if scene.trouble().or_else(|| sound.as_mut()?.sounds.trouble()).is_some() {
            result = Ok(Outcome::Unreadable);
            break;
        }
    }
    scene.close(screen);
    if result.as_ref().is_ok_and(|r| *r == Outcome::Finished) {
        check("end", unsafe { ndk::AMediaCodec_signalEndOfInputStream(picture.codec.as_ptr()) })?;
        picture.finish(&mut film)?;
        if let Some(sound) = &mut sound {
            sound.track.finish(&mut film)?;
        }
        film.close()?;
        progress(frames, frames);
    }
    result
}

fn video_format(settings: &Settings) -> Result<Format> {
    const FROM_SURFACE: i32 = 0x7F00_0789;
    const BT709: i32 = 1;
    const LIMITED: i32 = 2;
    const SDR: i32 = 3;
    const VARIABLE: i32 = 1;
    let format = Format::new(settings.mime)?;
    let (rate, (width, height)) = (settings.target.rate(), settings.target.size());
    format.set(c"width", width as i32);
    format.set(c"height", height as i32);
    format.set(c"color-format", FROM_SURFACE);
    format.set(c"bitrate", settings.bitrate as i32);
    format.set(c"bitrate-mode", VARIABLE);
    format.set(c"frame-rate", rate.num().div_ceil(rate.den()) as i32);
    format.set(c"i-frame-interval", 1);
    format.set(c"color-standard", BT709);
    format.set(c"color-range", LIMITED);
    format.set(c"color-transfer", SDR);
    Ok(format)
}

fn input_window(codec: &Codec) -> Result<Window> {
    let mut window = null_mut();
    check("input", unsafe { ndk::AMediaCodec_createInputSurface(codec.as_ptr(), &mut window) })?;
    unsafe { Window::from_owned(window.cast()) }.ok_or(Error::new("no input window"))
}

/// The sound of the project on its way into the encoder.
struct SoundTrack {
    track: Track,
    sounds: Sounds,
    mixer: Mixer,
    block: Vec<f32>,
    /// The next timeline sample to encode.
    at: i64,
}

impl SoundTrack {
    fn new(host: Arc<dyn Host>, score: Arc<Score>) -> Result<Self> {
        let format = Format::new("audio/mp4a-latm")?;
        format.set(c"aac-profile", AAC_LC);
        format.set(c"sample-rate", SAMPLE_RATE as i32);
        format.set(c"channel-count", 2);
        format.set(c"bitrate", AUDIO_BITRATE as i32);
        let codec = Codec::encoder(&format, None)?;
        codec.start()?;
        let sounds = Sounds::new(host, score);
        let track = Track { packets: Some(0), ..Track::new(codec, 1) };
        Ok(Self { track, sounds, mixer: Mixer::default(), block: Vec::new(), at: 0 })
    }

    /// Encodes up to timeline sample `to`, and marks the end when that is `end`.
    fn fill(&mut self, film: &mut Film, to: i64, end: i64) -> Result<()> {
        while self.at < to {
            let Self { track, sounds, mixer, block, at } = self;
            track.codec.input(5_000, |buffer| {
                let count = ((to - *at) as usize).min(buffer.len() / 4);
                block.resize(count * 2, 0.0);
                let score = sounds.score();
                mixer.render(&score.segments, *at, block, sounds);
                for (out, sample) in buffer.chunks_exact_mut(2).zip(block.iter()) {
                    out.copy_from_slice(&((sample * 32_767.0).round() as i16).to_ne_bytes());
                }
                let us = *at * 1_000_000 / SAMPLE_RATE;
                *at += count as i64;
                (count * 4, us, if *at == end { END_OF_STREAM } else { 0 })
            })?;
            track.drain(film, 0)?;
        }
        Ok(())
    }
}

/// An encoder and its place in the file.
struct Track {
    codec: Codec,
    slot: usize,
    ended: bool,
    /// Counts the packets of a sound track. Encoders stamp them by the buffers they came in with,
    /// which leaves gaps, so their number tells the time instead.
    packets: Option<i64>,
}

impl Track {
    fn new(codec: Codec, slot: usize) -> Self {
        Self { codec, slot, ended: false, packets: None }
    }

    /// Writes what the encoder has finished. Returns whether there was anything.
    fn drain(&mut self, film: &mut Film, wait_us: i64) -> Result<bool> {
        let mut any = false;
        while !self.ended {
            match self.codec.output(wait_us)? {
                Output::Later => break,
                Output::Format => film.describe(self.slot, self.codec.output_format()?)?,
                Output::Buffer(index, mut info) => {
                    // Headers are part of the format already.
                    let mut wanted = info.size > 0 && info.flags & CODEC_CONFIG == 0;
                    if let Some(count) = self.packets.as_mut().filter(|_| wanted) {
                        let time = sound_packet_time(*count);
                        *count += 1;
                        wanted = time.is_some();
                        info.presentationTimeUs = time.unwrap_or(0);
                    }
                    if wanted {
                        film.write(self.slot, self.codec.bytes(index, &info)?, &info)?;
                    }
                    self.ended = info.flags & END_OF_STREAM != 0;
                    self.codec.release(index, false)?;
                }
            }
            any = true;
        }
        Ok(any)
    }

    fn finish(&mut self, film: &mut Film) -> Result<()> {
        let mut quiet = 0;
        while !self.ended {
            quiet = if self.drain(film, 10_000)? { 0 } else { quiet + 1 };
            if quiet > 1_000 {
                return Err(Error::new("the encoder does not finish"));
            }
        }
        Ok(())
    }
}

/// The MP4 file. Holds samples back until every track is described, as the file needs that first.
struct Film {
    muxer: NonNull<ndk::AMediaMuxer>,
    tracks: Vec<Option<usize>>,
    waiting: Vec<(usize, Vec<u8>, BufferInfo)>,
    started: bool,
    _file: OwnedFd,
}

impl Film {
    fn new(file: OwnedFd, tracks: usize) -> Result<Self> {
        let format = ndk::OutputFormat::AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4;
        let muxer = NonNull::new(unsafe { ndk::AMediaMuxer_new(file.as_raw_fd(), format) })
            .ok_or(Error::new("the file cannot be written"))?;
        Ok(Self { muxer, tracks: vec![None; tracks], waiting: Vec::new(), started: false, _file: file })
    }

    fn describe(&mut self, slot: usize, format: Format) -> Result<()> {
        if self.tracks[slot].is_some() {
            return Ok(());
        }
        let index = unsafe { ndk::AMediaMuxer_addTrack(self.muxer.as_ptr(), format.as_ptr()) };
        self.tracks[slot] = Some(usize::try_from(index).map_err(|_| Error(format!("track: {index}")))?);
        if self.tracks.iter().all(Option::is_some) {
            check("write", unsafe { ndk::AMediaMuxer_start(self.muxer.as_ptr()) })?;
            self.started = true;
            for (slot, data, info) in std::mem::take(&mut self.waiting) {
                self.write(slot, &data, &info)?;
            }
        }
        Ok(())
    }

    fn write(&mut self, slot: usize, data: &[u8], info: &BufferInfo) -> Result<()> {
        let info = BufferInfo { offset: 0, size: data.len() as i32, ..*info };
        let Some(track) = self.tracks[slot].filter(|_| self.started) else {
            self.waiting.push((slot, data.to_vec(), info));
            return Ok(());
        };
        check("write", unsafe {
            ndk::AMediaMuxer_writeSampleData(self.muxer.as_ptr(), track, data.as_ptr(), &info)
        })
    }

    fn close(&mut self) -> Result<()> {
        self.started = false;
        check("finish", unsafe { ndk::AMediaMuxer_stop(self.muxer.as_ptr()) })
    }
}

impl Drop for Film {
    fn drop(&mut self) {
        unsafe { ndk::AMediaMuxer_delete(self.muxer.as_ptr()) };
    }
}
