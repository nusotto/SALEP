//! The project file: versioned JSON, checked before it is trusted.

use serde::{Deserialize, Serialize};

use crate::model::{Content, Project};

/// Version 2 brought speed, motion and the magnet, version 3 names of tracks. An older app would
/// throw them away.
const VERSION: u32 = 3;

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
    use crate::model::{Crop, Kind, Placement, Project, Sound, TextStyle};
    use crate::testkit::*;
    use crate::time::SAMPLE_RATE;
    use crate::transition::{Transition, TransitionKind};

    fn sample() -> Project {
        let mut p = project(ntsc());
        let v = p.add_asset(Kind::Video, 5_000_000);
        let a = p.add_asset(Kind::Audio, 5_000_000);
        p.add_asset(Kind::Image, 0); // never used
        p.run(InsertMedia { asset: v, track: None, at: 0, over: false }).unwrap();
        p.run(InsertMedia { asset: a, track: None, at: 500, over: false }).unwrap();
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

    /// Saved by version 0.2.1.
    const OLD: &str = r#"{"version":1,"durationFrames":300,"project":{"name":"Tatil","composition":{"width":1920,"height":1080,"rate":{"num":30000,"den":1001},"background":4278190080},"quantize":true,"tracks":[{"id":2,"kind":"video","number":1,"visible":true,"locked":false,"muted":false,"subframe":false,"clips":[{"id":3,"start":0,"len":60,"sourceIn":12,"content":{"type":"media","asset":1},"placement":{"x":500,"y":500,"scale":1000}},{"id":4,"start":60,"len":40,"sourceIn":100,"content":{"type":"media","asset":1},"placement":{"x":250,"y":500,"scale":700},"transition":{"kind":"blur","len":9}}]},{"id":5,"kind":"text","number":1,"visible":true,"locked":false,"muted":false,"subframe":false,"clips":[{"id":6,"start":210,"len":90,"sourceIn":0,"content":{"type":"text","style":{"text":"Merhaba","size":80,"color":4294967295,"background":0,"bold":true,"italic":false,"align":"center"}},"placement":{"x":500,"y":850,"scale":1000}}]}],"assets":[{"id":1,"kind":"video","uri":"content://a","name":"a.mp4","durationUs":8000000,"width":1920,"height":1080,"rotation":0,"hasAudio":true}],"nextId":7}}"#;

    #[test]
    fn a_file_of_an_older_version_opens_as_it_was() {
        let p = load(OLD).unwrap();
        assert_eq!([3, 4, 6].map(|c| p.span(c)), [(0, 60, 12), (60, 40, 100), (210, 90, 0)]);
        assert_eq!(p.duration_frames(), 300);
        // Nothing new is in use, so apart from its version the file stays the same.
        assert_eq!(save(&p), OLD.replace("\"version\":1", "\"version\":3"));
    }

    #[test]
    fn names_of_tracks_are_kept_and_files_of_version_2_do_without() {
        let mut p = sample();
        let text = save(&p);
        assert_eq!(load(&text.replace("\"version\":3", "\"version\":2")).unwrap().tracks, p.tracks);
        let track = p.tracks[1].id;
        p.run(RenameTrack { track, name: "Logo".into() }).unwrap();
        assert_eq!(load(&save(&p)).unwrap().tracks, p.tracks);
    }

    #[test]
    fn how_a_clip_looks_and_moves_is_kept_and_checked() {
        use crate::pose::{Cycle, CycleKind, Motion, Move, MoveKind};
        let mut p = sample();
        let (film, title) = (p.tracks[1].clips[0].id, p.tracks[2].clips[0].id);
        let motion = Motion {
            enter: Some(Move { kind: MoveKind::Type, len: 12 }),
            leave: None,
            cycle: Some(Cycle { kind: CycleKind::Swing, len: 40, from: 3 }),
        };
        p.run(SetMotion { clip: title, motion }).unwrap();
        p.run(SetCrop { clip: film, crop: Crop { left: 10, top: 20, right: 30, bottom: 40 } }).unwrap();
        p.run(SetMirror { clip: film, on: true }).unwrap();
        let placement = Placement { rotation: 450, opacity: 500, ..Placement::default() };
        for f in [0, 30] {
            p.run(SetKey { clip: film, at: p.at(f), on: true }).unwrap();
            p.run(SetPlacement { clip: film, placement, at: p.at(f) }).unwrap();
        }
        let sound = Sound { volume: 1500, fade_in: 480, fade_out: 0 };
        p.run(SetSound { clip: film, sound }).unwrap();
        let styled =
            TextStyle { font: "lobster".into(), outline: 60, outline_color: 1, shadow: 2, ..style("a") };
        p.run(SetText { clip: title, style: styled }).unwrap();
        let text = save(&p);
        assert_eq!(load(&text).unwrap().tracks, p.tracks);
        assert!(text.contains(
            r#""motion":{"enter":{"kind":"type","len":12},"cycle":{"kind":"swing","len":40,"from":3}}"#
        ));
        let damaged = |old: &str, new: &str| {
            assert!(text.contains(old), "{old} in {text}");
            assert!(matches!(load(&text.replace(old, new)), Err(LoadError::Damaged(_))), "{new}");
        };
        damaged("\"len\":40", "\"len\":0");
        damaged("\"from\":3", "\"from\":40");
        damaged("\"at\":30", "\"at\":0");
        damaged("\"volume\":1500", "\"volume\":3000");
        damaged("\"fadeIn\":480", "\"fadeIn\":-1");
        damaged("\"right\":30", "\"right\":990");
    }

    #[test]
    fn speed_is_kept_and_checked() {
        let mut p = sample();
        let clip = p.tracks[1].clips[0].id;
        assert!(!save(&p).contains("speed"));
        p.run(SetSpeed { clip, speed: 1500 }).unwrap();
        p.run(Split { clip, at: p.at(20) }).unwrap();
        let text = save(&p);
        assert!(text.contains(r#""run":20,"speed":1500"#), "{text}");
        assert_eq!(load(&text).unwrap().tracks, p.tracks);
        let damaged = |old: &str, new: &str| {
            assert!(text.contains(old));
            assert!(matches!(load(&text.replace(old, new)), Err(LoadError::Damaged(_))), "{new}");
        };
        damaged("\"speed\":1500", "\"speed\":99");
        damaged("\"speed\":1500", "\"speed\":10001");
        damaged("\"run\":20", "\"run\":-1");
        damaged("\"run\":20", "\"run\":9000000000000000000");
    }

    /// Up to version 0.2.0 a full track took more, in files that then would not open again.
    #[test]
    fn projects_that_grew_past_a_day_open_again() {
        let mut p = project(fps(30));
        let hour = 3600 * SAMPLE_RATE;
        let a = p.add_asset(Kind::Audio, 25 * 3600 * 1_000_000);
        let t = p.add_track(Kind::Audio);
        let long = p.put(a, t, 0);
        let mut late = p.tracks[0].clips[0].clone();
        (p.tracks[0].clips[0].len, late.id, late.start, late.len) =
            (25 * hour, p.next_id, 30 * hour, 10 * hour);
        p.next_id += 1;
        let late = (p.tracks[0].clips.push(late), p.next_id - 1).1;

        let mut back = load(&save(&p)).unwrap();
        assert_eq!(back, p);
        // What is out there can be shortened and brought back.
        back.run(TrimEnd { clip: late, at: 39 * hour }).unwrap();
        assert_eq!(back.span(late), (30 * hour, 9 * hour, 0));
        back.run(TrimEnd { clip: long, at: hour }).unwrap();
        back.run(MoveClip { clip: late, track: t, at: 2 * hour }).unwrap();
        assert_eq!(back.span(late), (2 * hour, 9 * hour, 0));

        p.tracks[0].clips[1].start = crate::edit::FAR_SAMPLE + 1;
        assert!(matches!(load(&save(&p)), Err(LoadError::Damaged(_))));
    }

    #[test]
    fn load_rejects_what_editing_could_not_have_made() {
        let text = save(&sample());
        assert!(matches!(load("{"), Err(LoadError::Damaged(_))));
        assert_eq!(load(&text.replace("\"version\":3", "\"version\":4")), Err(LoadError::TooNew));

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
