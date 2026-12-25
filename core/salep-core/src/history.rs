//! The project being edited, with undo and redo.

use std::collections::VecDeque;

use crate::edit::{apply, Command, EditError};
use crate::model::Project;

const MAX_STEPS: usize = 100;

pub struct Editor {
    project: Project,
    undo: VecDeque<Project>,
    redo: Vec<Project>,
    /// Whether the last change may absorb the next one.
    open: bool,
}

impl Editor {
    pub fn new(project: Project) -> Self {
        Self { project, undo: VecDeque::new(), redo: Vec::new(), open: false }
    }

    pub fn project(&self) -> &Project {
        &self.project
    }

    /// Applies a command. With `merge` it joins the previous step, so that a whole gesture undoes
    /// at once.
    pub fn apply(&mut self, command: Command, merge: bool) -> Result<Option<u32>, EditError> {
        let (next, result) = apply(&self.project, command)?;
        if next == self.project {
            // It still ends the step before, or the rest of the gesture would join that one.
            self.open &= merge;
            return Ok(result);
        }
        let before = std::mem::replace(&mut self.project, next);
        if !(merge && self.open) {
            if self.undo.len() == MAX_STEPS {
                self.undo.pop_front();
            }
            self.undo.push_back(before);
        }
        self.redo.clear();
        self.open = true;
        Ok(result)
    }

    pub fn undo(&mut self) -> bool {
        let Some(previous) = self.undo.pop_back() else { return false };
        self.redo.push(std::mem::replace(&mut self.project, previous));
        self.open = false;
        true
    }

    pub fn redo(&mut self) -> bool {
        let Some(next) = self.redo.pop() else { return false };
        self.undo.push_back(std::mem::replace(&mut self.project, next));
        self.open = false;
        true
    }

    pub fn can_undo(&self) -> bool {
        !self.undo.is_empty()
    }

    pub fn can_redo(&self) -> bool {
        !self.redo.is_empty()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::edit::Command::*;
    use crate::model::{Kind, Placement};
    use crate::testkit::*;

    fn editor() -> Editor {
        Editor::new(project(fps(30)))
    }

    #[test]
    fn undo_redo_restores() {
        let mut e = editor();
        assert!(!e.can_undo() && !e.undo());
        let empty = e.project().clone();
        e.apply(AddTrack { kind: Kind::Video }, false).unwrap();
        let one = e.project().clone();
        assert!(e.undo());
        assert_eq!(*e.project(), empty);
        assert!(e.can_redo() && e.redo());
        assert_eq!(*e.project(), one);
        assert!(!e.redo());
        e.undo();
        e.apply(AddTrack { kind: Kind::Text }, false).unwrap();
        assert!(!e.can_redo(), "a new edit drops the undone future");
    }

    #[test]
    fn merge_collapses_a_gesture_into_one_step() {
        let mut e = editor();
        let clip = e.apply(InsertText { style: style("a"), track: None, at: 0 }, false).unwrap().unwrap();
        let before = e.project().clone();
        for x in 1..50 {
            let placement = Placement { x, ..Placement::default() };
            e.apply(SetPlacement { clip, placement, at: 0 }, x > 1).unwrap();
        }
        e.undo();
        assert_eq!(*e.project(), before);
        // After an undo there is no open gesture to merge into.
        let placement = Placement { x: 9, ..Placement::default() };
        e.apply(SetPlacement { clip, placement, at: 0 }, true).unwrap();
        e.undo();
        assert_eq!(*e.project(), before);
    }

    #[test]
    fn commands_that_change_nothing_add_no_history() {
        let mut e = editor();
        assert!(e.apply(DeleteClip { clip: 77 }, false).is_err());
        e.apply(SetQuantize { on: true }, false).unwrap();
        assert!(!e.can_undo());
    }

    #[test]
    fn history_is_capped_at_100() {
        let mut e = editor();
        for _ in 0..130 {
            e.apply(AddTrack { kind: Kind::Text }, false).unwrap();
        }
        let mut steps = 0;
        while e.undo() {
            steps += 1;
        }
        assert_eq!((steps, e.project().tracks.len()), (100, 30));
    }

    #[test]
    fn a_gesture_that_begins_without_a_change_is_a_step_of_its_own() {
        let mut e = editor();
        let clip = e.apply(InsertText { style: style("a"), track: None, at: 0 }, false).unwrap().unwrap();
        let moved = |x| SetPlacement { clip, placement: Placement { x, ..Placement::default() }, at: 0 };
        e.apply(moved(500), false).unwrap();
        e.apply(moved(600), true).unwrap();
        e.apply(moved(700), true).unwrap();
        assert!(e.undo());
        assert!(e.project().find_clip(clip).is_some(), "only the move is taken back");
        assert_eq!(e.project().placement_at(clip, 0), Some(Placement::default()));
    }
}
