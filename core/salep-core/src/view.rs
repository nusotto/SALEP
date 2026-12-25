//! What the UI draws: the project as JSON, with every position already in samples.

use serde::Serialize;

use crate::history::Editor;
use crate::model::{Asset, Content, Crop, Kind, Placement, Project, Sound, TextStyle, Track};
use crate::plan::{segments, sound_of};
use crate::pose::Motion;
use crate::time::{FrameRate, SAMPLE_RATE};
use crate::transition::{max_len, TransitionKind};

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct View<'a> {
    name: &'a str,
    width: u32,
    height: u32,
    rate: FrameRate,
    quantize: bool,
    magnet: bool,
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
    name: &'a str,
    visible: bool,
    locked: bool,
    muted: bool,
    subframe: bool,
    /// Holds its clips together while the magnet is on.
    main: bool,
    /// Whether any of its clips can be heard while it is not muted.
    has_sound: bool,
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
    /// Where its keys are, without those that are trimmed away.
    keys: Vec<i64>,
    motion: Motion,
    crop: Crop,
    mirror: bool,
    sound: Sound,
    speed: u32,
    /// Where in its source it begins.
    source_us: i64,
    /// The cut to the clip before, where a transition can go.
    cut: Option<CutView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CutView {
    /// How long a transition can last here, in frames.
    longest: i64,
    transition: Option<TransitionView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TransitionView {
    kind: TransitionKind,
    len: i64,
    start_sample: i64,
    end_sample: i64,
}

fn cut_view(p: &Project, track: &Track, i: usize) -> Option<CutView> {
    if track.kind == Kind::Audio || !track.touches(i) {
        return None;
    }
    let transition = track.passage(i).map(|t| TransitionView {
        kind: t.kind,
        len: t.end - t.start,
        start_sample: p.to_sample(track, t.start),
        end_sample: p.to_sample(track, t.end),
    });
    Some(CutView { longest: track.room(i).min(max_len(p.rate())), transition })
}

pub fn view(editor: &Editor) -> String {
    let p = editor.project();
    let tracks = p.tracks.iter().map(|t| TrackView {
        id: t.id,
        kind: t.kind,
        number: t.number,
        name: &t.name,
        visible: t.visible,
        locked: t.locked,
        muted: t.muted,
        subframe: t.subframe,
        main: Some(t.id) == p.main,
        has_sound: t.clips.iter().any(|c| sound_of(p, t, c).is_some()),
        sample_accurate: p.sample_accurate(t),
        clips: t
            .clips
            .iter()
            .enumerate()
            .map(|(i, c)| {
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
                    keys: c
                        .keys
                        .iter()
                        .filter(|k| (0..c.len).contains(&k.at))
                        .map(|k| p.to_sample(t, c.start + k.at))
                        .collect(),
                    motion: c.motion,
                    crop: c.crop,
                    mirror: c.mirror,
                    sound: c.sound,
                    source_us: match t.kind {
                        Kind::Audio => c.position(0) * 1000 / SAMPLE_RATE,
                        _ => p.rate().thousandths_to_us(c.position(0)),
                    },
                    speed: c.speed,
                    cut: cut_view(p, t, i),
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
        magnet: p.magnet,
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
    use crate::transition::Transition;

    #[test]
    fn view_speaks_samples() {
        let mut e = Editor::new(project(ntsc()));
        let run = |e: &mut Editor, c| e.apply(c, false).unwrap().unwrap();
        let asset = Asset { kind: Kind::Video, duration_us: 2_000_000, ..Asset::default() };
        let asset = run(&mut e, AddAsset { asset });
        let at = ntsc().frame_to_sample(5);
        let clip = run(&mut e, InsertMedia { asset, track: None, at, over: false });
        run(&mut e, InsertText { style: style("a"), track: None, at });
        let v: serde_json::Value = serde_json::from_str(&view(&e)).unwrap();
        assert_eq!(v["durationFrames"], 95);
        assert_eq!(v["canUndo"], true);
        assert_eq!(v["rate"]["den"], 1001);
        let c = &v["tracks"][0]["clips"][0];
        assert_eq!((c["id"].as_u64(), c["startSample"].as_i64()), (Some(clip as u64), Some(8008)));
        assert_eq!(c["endSample"], ntsc().frame_to_sample(5 + 59));
        assert_eq!(c["asset"], asset);
        assert_eq!(c["speed"], 1000);
        assert_eq!(v["tracks"][1]["clips"][0]["style"]["text"], "a");
    }

    #[test]
    fn cuts_say_what_can_be_done_with_them() {
        let mut p = project(ntsc());
        let v = p.add_asset(Kind::Video, 2_000_000);
        let t = p.add_track(Kind::Video);
        let first = p.put(v, t, 0);
        p.run(TrimEnd { clip: first, at: p.at(20) }).unwrap();
        let second = p.put(v, t, p.at(20));
        p.put(v, t, p.at(200));
        let song = p.add_asset(Kind::Audio, 2_000_000);
        let music = p.add_track(Kind::Audio);
        let start = p.put(song, music, 0);
        p.run(Split { clip: start, at: p.at(9) }).unwrap();
        let mut e = Editor::new(p);
        let cuts = |e: &Editor, track: usize| {
            let v: serde_json::Value = serde_json::from_str(&view(e)).unwrap();
            let clips = v["tracks"][track]["clips"].as_array().unwrap().clone();
            clips.iter().map(|c| c["cut"].clone()).collect::<Vec<_>>()
        };
        let none = serde_json::Value::Null;
        assert_eq!(cuts(&e, 0), [none.clone(), none.clone()], "sound has no transitions");
        assert_eq!(
            cuts(&e, 1),
            [none.clone(), serde_json::json!({ "longest": 20, "transition": null }), none]
        );
        let transition = Some(Transition { kind: TransitionKind::PushLeft, len: 90 });
        e.apply(SetTransition { clip: second, transition }, false).unwrap();
        // It lasts as long as it plays, not as long as it was asked to.
        let playing = serde_json::json!({
            "kind": "pushLeft", "len": 20,
            "startSample": ntsc().frame_to_sample(10), "endSample": ntsc().frame_to_sample(30),
        });
        assert_eq!(cuts(&e, 1)[1], serde_json::json!({ "longest": 20, "transition": playing }));

        let mut p = project(fps(30));
        let i = p.add_asset(Kind::Image, 0);
        let t = p.add_track(Kind::Image);
        for at in [0, 90] {
            let clip = p.put(i, t, p.at(at * 2));
            p.run(TrimEnd { clip, at: p.at(at * 2 + 180) }).unwrap();
        }
        assert_eq!(cuts(&Editor::new(p), 0)[1]["longest"], 90, "three seconds at most");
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
        run(&mut e, InsertMedia { asset: mute, track: None, at: 0, over: false });
        assert!(!has_sound(&e));
        let song = Asset { kind: Kind::Audio, duration_us: 1_000_000, ..Asset::default() };
        let song = run(&mut e, AddAsset { asset: song });
        assert!(!has_sound(&e), "a file that no clip uses is not heard");
        let clip = run(&mut e, InsertMedia { asset: song, track: None, at: 0, over: false });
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
        p.run(InsertMedia { asset: a, track: None, at: 0, over: false }).unwrap();
        assert_eq!(p.duration_frames(), 31);
    }

    #[test]
    fn keys_that_are_trimmed_away_are_not_shown() {
        let mut p = project(ntsc());
        let clip = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        for f in [0, 20, 60, 80] {
            p.run(SetKey { clip, at: p.at(f), on: true }).unwrap();
        }
        p.run(TrimStart { clip, at: p.at(10) }).unwrap();
        p.run(TrimEnd { clip, at: p.at(80) }).unwrap();
        let v: serde_json::Value = serde_json::from_str(&view(&Editor::new(p.clone()))).unwrap();
        assert_eq!(v["tracks"][0]["clips"][0]["keys"], serde_json::json!([p.at(20), p.at(60)]));
    }

    #[test]
    fn the_view_tells_what_of_the_source_a_clip_shows() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 10_000_000);
        let clip = p.run(InsertMedia { asset: v, track: None, at: 0, over: false }).unwrap().unwrap();
        let begins = |p: &Project| {
            let v: serde_json::Value = serde_json::from_str(&view(&Editor::new(p.clone()))).unwrap();
            let clips = v["tracks"][0]["clips"].as_array().unwrap().clone();
            clips.iter().map(|c| c["sourceUs"].as_i64().unwrap()).collect::<Vec<_>>()
        };
        p.run(TrimStart { clip, at: p.at(60) }).unwrap();
        assert_eq!(begins(&p), [2_000_000]);
        p.run(SetSpeed { clip, speed: 2000 }).unwrap();
        p.run(Split { clip, at: p.at(90) }).unwrap();
        p.run(Freeze { clip, at: p.at(75) }).unwrap();
        assert_eq!(begins(&p), [2_000_000, 3_000_000, 3_000_000, 4_000_000]);
        let a = p.add_asset(Kind::Audio, 10_000_000);
        let sound = p.run(InsertMedia { asset: a, track: None, at: 0, over: false }).unwrap().unwrap();
        p.run(MoveTrack { track: p.track_of(sound), to: 0 }).unwrap();
        p.run(TrimStart { clip: sound, at: 48_000 }).unwrap();
        assert_eq!(begins(&p), [1_000_000]);
    }

    #[test]
    fn the_main_track_is_marked() {
        let mut p = project(fps(30));
        let (below, _) = (p.add_track(Kind::Video), p.add_track(Kind::Video));
        let marks = |p: &Project| {
            let v: serde_json::Value = serde_json::from_str(&view(&Editor::new(p.clone()))).unwrap();
            let mains: Vec<_> = v["tracks"].as_array().unwrap().iter().map(|t| t["main"].clone()).collect();
            (v["magnet"].clone(), mains)
        };
        assert_eq!(marks(&p), (false.into(), vec![false.into(), false.into()]));
        p.run(SetMagnet { on: true }).unwrap();
        assert_eq!(marks(&p), (true.into(), vec![true.into(), false.into()]));
        assert_eq!(p.main, Some(below));
    }

    #[test]
    fn tracks_say_their_name_and_whether_they_can_be_heard() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 1_000_000);
        let i = p.add_asset(Kind::Image, 0);
        // A video is heard on a track for pictures too.
        let (stills, both) = (p.add_track(Kind::Image), p.add_track(Kind::Image));
        p.put(i, stills, 0);
        p.put(i, both, 0);
        let clip = p.put(v, both, p.at(100));
        p.run(RenameTrack { track: both, name: "Logo".into() }).unwrap();
        let tracks = |p: &Project| {
            let v: serde_json::Value = serde_json::from_str(&view(&Editor::new(p.clone()))).unwrap();
            let tell = |t: &serde_json::Value| (t["name"].clone(), t["hasSound"].clone());
            v["tracks"].as_array().unwrap().iter().map(tell).collect::<Vec<_>>()
        };
        assert_eq!(tracks(&p), [("".into(), false.into()), ("Logo".into(), true.into())]);
        p.run(SetTrack { track: both, flag: crate::edit::TrackFlag::Muted, on: true }).unwrap();
        assert_eq!(tracks(&p)[1].1, true, "muted or not");
        p.run(SetSpeed { clip, speed: 500 }).unwrap();
        assert_eq!(tracks(&p)[1].1, true);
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
