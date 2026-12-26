//! Who goes first when there are more threads to run than cores to run them, or fast cores.

use std::thread::{Builder, JoinHandle};

/// What a thread is for. The numbers are those that Android has for it.
#[derive(Clone, Copy)]
pub enum Task {
    /// A gap in the sound is heard at once.
    Sound = -16,
    /// Below what the screen itself needs.
    Picture = -4,
    /// Opening and closing files, whose turn comes while the others wait.
    Aside = 0,
}

/// Starts a thread. By itself it would take over the priority of the one that starts it, and closing
/// a file would be as urgent as the sound.
pub fn start<T: Send + 'static>(task: Task, work: impl FnOnce() -> T + Send + 'static) -> JoinHandle<T> {
    let name = match task {
        Task::Sound => "salep-sound",
        Task::Picture => "salep-picture",
        Task::Aside => "salep-aside",
    };
    let body = move || {
        set_priority(task as i32);
        work()
    };
    Builder::new().name(name.into()).spawn(body).expect("the system has room for a thread")
}

/// Of the current thread. If the system refuses, it does its work all the same.
#[cfg(target_os = "android")]
fn set_priority(nice: i32) {
    unsafe { libc::setpriority(libc::PRIO_PROCESS, libc::gettid() as libc::id_t, nice) };
}

/// Tests have nothing to be in time for.
#[cfg(not(target_os = "android"))]
fn set_priority(_: i32) {}
