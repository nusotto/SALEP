//! What is done beside the threads that have to keep time.

use std::sync::mpsc::{sync_channel, Receiver, TryRecvError};

use crate::leaving::Leaving;
use crate::threads::{start, Task};
use crate::{Error, Result};

/// Decoders that are closing. Nobody waits for them, but until they are gone they take up room.
pub static LEAVING: Leaving = Leaving::new();

pub type Loading<T> = Receiver<Result<T>>;

pub fn in_background<T: Send + 'static>(work: impl FnOnce() -> Result<T> + Send + 'static) -> Loading<T> {
    let (done, result) = sync_channel(1);
    start(Task::Aside, move || {
        // Nobody may be waiting any more.
        let _ = done.send(work());
    });
    result
}

/// What was loaded in the background, once it is there.
pub fn arrived<T>(loading: &Loading<T>) -> Option<Result<T>> {
    match loading.try_recv() {
        Ok(result) => Some(result),
        Err(TryRecvError::Empty) => None,
        Err(TryRecvError::Disconnected) => Some(broke_off()),
    }
}

/// Waits for what is loaded in the background.
pub fn received<T>(loading: &Loading<T>) -> Result<T> {
    loading.recv().unwrap_or_else(|_| broke_off())
}

fn broke_off<T>() -> Result<T> {
    Err(Error::new("loading broke off"))
}
