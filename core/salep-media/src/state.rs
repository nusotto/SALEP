//! How playing goes, for the screen to follow.
//!
//! The engine gets to what it is asked only after a while: it may be drawing, and a speaker takes
//! its time to open. Until then what was asked counts, or the screen would take that while for a
//! stop and no longer follow.

use std::sync::atomic::{AtomicBool, AtomicI64, AtomicUsize, Ordering};
use std::time::Duration;

/// How long a picture is looked for before another place counts more. Even a finger that never
/// rests sees where it is that often, and the search gets on in between.
const PATIENCE: Duration = Duration::from_millis(80);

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
    /// How many of those who asked for something stand still until it is done.
    held_up: AtomicUsize,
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

    /// To be called before the engine is told something that the caller waits for.
    pub fn ask_answer(&self) {
        self.held_up.fetch_add(1, Ordering::Relaxed);
    }

    /// There is no engine to ask.
    pub fn give_up(&self) {
        self.playing.store(false, Ordering::Relaxed);
        self.open.store(0, Ordering::Relaxed);
        self.held_up.store(0, Ordering::Relaxed);
    }

    fn ask(&self, frame: i64, playing: bool) {
        self.asked_frame.store(frame, Ordering::Relaxed);
        self.asked_playing.store(playing, Ordering::Relaxed);
        self.open.fetch_add(1, Ordering::Release);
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

    /// Whether something else counts more by now than a picture that has taken so long already.
    /// Playing does not, as it starts with that picture.
    pub fn moved_on(&self, so_far: Duration) -> bool {
        let elsewhere = || {
            self.waiting() && self.asked_frame.load(Ordering::Relaxed) != self.frame.load(Ordering::Relaxed)
        };
        self.held_up.load(Ordering::Relaxed) > 0 || (so_far >= PATIENCE && elsewhere())
    }

    /// One of those who asked for an answer has it.
    pub fn answered(&self) {
        self.held_up.fetch_sub(1, Ordering::Relaxed);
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
    fn a_picture_has_a_moment_before_another_place_counts() {
        let ms = Duration::from_millis;
        let state = resting(3);
        assert!(!state.moved_on(ms(10_000)), "nobody wants anything else");
        state.ask_seek(4);
        assert!(!state.moved_on(ms(79)));
        assert!(state.moved_on(ms(80)));
        // Back again before the engine got to it.
        state.ask_seek(3);
        assert!(!state.moved_on(ms(80)));
        state.done();
        state.ask_seek(4);
        state.go_to(4);
        state.done();
        state.done();
        assert!(!state.moved_on(ms(80)));
    }

    #[test]
    fn playing_starts_with_the_picture_that_is_looked_for() {
        let state = resting(3);
        state.ask_play();
        assert!(!state.moved_on(Duration::from_secs(1)));
    }

    #[test]
    fn whoever_waits_for_an_answer_comes_first() {
        let state = resting(3);
        state.ask_answer();
        state.ask_answer();
        assert!(state.moved_on(Duration::ZERO));
        assert_eq!(seen(&state), (false, 3), "that is no other place to go to");
        state.answered();
        assert!(state.moved_on(Duration::ZERO));
        state.answered();
        assert!(!state.moved_on(Duration::ZERO));
    }

    #[test]
    fn without_an_engine_nothing_plays() {
        let state = State::default();
        state.ask_seek(5);
        state.ask_play();
        state.ask_answer();
        state.give_up();
        assert!(!state.playing());
        assert!(!state.moved_on(Duration::from_secs(1)));
    }
}
