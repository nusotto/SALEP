//! Plays the mix. The speaker's own clock is the clock of the whole preview.

use std::ffi::c_void;
use std::ptr::null_mut;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, PoisonError};
use std::thread::{park_timeout, JoinHandle, Thread};
use std::time::{Duration, Instant};

use ndk_sys as ndk;
use salep_core::mix::Mixer;
use salep_core::time::SAMPLE_RATE;

use super::sound::{Score, Sounds};
use super::sys::log;
use crate::clock::{possible, samples, Clock};
use crate::loss::Losses;
use crate::ring::Ring;
use crate::threads::{start, Task};

/// Stereo samples mixed at a time.
const BLOCK: usize = 1024;
/// Mixed ahead; an edit is heard after this long at the latest.
const AHEAD: usize = 12 * BLOCK;
/// Mixed before the speaker starts.
const HEAD_START: usize = 4 * BLOCK;

static LOSSES: Losses = Losses::new();

struct Shared {
    ring: Ring,
    running: AtomicBool,
    /// Samples of silence played because the mixer was late.
    gaps: AtomicI64,
    score: Mutex<Option<Arc<Score>>>,
}

/// One stretch of playing, from start to stop.
pub struct Speaker {
    /// Its number among [`LOSSES`].
    number: usize,
    stream: *mut ndk::AAudioStream,
    shared: Arc<Shared>,
    mixer: Option<JoinHandle<Sounds>>,
    clock: Clock,
    /// When it was asked to start, so that it cannot have played for longer.
    asked: Instant,
    /// When it was open, which may have taken a while.
    since: Instant,
    /// Counts by the system clock, as there is no speaker that would.
    silent: bool,
    /// It has reported something that cannot be.
    doubted: bool,
}

impl Speaker {
    /// Starts at timeline sample `from`.
    pub fn start(sounds: Sounds, from: i64, silent: bool) -> Self {
        let shared = Arc::new(Shared {
            ring: Ring::new(AHEAD * 2),
            running: AtomicBool::new(true),
            gaps: AtomicI64::new(0),
            score: Mutex::new(None),
        });
        let mixer = start(Task::Sound, {
            let shared = shared.clone();
            let starter = std::thread::current();
            move || mix(&shared, sounds, from, &starter)
        });
        let wait = Instant::now();
        while shared.ring.len() < HEAD_START * 2 && wait.elapsed() < Duration::from_secs(2) {
            park_timeout(Duration::from_millis(20));
        }
        let number = LOSSES.join();
        let asked = Instant::now();
        let stream = if silent { null_mut() } else { open(&shared, number) };
        Self {
            number,
            silent: stream.is_null(),
            stream,
            shared,
            mixer: Some(mixer),
            clock: Clock::new(from),
            asked,
            since: Instant::now(),
            doubted: false,
        }
    }

    /// The timeline sample that is being heard now. Never goes back.
    pub fn position(&mut self) -> i64 {
        if self.silent {
            let since = self.since.elapsed();
            return self.clock.advance(Some(samples(since)), 0, since);
        }
        let (mut frame, mut at) = (0, 0);
        let clock = ndk::CLOCK_MONOTONIC as _;
        let known = unsafe { ndk::AAudioStream_getTimestamp(self.stream, clock, &mut frame, &mut at) };
        let age = i128::from(now_ns()) - i128::from(at);
        let played =
            (known == ndk::AAUDIO_OK).then(|| frame + (age * i128::from(SAMPLE_RATE) / 1_000_000_000) as i64);
        let since = self.asked.elapsed();
        if !self.doubted && played.is_some_and(|n| !possible(n, since)) {
            self.doubted = true;
            log(&format!("the speaker says {frame} samples, {age} ns ago, but was asked only {since:?} ago"));
        }
        self.clock.advance(played, self.shared.gaps.load(Ordering::Relaxed), since)
    }

    /// Whether the clock has stopped although playing goes on.
    pub fn lost(&self) -> bool {
        LOSSES.lost(self.number) || self.never_ran()
    }

    pub fn never_ran(&self) -> bool {
        !self.silent && self.clock.never_ran(self.since.elapsed())
    }

    pub fn set_score(&self, score: Arc<Score>) {
        *self.shared.score.lock().unwrap_or_else(PoisonError::into_inner) = Some(score);
    }

    /// Falls silent and hands the open files back for next time.
    pub fn stop(mut self) -> Option<Sounds> {
        self.close();
        self.mixer.take().and_then(|mixer| mixer.join().ok())
    }

    fn close(&mut self) {
        self.shared.running.store(false, Ordering::Relaxed);
        if let Some(mixer) = &self.mixer {
            mixer.thread().unpark();
        }
        if !self.stream.is_null() {
            unsafe {
                ndk::AAudioStream_requestStop(self.stream);
                // No sound is asked for after this. A loss may still be reported.
                ndk::AAudioStream_close(self.stream);
            }
            self.stream = null_mut();
        }
    }
}

impl Drop for Speaker {
    fn drop(&mut self) {
        self.close();
    }
}

fn mix(shared: &Shared, mut sounds: Sounds, from: i64, starter: &Thread) -> Sounds {
    let mut mixer = Mixer::default();
    let mut block = [0.0; BLOCK * 2];
    let mut at = from;
    while shared.running.load(Ordering::Relaxed) {
        if shared.ring.free() < block.len() {
            park_timeout(Duration::from_millis(5));
            continue;
        }
        if let Some(score) = shared.score.lock().unwrap_or_else(PoisonError::into_inner).take() {
            sounds.set_score(score);
        }
        let score = sounds.score();
        mixer.render(&score.segments, at, &mut block, &mut sounds);
        shared.ring.write(&block);
        at += BLOCK as i64;
        starter.unpark();
        sounds.look_ahead(at);
    }
    sounds
}

fn open(shared: &Arc<Shared>, number: usize) -> *mut ndk::AAudioStream {
    let (mut builder, mut stream) = (null_mut(), null_mut());
    unsafe {
        if ndk::AAudio_createStreamBuilder(&mut builder) != ndk::AAUDIO_OK {
            return null_mut();
        }
        // Lives as long as the stream, which `Speaker` closes before letting go of it.
        let context = Arc::as_ptr(shared) as *mut c_void;
        ndk::AAudioStreamBuilder_setFormat(builder, ndk::AAUDIO_FORMAT_PCM_FLOAT as _);
        ndk::AAudioStreamBuilder_setChannelCount(builder, 2);
        ndk::AAudioStreamBuilder_setSampleRate(builder, SAMPLE_RATE as i32);
        ndk::AAudioStreamBuilder_setUsage(builder, ndk::AAUDIO_USAGE_MEDIA as _);
        ndk::AAudioStreamBuilder_setDataCallback(builder, Some(fill), context);
        ndk::AAudioStreamBuilder_setErrorCallback(builder, Some(failed), number as *mut c_void);
        let opened = ndk::AAudioStreamBuilder_openStream(builder, &mut stream);
        ndk::AAudioStreamBuilder_delete(builder);
        if opened != ndk::AAUDIO_OK {
            log(&format!("no speaker: {opened}"));
            return null_mut();
        }
        let started = ndk::AAudioStream_requestStart(stream);
        if started != ndk::AAUDIO_OK {
            log(&format!("the speaker does not start: {started}"));
            ndk::AAudioStream_close(stream);
            return null_mut();
        }
    }
    stream
}

unsafe extern "C" fn fill(
    _: *mut ndk::AAudioStream,
    context: *mut c_void,
    data: *mut c_void,
    count: i32,
) -> ndk::aaudio_data_callback_result_t {
    let shared = &*(context as *const Shared);
    let out = std::slice::from_raw_parts_mut(data.cast::<f32>(), count.max(0) as usize * 2);
    let got = shared.ring.read(out);
    out[got..].fill(0.0);
    shared.gaps.fetch_add(((out.len() - got) / 2) as i64, Ordering::Relaxed);
    ndk::AAUDIO_CALLBACK_RESULT_CONTINUE as _
}

/// `number` is no address, see [`Losses`].
unsafe extern "C" fn failed(_: *mut ndk::AAudioStream, number: *mut c_void, _: ndk::aaudio_result_t) {
    LOSSES.report(number as usize);
}

fn now_ns() -> i64 {
    let mut now = libc::timespec { tv_sec: 0, tv_nsec: 0 };
    unsafe { libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut now) };
    now.tv_sec * 1_000_000_000 + now.tv_nsec
}
