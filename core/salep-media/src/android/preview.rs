//! The preview: one thread that owns the GPU and follows the speaker.

use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::mpsc::{channel, sync_channel, Receiver, RecvTimeoutError, Sender, SyncSender};
use std::sync::Arc;
use std::thread::JoinHandle;
use std::time::Duration;

use salep_core::model::Project;
use salep_core::time::SAMPLE_RATE;

use super::scene::Scene;
use super::sound::{Score, Sounds};
use super::speaker::Speaker;
use super::sys::log;
use super::window::Window;
use crate::egl::Screen;
use crate::Host;

enum Message {
    Project(Arc<Project>),
    /// The answer tells that the old window is no longer in use.
    Window(Option<(Window, (u32, u32))>, SyncSender<()>),
    Seek(i64),
    Play,
    Pause,
    /// Whether to leave the decoders to somebody else for a while.
    Rest(bool, SyncSender<()>),
    Quit,
}

#[derive(Default)]
struct State {
    frame: AtomicI64,
    playing: AtomicBool,
}

pub struct Preview {
    messages: Sender<Message>,
    state: Arc<State>,
    thread: Option<JoinHandle<()>>,
}

impl Preview {
    pub fn new(host: Arc<dyn Host>) -> Self {
        let (messages, inbox) = channel();
        let state = Arc::new(State::default());
        let thread = std::thread::spawn({
            let state = state.clone();
            move || match Scene::new(host.clone()) {
                Ok(scene) => Engine::new(host, scene, state).run(&inbox),
                Err(e) => log(&format!("no preview: {e}")),
            }
        });
        Self { messages, state, thread: Some(thread) }
    }

    pub fn frame(&self) -> i64 {
        self.state.frame.load(Ordering::Relaxed)
    }

    pub fn playing(&self) -> bool {
        self.state.playing.load(Ordering::Acquire)
    }

    pub fn set_project(&self, project: Project) {
        self.send(Message::Project(Arc::new(project)));
    }

    /// Returns once the previous window is no longer in use.
    pub fn set_window(&self, window: Option<(Window, (u32, u32))>) {
        self.ask(|done| Message::Window(window, done));
    }

    pub fn seek(&self, frame: i64) {
        self.send(Message::Seek(frame));
    }

    pub fn play(&self) {
        // Set before asking, or it could cover up an answer that came back at once.
        self.state.playing.store(true, Ordering::Relaxed);
        if self.messages.send(Message::Play).is_err() {
            // Without graphics there is no thread to listen, and nothing to play along with.
            self.state.playing.store(false, Ordering::Relaxed);
        }
    }

    pub fn pause(&self) {
        self.send(Message::Pause);
    }

    /// Returns once the decoders are free, when `on`.
    pub fn rest(&self, on: bool) {
        self.ask(|done| Message::Rest(on, done));
    }

    fn send(&self, message: Message) {
        // Without graphics there is no thread to listen, and nothing to show either.
        let _ = self.messages.send(message);
    }

    fn ask(&self, message: impl FnOnce(SyncSender<()>) -> Message) {
        let (done, answer) = sync_channel(1);
        self.send(message(done));
        let _ = answer.recv();
    }
}

impl Drop for Preview {
    fn drop(&mut self) {
        self.send(Message::Quit);
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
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
            Message::Window(window, done) => {
                if let Some((screen, ..)) = self.screen.take() {
                    self.scene.close(screen);
                }
                match window {
                    Some((window, size)) => match self.scene.open(&window) {
                        Ok(screen) => self.screen = Some((screen, size, window)),
                        Err(e) => log(&format!("window: {e}")),
                    },
                    None => {
                        self.stop();
                        self.scene.clear();
                        self.sounds = None;
                    }
                }
                self.stale = true;
                let _ = done.send(());
            }
            Message::Seek(frame) => {
                self.stop();
                self.go_to(frame);
                self.stale = true;
            }
            Message::Play => self.play(),
            Message::Pause => self.stop(),
            Message::Rest(on, done) => {
                self.resting = on;
                if on {
                    self.stop();
                    self.scene.clear();
                    self.sounds = None;
                }
                self.stale = true;
                let _ = done.send(());
            }
            Message::Quit => {
                self.stop();
                if let Some((screen, ..)) = self.screen.take() {
                    self.scene.close(screen);
                }
                return false;
            }
        }
        true
    }

    fn play(&mut self) {
        let Some(project) = self.project.clone().filter(|_| !self.resting && self.speaker.is_none()) else {
            self.state.playing.store(self.speaker.is_some(), Ordering::Relaxed);
            return;
        };
        let score = || Arc::new(Score::new(&project));
        let sounds = self.sounds.take().unwrap_or_else(|| Sounds::new(self.host.clone(), score()));
        let from = project.rate().frame_to_sample(self.frame);
        self.speaker = Some(Speaker::start(sounds, from, self.silent));
        self.state.playing.store(true, Ordering::Relaxed);
    }

    fn stop(&mut self) {
        if let Some(speaker) = self.speaker.take() {
            self.sounds = speaker.stop();
        }
        self.state.playing.store(false, Ordering::Release);
    }

    fn go_to(&mut self, frame: i64) {
        self.frame = frame;
        self.state.frame.store(frame, Ordering::Relaxed);
    }

    fn follow_speaker(&mut self) {
        let (Some(speaker), Some(project)) = (&mut self.speaker, &self.project) else { return };
        let frame = project.rate().sample_to_frame_floor(speaker.position());
        let (lost, never_ran) = (speaker.lost(), speaker.never_ran());
        let end = project.duration_frames();
        if frame >= end {
            // The place first: whoever sees that playing is over may rely on it.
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
            self.stop();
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
        self.scene.draw(project, frame, *size);
        if let Err(e) = self.scene.show(screen, None) {
            log(&format!("show: {e}"));
        }
        if self.speaker.is_some() {
            self.scene.look_ahead(project, frame);
        }
    }
}
