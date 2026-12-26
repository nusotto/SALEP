//! What takes long to close, and what nobody has to wait for.

use std::sync::{Condvar, Mutex, MutexGuard, PoisonError};
use std::time::Duration;

use crate::threads::{start, Task};

/// Counts what is still closing, for those who need the room it leaves.
pub struct Leaving {
    closing: Mutex<usize>,
    changed: Condvar,
}

impl Default for Leaving {
    fn default() -> Self {
        Self::new()
    }
}

impl Leaving {
    pub const fn new() -> Self {
        Self { closing: Mutex::new(0), changed: Condvar::new() }
    }

    /// Does the closing elsewhere.
    pub fn run(&'static self, close: impl FnOnce() + Send + 'static) {
        /// Says so even if closing fails.
        struct Done(&'static Leaving);
        impl Drop for Done {
            fn drop(&mut self) {
                *self.0.closing() -= 1;
                self.0.changed.notify_all();
            }
        }
        *self.closing() += 1;
        let done = Done(self);
        start(Task::Aside, move || {
            let _done = done;
            close();
        });
    }

    /// How many still take up room.
    pub fn count(&self) -> usize {
        *self.closing()
    }

    /// Waits until nothing is closing any more, but no longer than this. Returns whether that is so.
    pub fn wait(&self, patience: Duration) -> bool {
        let closing = self.changed.wait_timeout_while(self.closing(), patience, |n| *n > 0);
        *closing.unwrap_or_else(PoisonError::into_inner).0 == 0
    }

    fn closing(&self) -> MutexGuard<'_, usize> {
        self.closing.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::mpsc::channel;

    #[test]
    fn whoever_closes_something_goes_on_and_whoever_needs_the_room_waits() {
        static LEAVING: Leaving = Leaving::new();
        static CLOSED: AtomicBool = AtomicBool::new(false);
        let ms = Duration::from_millis;
        assert!(LEAVING.wait(ms(0)), "nothing is closing");
        let (go, may_go) = channel();
        LEAVING.run(move || {
            CLOSED.store(may_go.recv_timeout(ms(3_000)).is_ok(), Ordering::Relaxed);
        });
        assert_eq!(LEAVING.count(), 1);
        LEAVING.run(|| ());
        assert!(!LEAVING.wait(ms(5)), "one of them is not done");
        go.send(()).unwrap();
        assert!(LEAVING.wait(ms(10_000)));
        assert_eq!(LEAVING.count(), 0);
        assert!(CLOSED.load(Ordering::Relaxed));
    }

    #[test]
    fn what_fails_to_close_holds_nobody_up() {
        static LEAVING: Leaving = Leaving::new();
        LEAVING.run(|| panic!("this panic is part of the test"));
        assert!(LEAVING.wait(Duration::from_secs(10)));
    }
}
