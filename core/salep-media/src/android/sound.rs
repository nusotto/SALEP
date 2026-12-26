//! Sound files as 48 kHz stereo, to the sample.

use std::os::fd::OwnedFd;
use std::ptr::null_mut;
use std::sync::Arc;

use salep_core::mix::SoundSource;
use salep_core::model::Project;
use salep_core::peaks;
use salep_core::plan::{segments, starting, Segment};
use salep_core::resample::Resampler;
use salep_core::time::SAMPLE_RATE;

use super::background::{in_background, received, Loading, LEAVING};
use super::sys::{log, Codec, Extractor, Feed};
use crate::stale::spare;
use crate::{Error, Host, Result};

/// Decoders need a run-up before their output is right.
const RUN_UP_US: i64 = 100_000;
/// Up to this far ahead it is quicker to decode on than to seek.
const SKIP: i64 = SAMPLE_RATE / 2;
const MAX_READERS: usize = 12;
/// How long before it is heard a sound gets ready, in samples. Unlike that of a picture its decoder
/// takes little room, so there is time enough for a slow device and for several at once.
const LOOK_AHEAD: i64 = 2 * SAMPLE_RATE;

struct Reader {
    feed: Feed,
    /// How much later than it should be, in samples, the file says its sound is.
    late: i64,
    /// Made from the first output, as only the decoder knows its real rate and channels.
    resampler: Option<Resampler>,
    /// Decoded and not yet used stereo samples.
    ready: Vec<f32>,
    used: usize,
    /// Source position of the next sample, unknown right after a seek.
    at: Option<i64>,
    ended: bool,
}

impl Reader {
    fn open(file: OwnedFd) -> Result<Self> {
        let extractor = Extractor::open(file)?;
        let format = extractor.select("audio/")?;
        const PCM_16: i32 = 2;
        format.set(c"pcm-encoding", PCM_16);
        // Encoders begin with some samples of run-up. MP4 files give them times before zero, so
        // they are passed over like anything else that is too early. MP3 files start counting with
        // them. The system would cut them out without correcting the times of what is left.
        let positive = |key| format.int(key).map_or(0, |v| i64::from(v.max(0)));
        let (run_up, rate) = (positive(c"encoder-delay"), positive(c"sample-rate").max(1));
        let late = if extractor.time() < 0 { 0 } else { run_up * SAMPLE_RATE / rate };
        format.set(c"encoder-delay", 0);
        format.set(c"encoder-padding", 0);
        let codec = Codec::decoder(&format, null_mut())?;
        let feed = Feed::new(extractor, codec);
        Ok(Self { feed, late, resampler: None, ready: Vec::new(), used: 0, at: None, ended: false })
    }

    /// Fills `out` from source sample `from`; beyond the end of the file there is silence.
    fn read(&mut self, from: i64, out: &mut [f32]) -> Result<()> {
        self.go_to(from)?;
        let mut filled = 0;
        while filled < out.len() {
            let wanted = from + (filled / 2) as i64;
            if !self.find(wanted)? {
                break;
            }
            let (room, late) = (out.len() - filled, self.at.map_or(0, |at| at - wanted));
            if late > 0 {
                // The file starts later than its own clock says.
                filled += (late as usize * 2).min(room);
            } else {
                let count = room.min(self.ready.len() - self.used);
                out[filled..filled + count].copy_from_slice(&self.ready[self.used..self.used + count]);
                filled += count;
                self.advance((count / 2) as i64);
            }
        }
        Ok(())
    }

    /// Decodes what is needed to begin at source sample `from`, but takes nothing yet.
    fn prime(&mut self, from: i64) -> Result<()> {
        self.go_to(from)?;
        self.find(from).map(|_| ())
    }

    fn go_to(&mut self, from: i64) -> Result<()> {
        if self.at.is_some_and(|at| (at..=at + SKIP).contains(&from)) {
            return Ok(());
        }
        self.seek(from)
    }

    /// Decodes until there is something from source sample `wanted` on, and passes over what comes
    /// before it. Returns whether there is anything.
    fn find(&mut self, wanted: i64) -> Result<bool> {
        loop {
            let available = ((self.ready.len() - self.used) / 2) as i64;
            let early = (wanted - self.at.unwrap_or(0)).max(0);
            self.advance(early.min(available));
            if early < available {
                return Ok(true);
            }
            if !self.decode()? {
                return Ok(false);
            }
        }
    }

    fn advance(&mut self, samples: i64) {
        self.used += samples as usize * 2;
        self.at = self.at.map(|at| at + samples);
    }

    fn seek(&mut self, to: i64) -> Result<()> {
        self.feed.seek((to + self.late) * 1_000_000 / SAMPLE_RATE - RUN_UP_US)?;
        if let Some(resampler) = &mut self.resampler {
            resampler.reset();
        }
        self.ready.clear();
        (self.used, self.at, self.ended) = (0, None, false);
        Ok(())
    }

    /// Decodes a little more. Returns whether anything can still come.
    fn decode(&mut self) -> Result<bool> {
        if self.ended {
            return Ok(false);
        }
        self.ready.clear();
        self.used = 0;
        let Some((index, info)) = self.feed.next()? else {
            self.ended = true;
            if let Some(resampler) = &mut self.resampler {
                resampler.finish(&mut self.ready);
            }
            return Ok(!self.ready.is_empty());
        };
        if self.at.is_none() {
            let time = (info.presentationTimeUs * SAMPLE_RATE + 500_000).div_euclid(1_000_000);
            self.at = Some(time - self.late);
        }
        let codec = &self.feed.codec;
        let resampler = match &mut self.resampler {
            Some(resampler) => resampler,
            none => {
                let format = codec.output_format()?;
                let positive =
                    |key| format.int(key).filter(|v| *v > 0).ok_or(Error::new("unknown sound format"));
                none.insert(Resampler::new(
                    positive(c"sample-rate")? as u32,
                    positive(c"channel-count")? as usize,
                ))
            }
        };
        let bytes = codec.bytes(index, &info)?;
        // Decoders align their buffers for the samples in them.
        let (_, samples, _) = unsafe { bytes.align_to::<i16>() };
        resampler.push(samples, &mut self.ready);
        codec.release(index, false)?;
        Ok(true)
    }
}

/// How loud a file is in `steps` steps of [`peaks::STEP`] samples from step `from` on.
pub fn loudness(file: OwnedFd, from: i64, steps: usize) -> Result<Vec<u8>> {
    let mut samples = vec![0.0; steps * peaks::STEP as usize * 2];
    Reader::open(file)?.read(from * peaks::STEP, &mut samples)?;
    Ok(peaks::peaks(&samples))
}

/// What a project sounds like, and where its files are.
pub struct Score {
    pub segments: Vec<Segment>,
    uris: Vec<(u32, String)>,
}

impl Score {
    pub fn new(p: &Project) -> Self {
        Self { segments: segments(p), uris: p.assets.iter().map(|a| (a.id, a.uri.clone())).collect() }
    }
}

/// An open sound file, or one that is being opened.
enum Source {
    /// On its way in the background to where a sound sets in.
    Coming(Loading<Reader>),
    Ready(Reader),
    /// The file cannot be read.
    Silent,
}

impl Source {
    /// Gets a reader and sends it to source sample `from`.
    fn coming(get: impl FnOnce() -> Result<Reader> + Send + 'static, from: i64) -> Self {
        Self::Coming(in_background(move || {
            let mut reader = get()?;
            reader.prime(from)?;
            Ok(reader)
        }))
    }
}

struct Slot {
    asset: u32,
    clip: u32,
    source: Source,
    /// Which source sample it was sent to, if nobody has heard it since.
    sent: Option<i64>,
    used: u64,
}

impl Drop for Slot {
    fn drop(&mut self) {
        let source = std::mem::replace(&mut self.source, Source::Silent);
        LEAVING.run(move || {
            if let Source::Coming(reader) = source {
                // It has to come before it can go.
                drop(reader.recv());
            }
        });
    }
}

/// The open sound files of a project.
pub struct Sounds {
    host: Arc<dyn Host>,
    score: Arc<Score>,
    slots: Vec<Slot>,
    now: u64,
    /// What went wrong with a clip that should be heard.
    trouble: Option<Error>,
}

impl Sounds {
    pub fn new(host: Arc<dyn Host>, score: Arc<Score>) -> Self {
        Self { host, score, slots: Vec::new(), now: 0, trouble: None }
    }

    pub fn score(&self) -> Arc<Score> {
        self.score.clone()
    }

    /// Why a clip was left out since the last question.
    pub fn trouble(&mut self) -> Option<Error> {
        self.trouble.take()
    }

    pub fn set_score(&mut self, score: Arc<Score>) {
        let used = |s: &Slot| score.segments.iter().any(|g| g.asset == s.asset);
        self.slots.retain(|s| !matches!(s.source, Source::Silent) && used(s));
        self.score = score;
    }

    /// From here on the clip is silent.
    fn fail(&mut self, i: usize, e: Error) {
        let slot = &mut self.slots[i];
        slot.source = Source::Silent;
        log(&format!("sound of clip {}: {e}", slot.clip));
        self.trouble = Some(e);
    }

    /// Gets the files ready whose sounds set in soon after timeline sample `at`. Opening one may take
    /// longer than what has been mixed ahead lasts.
    pub fn look_ahead(&mut self, at: i64) {
        let score = self.score.clone();
        // One that ends right here may still go on in the next clip.
        let needed: Vec<u32> = score
            .segments
            .iter()
            .filter(|g| g.start <= at + LOOK_AHEAD && at <= g.end())
            .map(|g| g.clip)
            .collect();
        for segment in starting(&score.segments, at, LOOK_AHEAD) {
            self.send(segment, segment.first_read(), &needed);
        }
    }

    /// Sends a reader to where a sound sets in: that of the clip itself, one of the same file that is
    /// not `needed`, or another if there is room.
    fn send(&mut self, segment: &Segment, from: i64, needed: &[u32]) {
        let &Segment { asset, clip, .. } = segment;
        let kept = |(i, s): (usize, &Slot)| (i, s.used, needed.contains(&s.clip));
        let own = self.slots.iter().position(|s| s.asset == asset && s.clip == clip);
        let of_file = self.slots.iter().enumerate().filter(|(_, s)| s.asset == asset);
        let Some(i) = own.or_else(|| spare(of_file.map(kept), 1)) else {
            if let Some(i) = spare(self.slots.iter().enumerate().map(kept), MAX_READERS) {
                self.slots.swap_remove(i);
            }
            if self.slots.len() < MAX_READERS {
                self.open(segment, from);
            }
            return;
        };
        let slot = &mut self.slots[i];
        slot.used = self.now;
        if (slot.clip, slot.sent) == (clip, Some(from)) {
            return;
        }
        (slot.clip, slot.sent) = (clip, Some(from));
        slot.source = match std::mem::replace(&mut slot.source, Source::Silent) {
            Source::Coming(reader) => Source::coming(move || received(&reader), from),
            Source::Ready(reader) => Source::coming(move || Ok(reader), from),
            Source::Silent => Source::Silent,
        };
    }

    fn open(&mut self, segment: &Segment, from: i64) {
        let uri = self.score.uris.iter().find(|(id, _)| *id == segment.asset).map(|(_, uri)| uri.clone());
        let host = self.host.clone();
        let open = move || {
            let file = uri.and_then(|uri| host.open(&uri)).ok_or(Error::new("the file cannot be opened"))?;
            Reader::open(file)
        };
        let (asset, clip, source) = (segment.asset, segment.clip, Source::coming(open, from));
        self.slots.push(Slot { asset, clip, source, sent: Some(from), used: self.now });
    }

    fn slot(&mut self, segment: &Segment, from: i64) -> usize {
        let of_file = |s: &Slot| s.asset == segment.asset;
        let continues = |s: &Slot| matches!(&s.source, Source::Ready(r) if r.at == Some(from));
        let found = self
            .slots
            .iter()
            .position(|s| of_file(s) && continues(s))
            .or_else(|| self.slots.iter().position(|s| of_file(s) && s.clip == segment.clip));
        found.unwrap_or_else(|| {
            if self.slots.len() >= MAX_READERS {
                if let Some(i) = (0..self.slots.len()).min_by_key(|i| self.slots[*i].used) {
                    self.slots.swap_remove(i);
                }
            }
            self.open(segment, from);
            self.slots.len() - 1
        })
    }
}

impl SoundSource for Sounds {
    fn read(&mut self, segment: &Segment, from: i64, out: &mut [f32]) {
        let i = self.slot(segment, from);
        self.now += 1;
        let slot = &mut self.slots[i];
        (slot.clip, slot.used, slot.sent) = (segment.clip, self.now, None);
        if let Source::Coming(reader) = &slot.source {
            match received(reader) {
                Ok(reader) => slot.source = Source::Ready(reader),
                Err(e) => return self.fail(i, e),
            }
        }
        if let Source::Ready(reader) = &mut slot.source {
            if let Err(e) = reader.read(from, out) {
                self.fail(i, e);
            }
        }
    }
}
