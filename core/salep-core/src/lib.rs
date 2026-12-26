//! SALEP's editing core: every time and editing decision is made here, in integers.

pub mod composition;
pub mod edit;
pub mod history;
mod lanes;
mod magnet;
pub mod mix;
pub mod model;
pub mod output;
pub mod peaks;
pub mod pick;
mod place;
pub mod plan;
pub mod pose;
pub mod resample;
pub mod retime;
pub mod sound;
pub mod store;
pub mod stretch;
pub mod time;
pub mod transition;
pub mod view;

#[cfg(test)]
mod testkit;
