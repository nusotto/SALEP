//! Hands sound from the mixer to the speaker's callback, which must never wait.

use std::sync::atomic::{AtomicU32, AtomicUsize, Ordering};

/// One thread writes, another reads. Holds samples as bits, so that no unsafe code is needed.
pub struct Ring {
    data: Box<[AtomicU32]>,
    /// Totals since the start; only their difference is limited.
    written: AtomicUsize,
    read: AtomicUsize,
}

impl Ring {
    pub fn new(capacity: usize) -> Self {
        let data = (0..capacity).map(|_| AtomicU32::new(0)).collect();
        Self { data, written: AtomicUsize::new(0), read: AtomicUsize::new(0) }
    }

    pub fn free(&self) -> usize {
        self.data.len() - self.len()
    }

    pub fn len(&self) -> usize {
        self.written.load(Ordering::Acquire) - self.read.load(Ordering::Acquire)
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    /// Appends as much as fits and returns how much that was.
    pub fn write(&self, samples: &[f32]) -> usize {
        let count = samples.len().min(self.free());
        let at = self.written.load(Ordering::Relaxed);
        for (i, sample) in samples[..count].iter().enumerate() {
            self.data[(at + i) % self.data.len()].store(sample.to_bits(), Ordering::Relaxed);
        }
        self.written.store(at + count, Ordering::Release);
        count
    }

    /// Takes as much as there is and returns how much that was.
    pub fn read(&self, out: &mut [f32]) -> usize {
        let count = out.len().min(self.len());
        let at = self.read.load(Ordering::Relaxed);
        for (i, sample) in out[..count].iter_mut().enumerate() {
            *sample = f32::from_bits(self.data[(at + i) % self.data.len()].load(Ordering::Relaxed));
        }
        self.read.store(at + count, Ordering::Release);
        count
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn takes_only_what_fits_and_gives_only_what_is_there() {
        let ring = Ring::new(4);
        assert_eq!(ring.write(&[1.0, 2.0, 3.0]), 3);
        assert_eq!(ring.write(&[4.0, 5.0]), 1);
        let mut out = [0.0; 6];
        assert_eq!(ring.read(&mut out[..2]), 2);
        assert_eq!(ring.write(&[6.0, 7.0, 8.0]), 2);
        assert_eq!(ring.read(&mut out[2..]), 4);
        assert_eq!(out, [1.0, 2.0, 3.0, 4.0, 6.0, 7.0]);
        assert!(ring.is_empty());
        assert_eq!(ring.free(), 4);
    }

    #[test]
    fn nothing_is_lost_between_threads() {
        let ring = Ring::new(97);
        std::thread::scope(|s| {
            s.spawn(|| {
                let all: Vec<f32> = (0..100_000).map(|i| i as f32).collect();
                let mut rest = &all[..];
                while !rest.is_empty() {
                    rest = &rest[ring.write(&rest[..rest.len().min(31)])..];
                    std::thread::yield_now();
                }
            });
            let (mut next, mut block) = (0, [0.0; 53]);
            while next < 100_000 {
                let count = ring.read(&mut block);
                for sample in &block[..count] {
                    assert_eq!(*sample, next as f32);
                    next += 1;
                }
                std::thread::yield_now();
            }
        });
    }
}
