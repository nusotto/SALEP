//! How playing goes, for the screen to follow.
//!
//! The engine gets to what it is asked only after a while: it may be drawing, and a speaker takes
//! its time to open. Until then what was asked counts, or the screen would take that while for a
//! stop and no longer follow.

use std::sync::atomic::{AtomicBool, AtomicI64, AtomicUsize, Ordering};

#[derive(Default)]
pub struct State {
    /// Where the engine is.
    frame: AtomicI64,
    playing: AtomicBool,
    /// What it was asked last.
    asked_frame: AtomicI64,
    asked_playing: AtomicBool,
    /// How many things asked for it has not done yet.
    open: AtomicUsize,
}

/// For the screen, which asks. All from one thread.
impl State {
    pub fn frame(&self) -> i64 {
        if self.waiting() { &self.asked_frame } else { &self.frame }.load(Ordering::Relaxed)
    }

    pub fn playing(&self) -> bool {
        if self.waiting() { &self.asked_playing } else { &self.playing }.load(Ordering::Acquire)
    }

    /// To be called before the engine is told, as it may answer at once.
    pub fn ask_seek(&self, frame: i64) {
        self.ask(frame, false);
    }

    /// To be called before the engine is told, as it may answer at once.
    pub fn ask_play(&self) {
        self.ask(self.frame(), true);
    }

    /// There is no engine to ask.
    pub fn give_up(&self) {
        self.playing.store(false, Ordering::Relaxed);
        self.open.store(0, Ordering::Relaxed);
    }

    fn ask(&self, frame: i64, playing: bool) {
        self.asked_frame.store(frame, Ordering::Relaxed);
        self.asked_playing.store(playing, Ordering::Relaxed);
        self.open.fetch_add(1, Ordering::Relaxed);
    }

    fn waiting(&self) -> bool {
        self.open.load(Ordering::Acquire) > 0
    }
}

/// For the engine.
impl State {
    pub fn go_to(&self, frame: i64) {
        self.frame.store(frame, Ordering::Relaxed);
    }

    /// Comes after [`State::go_to`]: whoever sees that playing is over may rely on the place.
    pub fn set_playing(&self, playing: bool) {
        self.playing.store(playing, Ordering::Release);
    }

    /// One more of the things asked for is done, and the state tells how it went.
    pub fn done(&self) {
        self.open.fetch_sub(1, Ordering::Release);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// At frame `at` and not playing.
    fn resting(at: i64) -> State {
        let state = State::default();
        state.go_to(at);
        state
    }

    fn seen(state: &State) -> (bool, i64) {
        (state.playing(), state.frame())
    }

    #[test]
    fn playing_again_from_the_end_is_no_stop() {
        let state = resting(180);
        state.ask_seek(0);
        assert_eq!(seen(&state), (false, 0));
        state.ask_play();
        assert_eq!(seen(&state), (true, 0));
        // The engine gets to the first.
        state.set_playing(false);
        assert_eq!(seen(&state), (true, 0));
        state.go_to(0);
        state.done();
        // The speaker is opening.
        assert_eq!(seen(&state), (true, 0));
        state.set_playing(true);
        state.done();
        assert_eq!(seen(&state), (true, 0));
        state.go_to(1);
        assert_eq!(seen(&state), (true, 1));
    }

    #[test]
    fn a_late_picture_does_not_bring_the_old_place_back() {
        let state = resting(7);
        state.set_playing(true);
        state.ask_seek(100);
        // It was still drawing.
        state.go_to(8);
        assert_eq!(seen(&state), (false, 100));
    }

    #[test]
    fn the_engine_has_the_last_word() {
        let state = resting(3);
        // It may not be able to play now.
        state.ask_play();
        state.set_playing(false);
        state.done();
        assert_eq!(seen(&state), (false, 3));
        // Or pause as soon as it has begun.
        state.ask_play();
        state.set_playing(true);
        state.done();
        state.go_to(4);
        state.set_playing(false);
        assert_eq!(seen(&state), (false, 4));
    }

    #[test]
    fn without_an_engine_nothing_plays() {
        let state = State::default();
        state.ask_seek(5);
        state.ask_play();
        state.give_up();
        assert!(!state.playing());
    }
}
