//! The preview: one thread that owns the GPU and follows the speaker.

use std::cell::Cell;
use std::sync::mpsc::{channel, sync_channel, Receiver, RecvTimeoutError, Sender, SyncSender};
use std::sync::Arc;
use std::time::{Duration, Instant};

use salep_core::model::Project;
use salep_core::time::SAMPLE_RATE;

use super::background::LEAVING;
use super::scene::Scene;
use super::sound::{Score, Sounds};
use super::speaker::Speaker;
use super::sys::log;
use super::window::Window;
use crate::egl::Screen;
use crate::slow::Slow;
use crate::state::State;
use crate::threads::{start, Task};
use crate::Host;

enum Message {
    Project(Arc<Project>),
    Open(Window, (u32, u32)),
    /// The answer tells that the window is no longer in use. The rest takes its time.
    Close(SyncSender<()>),
    Seek(i64),
    Play,
    Pause,
    /// Leaves the decoders to somebody else. The answer tells that they are free.
    Rest(SyncSender<()>),
    Wake,
    /// Answers like `Close`.
    Quit(SyncSender<()>),
}

pub struct Preview {
    messages: Sender<Message>,
    state: Arc<State>,
}

impl Preview {
    pub fn new(host: Arc<dyn Host>) -> Self {
        let (messages, inbox) = channel();
        let state = Arc::new(State::default());
        start(Task::Picture, {
            let state = state.clone();
            move || match Scene::for_screen(host.clone()) {
                Ok(scene) => Engine::new(host, scene, state).run(&inbox),
                Err(e) => log(&format!("no preview: {e}")),
            }
        });
        Self { messages, state }
    }

    pub fn frame(&self) -> i64 {
        self.state.frame()
    }

    pub fn playing(&self) -> bool {
        self.state.playing()
    }

    pub fn set_project(&self, project: Project) {
        self.send(Message::Project(Arc::new(project)));
    }

    /// Without a window it returns once the previous one is no longer in use.
    pub fn set_window(&self, window: Option<(Window, (u32, u32))>) {
        match window {
            Some((window, size)) => self.send(Message::Open(window, size)),
            None => self.ask(Message::Close),
        }
    }

    pub fn seek(&self, frame: i64) {
        self.state.ask_seek(frame);
        self.send(Message::Seek(frame));
    }

    pub fn play(&self) {
        self.state.ask_play();
        self.send(Message::Play);
    }

    pub fn pause(&self) {
        self.send(Message::Pause);
    }

    /// Returns once the decoders are free, when `on`.
    pub fn rest(&self, on: bool) {
        if on {
            self.ask(Message::Rest);
        } else {
            self.send(Message::Wake);
        }
    }

    fn send(&self, message: Message) {
        if self.messages.send(message).is_err() {
            // Without graphics there is no thread to listen, and nothing to show either.
            self.state.give_up();
        }
    }

    fn ask(&self, message: impl FnOnce(SyncSender<()>) -> Message) {
        let (done, answer) = sync_channel(1);
        self.state.ask_answer();
        self.send(message(done));
        let _ = answer.recv();
    }
}

/// Returns once the window is no longer in use.
impl Drop for Preview {
    fn drop(&mut self) {
        self.ask(Message::Quit);
    }
}

struct Engine {
    host: Arc<dyn Host>,
    scene: Scene,
    state: Arc<State>,
    project: Option<Arc<Project>>,
    screen: Option<(Screen, (u32, u32), Window)>,
    speaker: Option<Speaker>,
    /// Open sound files, while the speaker does not have them.
    sounds: Option<Sounds>,
    /// There is no working speaker, so the system clock keeps time.
    silent: bool,
    frame: i64,
    /// Something changed that the frame number does not tell.
    stale: bool,
    resting: bool,
    slow: Slow,
}

impl Engine {
    fn new(host: Arc<dyn Host>, scene: Scene, state: Arc<State>) -> Self {
        Self {
            host,
            scene,
            state,
            project: None,
            screen: None,
            speaker: None,
            sounds: None,
            silent: false,
            frame: 0,
            stale: false,
            resting: false,
            slow: Slow::default(),
        }
    }

    fn run(mut self, inbox: &Receiver<Message>) {
        loop {
            let first = if self.speaker.is_some() {
                match inbox.recv_timeout(self.until_next_frame()) {
                    Ok(message) => Some(message),
                    Err(RecvTimeoutError::Timeout) => None,
                    Err(RecvTimeoutError::Disconnected) => return,
                }
            } else {
                match inbox.recv() {
                    Ok(message) => Some(message),
                    Err(_) => return,
                }
            };
            // Everything that piled up counts as one change, so that a fast finger is not
            // followed through every place it has been.
            for message in first.into_iter().chain(std::iter::from_fn(|| inbox.try_recv().ok())) {
                if !self.handle(message) {
                    return;
                }
            }
            self.follow_speaker();
            if self.stale {
                self.draw();
            }
        }
    }

    fn handle(&mut self, message: Message) -> bool {
        match message {
            Message::Project(project) => {
                let score = Arc::new(Score::new(&project));
                if let Some(speaker) = &self.speaker {
                    speaker.set_score(score);
                } else if let Some(sounds) = &mut self.sounds {
                    sounds.set_score(score);
                }
                self.scene.refresh(&project);
                self.project = Some(project);
                self.stale = true;
            }
            Message::Open(window, size) => {
                self.close_screen();
                match self.scene.open(&window) {
                    Ok(screen) => self.screen = Some((screen, size, window)),
                    Err(e) => log(&format!("window: {e}")),
                }
                self.stale = true;
            }
            Message::Close(done) => {
                self.close_screen();
                self.answer(&done);
                self.close_files();
            }
            Message::Seek(frame) => {
                self.stop();
                self.go_to(frame);
                self.state.done();
                self.stale = true;
            }
            Message::Play => {
                self.play();
                self.state.done();
            }
            Message::Pause => self.stop(),
            Message::Rest(done) => {
                self.resting = true;
                self.close_files();
                // If it takes longer, something is wrong with them.
                LEAVING.wait(Duration::from_secs(5));
                self.answer(&done);
            }
            Message::Wake => {
                self.resting = false;
                self.stale = true;
            }
            Message::Quit(done) => {
                self.close_screen();
                self.answer(&done);
                self.close_files();
                return false;
            }
        }
        true
    }

    fn answer(&self, done: &SyncSender<()>) {
        self.state.answered();
        let _ = done.send(());
    }

    fn close_screen(&mut self) {
        if let Some((screen, ..)) = self.screen.take() {
            self.scene.close(screen);
        }
    }

    /// Stops playing and gives back every decoder, see [`Scene::clear`].
    fn close_files(&mut self) {
        self.stop();
        self.scene.clear();
        self.sounds = None;
    }

    fn play(&mut self) {
        if let Some(project) = self.project.clone().filter(|_| !self.resting && self.speaker.is_none()) {
            let score = || Arc::new(Score::new(&project));
            let sounds = self.sounds.take().unwrap_or_else(|| Sounds::new(self.host.clone(), score()));
            let from = project.rate().frame_to_sample(self.frame);
            self.speaker = Some(Speaker::start(sounds, from, self.silent));
        }
        self.state.set_playing(self.speaker.is_some());
    }

    fn stop(&mut self) {
        self.close_speaker();
        self.state.set_playing(false);
    }

    fn close_speaker(&mut self) {
        if let Some(speaker) = self.speaker.take() {
            self.sounds = speaker.stop();
        }
    }

    fn go_to(&mut self, frame: i64) {
        self.frame = frame;
        self.state.go_to(frame);
    }

    fn follow_speaker(&mut self) {
        let (Some(speaker), Some(project)) = (&mut self.speaker, &self.project) else { return };
        let frame = project.rate().sample_to_frame_floor(speaker.position());
        let (lost, never_ran) = (speaker.lost(), speaker.never_ran());
        let end = project.duration_frames();
        if frame >= end {
            // The place first, see `State::set_playing`.
            self.go_to(end);
            self.stop();
            self.stale = true;
        } else if frame > self.frame {
            self.go_to(frame);
            self.stale = true;
        }
        if lost && self.speaker.is_some() {
            log("the speaker is gone, opening another");
            // A headset that was pulled out has a successor; a device that never ran has none.
            self.silent |= never_ran;
            // Opening takes a while, but for the screen playing goes on.
            self.close_speaker();
            self.play();
        }
    }

    fn until_next_frame(&mut self) -> Duration {
        let (Some(speaker), Some(project)) = (&mut self.speaker, &self.project) else {
            return Duration::ZERO;
        };
        let samples = project.rate().frame_to_sample(self.frame + 1) - speaker.position();
        Duration::from_micros((samples * 1_000_000 / SAMPLE_RATE).clamp(500, 20_000) as u64)
    }

    fn draw(&mut self) {
        self.stale = false;
        let (Some(project), Some((screen, size, _))) = (&self.project, &self.screen) else { return };
        if self.resting {
            return;
        }
        // At the very end the last picture stays.
        let frame = self.frame.clamp(0, (project.duration_frames() - 1).max(0));
        let (began, cut_short) = (Instant::now(), Cell::new(false));
        let go_on = || {
            cut_short.set(cut_short.get() || self.state.moved_on(began.elapsed()));
            !cut_short.get()
        };
        if self.scene.draw(project, frame, *size, &go_on) {
            if let Err(e) = self.scene.show(screen, None) {
                log(&format!("show: {e}"));
            }
        }
        // Whatever comes in between, this picture is still to be finished if the place stays.
        self.stale = cut_short.get();
        let took = began.elapsed();
        if self.slow.worth_telling(took, Instant::now()) {
            let playing = if self.speaker.is_some() { " while playing" } else { "" };
            let unfinished = if self.stale { ", and it is not finished" } else { "" };
            log(&format!("frame {frame} took {} ms{playing}{unfinished}", took.as_millis()));
        }
        if !self.stale {
            self.scene.look_ahead(project, frame, self.speaker.is_some());
        }
    }
}
