//! What the UI draws: the project as JSON, with every position already in samples.

use serde::Serialize;

use crate::history::Editor;
use crate::model::{Asset, Content, Kind, Placement, TextStyle};
use crate::plan::segments;
use crate::time::FrameRate;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct View<'a> {
    name: &'a str,
    width: u32,
    height: u32,
    rate: FrameRate,
    quantize: bool,
    can_undo: bool,
    can_redo: bool,
    duration_frames: i64,
    /// Whether there is anything to hear.
    has_sound: bool,
    assets: &'a [Asset],
    tracks: Vec<TrackView<'a>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TrackView<'a> {
    id: u32,
    kind: Kind,
    number: u32,
    visible: bool,
    locked: bool,
    muted: bool,
    subframe: bool,
    /// Clips on this track currently move and trim by samples instead of frames.
    sample_accurate: bool,
    clips: Vec<ClipView<'a>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ClipView<'a> {
    id: u32,
    start_sample: i64,
    end_sample: i64,
    asset: Option<u32>,
    style: Option<&'a TextStyle>,
    placement: Placement,
}

pub fn view(editor: &Editor) -> String {
    let p = editor.project();
    let tracks = p.tracks.iter().map(|t| TrackView {
        id: t.id,
        kind: t.kind,
        number: t.number,
        visible: t.visible,
        locked: t.locked,
        muted: t.muted,
        subframe: t.subframe,
        sample_accurate: p.sample_accurate(t),
        clips: t
            .clips
            .iter()
            .map(|c| {
                let (asset, style) = match &c.content {
                    Content::Media { asset } => (Some(*asset), None),
                    Content::Text { style } => (None, Some(style)),
                };
                ClipView {
                    id: c.id,
                    start_sample: p.to_sample(t, c.start),
                    end_sample: p.to_sample(t, c.end()),
                    asset,
                    style,
                    placement: c.placement,
                }
            })
            .collect(),
    });
    let view = View {
        name: &p.name,
        width: p.composition.width(),
        height: p.composition.height(),
        rate: p.rate(),
        quantize: p.quantize,
        can_undo: editor.can_undo(),
        can_redo: editor.can_redo(),
        duration_frames: p.duration_frames(),
        has_sound: !segments(p).is_empty(),
        assets: &p.assets,
        tracks: tracks.collect(),
    };
    serde_json::to_string(&view).expect("a view is always valid JSON")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::edit::Command::*;
    use crate::model::Kind;
    use crate::testkit::*;

    #[test]
    fn view_speaks_samples() {
        let mut e = Editor::new(project(ntsc()));
        let run = |e: &mut Editor, c| e.apply(c, false).unwrap().unwrap();
        let asset = Asset { kind: Kind::Video, duration_us: 2_000_000, ..Asset::default() };
        let asset = run(&mut e, AddAsset { asset });
        let at = ntsc().frame_to_sample(5);
        let clip = run(&mut e, InsertMedia { asset, track: None, at });
        run(&mut e, InsertText { style: style("a"), track: None, at });
        let v: serde_json::Value = serde_json::from_str(&view(&e)).unwrap();
        assert_eq!(v["durationFrames"], 95);
        assert_eq!(v["canUndo"], true);
        assert_eq!(v["rate"]["den"], 1001);
        let c = &v["tracks"][0]["clips"][0];
        assert_eq!((c["id"].as_u64(), c["startSample"].as_i64()), (Some(clip as u64), Some(8008)));
        assert_eq!(c["endSample"], ntsc().frame_to_sample(5 + 59));
        assert_eq!(c["asset"], asset);
        assert_eq!(v["tracks"][1]["clips"][0]["style"]["text"], "a");
    }

    #[test]
    fn a_film_without_sound_says_so() {
        let mut e = Editor::new(project(fps(30)));
        let run = |e: &mut Editor, c| e.apply(c, false).unwrap().unwrap();
        let has_sound = |e: &Editor| {
            serde_json::from_str::<serde_json::Value>(&view(e)).unwrap()["hasSound"].as_bool().unwrap()
        };
        run(&mut e, InsertText { style: style("a"), track: None, at: 0 });
        let mute = Asset { kind: Kind::Video, duration_us: 1_000_000, ..Asset::default() };
        let mute = run(&mut e, AddAsset { asset: mute });
        run(&mut e, InsertMedia { asset: mute, track: None, at: 0 });
        assert!(!has_sound(&e));
        let song = Asset { kind: Kind::Audio, duration_us: 1_000_000, ..Asset::default() };
        let song = run(&mut e, AddAsset { asset: song });
        assert!(!has_sound(&e), "a file that no clip uses is not heard");
        let clip = run(&mut e, InsertMedia { asset: song, track: None, at: 0 });
        assert!(has_sound(&e));
        let track = e.project().track_of(clip);
        e.apply(SetTrack { track, flag: crate::edit::TrackFlag::Muted, on: true }, false).unwrap();
        assert!(!has_sound(&e));
    }

    #[test]
    fn duration_covers_a_partial_audio_frame() {
        let mut p = project(fps(30));
        let a = p.add_asset(Kind::Audio, 1_010_000); // 30.3 frames
        p.run(SetQuantize { on: false }).unwrap();
        p.run(InsertMedia { asset: a, track: None, at: 0 }).unwrap();
        assert_eq!(p.duration_frames(), 31);
    }

    #[test]
    fn free_audio_tracks_are_marked() {
        let mut e = Editor::new(project(fps(30)));
        let t = e.apply(AddTrack { kind: Kind::Audio }, false).unwrap().unwrap();
        let fine = |e: &Editor| {
            serde_json::from_str::<serde_json::Value>(&view(e)).unwrap()["tracks"][0]["sampleAccurate"]
                .clone()
        };
        assert_eq!(fine(&e), false);
        e.apply(SetTrack { track: t, flag: crate::edit::TrackFlag::Subframe, on: true }, false).unwrap();
        assert_eq!(fine(&e), true);
    }
}
