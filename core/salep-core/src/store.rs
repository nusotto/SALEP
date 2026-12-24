//! The project file: versioned JSON, checked before it is trusted.

use serde::{Deserialize, Serialize};

use crate::model::{Content, Project};

const VERSION: u32 = 1;

#[derive(Debug, PartialEq, Eq)]
pub enum LoadError {
    TooNew,
    Damaged(String),
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Saved<'a> {
    version: u32,
    /// For project lists; ignored when loading.
    duration_frames: i64,
    project: &'a Project,
}

#[derive(Deserialize)]
struct Header {
    version: u32,
}

#[derive(Deserialize)]
struct Body {
    project: Project,
}

pub fn save(project: &Project) -> String {
    let mut project = project.clone();
    let used: Vec<u32> = project
        .tracks
        .iter()
        .flat_map(|t| &t.clips)
        .filter_map(|c| match c.content {
            Content::Media { asset } => Some(asset),
            Content::Text { .. } => None,
        })
        .collect();
    project.assets.retain(|a| used.contains(&a.id));
    let saved = Saved { version: VERSION, duration_frames: project.duration_frames(), project: &project };
    serde_json::to_string(&saved).expect("a project is always valid JSON")
}

pub fn load(text: &str) -> Result<Project, LoadError> {
    let damaged = |e: serde_json::Error| LoadError::Damaged(e.to_string());
    let header: Header = serde_json::from_str(text).map_err(damaged)?;
    if header.version > VERSION {
        return Err(LoadError::TooNew);
    }
    let body: Body = serde_json::from_str(text).map_err(damaged)?;
    body.project.validate().map_err(|e| LoadError::Damaged(e.into()))?;
    Ok(body.project)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::edit::Command::*;
    use crate::model::{Kind, Project};
    use crate::testkit::*;
    use crate::transition::{Transition, TransitionKind};

    fn sample() -> Project {
        let mut p = project(ntsc());
        let v = p.add_asset(Kind::Video, 5_000_000);
        let a = p.add_asset(Kind::Audio, 5_000_000);
        p.add_asset(Kind::Image, 0); // never used
        p.run(InsertMedia { asset: v, track: None, at: 0 }).unwrap();
        p.run(InsertMedia { asset: a, track: None, at: 500 }).unwrap();
        p.run(InsertText { style: style("Merhaba 👋"), track: None, at: 0 }).unwrap();
        p
    }

    #[test]
    fn save_load_roundtrip_drops_unused_media() {
        let mut p = sample();
        let back = load(&save(&p)).unwrap();
        assert_eq!(p.assets.len(), 3);
        p.assets.pop();
        assert_eq!(back, p);
    }

    #[test]
    fn transitions_are_kept_and_older_files_do_without() {
        let mut p = sample();
        assert!(!save(&p).contains("transition"), "a plain cut takes no room in the file");
        let clip = p.tracks[1].clips[0].id;
        let right = p.run(Split { clip, at: p.at(50) }).unwrap().unwrap();
        let old = save(&p);
        assert_eq!(load(&old).unwrap().clip(right).transition, None);
        let transition = Some(Transition { kind: TransitionKind::FadeBlack, len: 12 });
        p.run(SetTransition { clip: right, transition }).unwrap();
        let text = save(&p);
        assert!(text.contains(r#""transition":{"kind":"fadeBlack","len":12}"#), "{text}");
        assert_eq!(load(&text).unwrap().clip(right).transition, transition);

        let damaged = |text: &str| matches!(load(text), Err(LoadError::Damaged(_)));
        assert!(damaged(&text.replace("\"len\":12}", "\"len\":0}")));
        assert!(damaged(&text.replace("fadeBlack", "fadeAway")));
        // A clip that follows on nothing cannot have one.
        p.tracks[1].clips.remove(0);
        assert!(damaged(&save(&p)));
    }

    #[test]
    fn load_rejects_what_editing_could_not_have_made() {
        let text = save(&sample());
        assert!(matches!(load("{"), Err(LoadError::Damaged(_))));
        assert_eq!(load(&text.replace("\"version\":1", "\"version\":2")), Err(LoadError::TooNew));

        let mut p = sample();
        p.tracks[0].clips[0].start = -5;
        assert!(matches!(load(&save(&p)), Err(LoadError::Damaged(_))));
        let mut p = sample();
        let mut copy = p.tracks[1].clips[0].clone();
        copy.id = p.next_id;
        p.next_id += 1;
        p.tracks[1].clips.push(copy);
        assert!(matches!(load(&save(&p)), Err(LoadError::Damaged(_))));
        let mut p = sample();
        p.tracks[1].clips[0].source_in = i64::MAX;
        assert!(matches!(load(&save(&p)), Err(LoadError::Damaged(_))));
    }
}
