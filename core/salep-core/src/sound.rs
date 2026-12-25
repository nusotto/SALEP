//! How loud a clip is, and its sound on a track of its own.

use crate::edit::{free_track, open_clip, place, EditError, Result};
use crate::model::{Asset, Clip, Content, Kind, Project, Sound};
use crate::plan::sound_of;

pub(crate) fn set(p: &mut Project, id: u32, sound: Sound) -> Result<Option<u32>> {
    let (t, c) = open_clip(p, id)?;
    sound_of(p, &p.tracks[t], &p.tracks[t].clips[c]).ok_or(EditError::Incompatible)?;
    p.tracks[t].clips[c].sound = sound.held();
    Ok(Some(id))
}

pub(crate) fn detach(p: &mut Project, id: u32) -> Result<Option<u32>> {
    let (t, c) = open_clip(p, id)?;
    let clip = &p.tracks[t].clips[c];
    let heard = sound_of(p, &p.tracks[t], clip).ok_or(EditError::Incompatible)?;
    if p.tracks[t].kind == Kind::Audio {
        return Err(EditError::Incompatible);
    }
    let mut sound = clip.sound;
    if sound.volume == 0 {
        sound.volume = Sound::default().volume;
    }
    let asset = sound_file(p, heard.asset).ok_or(EditError::NotFound)?;
    let mut clip = Clip::new(Content::Media { asset });
    (clip.len, clip.source_in, clip.run) = (heard.len, heard.source_in, heard.lead);
    (clip.speed, clip.sound) = (heard.speed, sound);
    // Frames and samples do not divide the file in quite the same way.
    if let Some(reach) = p.reach(&clip) {
        p.skip(&mut clip, (-reach.back).max(0));
    }
    let ahead = p.reach(&clip).map_or(0, |r| r.ahead);
    if ahead < 1 {
        return Err(EditError::Incompatible);
    }
    clip.len = clip.len.min(ahead);
    p.tracks[t].clips[c].sound = Sound { volume: 0, ..Sound::default() };
    let to = free_track(p, Kind::Audio, &clip, heard.start)?;
    place(p, to, clip, heard.start).map(Some)
}

/// The file of a video once more, as one of sound.
fn sound_file(p: &mut Project, video: u32) -> Option<u32> {
    let video = p.asset(video)?.clone();
    let known = p.assets.iter().find(|a| a.kind == Kind::Audio && a.uri == video.uri && a.name == video.name);
    if let Some(known) = known {
        return Some(known.id);
    }
    let id = p.new_id();
    let Asset { uri, name, duration_us, .. } = video;
    p.assets.push(Asset { id, kind: Kind::Audio, uri, name, duration_us, ..Asset::default() });
    Some(id)
}

#[cfg(test)]
mod tests {
    use crate::composition::Composition;
    use crate::edit::{Command::*, EditError, TrackFlag};
    use crate::model::{Asset, Kind, Project, Sound};
    use crate::plan::{segments, Segment};
    use crate::testkit::*;
    use crate::time::FrameRate;
    use crate::transition::{Transition, TransitionKind};

    const FULL: Sound = Sound { volume: 1000, fade_in: 0, fade_out: 0 };

    /// A film of ten seconds from frame 7 on.
    fn film(rate: FrameRate) -> (Project, u32) {
        let mut p = project(rate);
        let v = p.add_asset(Kind::Video, 10_000_000);
        let t = p.add_track(Kind::Video);
        let clip = p.put(v, t, p.at(7));
        (p, clip)
    }

    fn only(p: &Project) -> Segment {
        let all = segments(p);
        assert_eq!(all.len(), 1, "{all:?}");
        all[0]
    }

    #[test]
    fn a_clip_is_as_loud_as_asked() {
        let (mut p, clip) = film(fps(30));
        assert_eq!(only(&p).volume, 1000);
        for (asked, heard) in [(300, 300), (2000, 2000), (9000, 2000)] {
            p.run(SetSound { clip, sound: Sound { volume: asked, ..FULL } }).unwrap();
            assert_eq!((only(&p).volume, p.clip(clip).sound.volume), (heard, heard));
        }
        p.run(SetSound { clip, sound: Sound { volume: 0, ..FULL } }).unwrap();
        assert!(segments(&p).is_empty(), "nothing to decode either");
    }

    #[test]
    fn only_what_sounds_can_be_turned_down() {
        let (mut p, clip) = film(fps(30));
        let still = p.run(Freeze { clip, at: p.at(20) }).unwrap().unwrap();
        let title = p.run(InsertText { style: style("a"), track: None, at: 0 }).unwrap().unwrap();
        let photo = p.add_asset(Kind::Image, 0);
        let photo = p.run(InsertMedia { asset: photo, track: None, at: 0, over: true }).unwrap().unwrap();
        let mute = Asset { kind: Kind::Video, duration_us: 1_000_000, ..Asset::default() };
        let mute = p.run(AddAsset { asset: mute }).unwrap().unwrap();
        let mute = p.run(InsertMedia { asset: mute, track: None, at: 0, over: true }).unwrap().unwrap();
        for clip in [still, title, photo, mute] {
            assert_eq!(p.run(SetSound { clip, sound: FULL }), Err(EditError::Incompatible));
            assert_eq!(p.run(DetachSound { clip }), Err(EditError::Incompatible));
        }
        let ids: Vec<_> = segments(&p).iter().map(|s| s.clip).collect();
        assert!(!ids.contains(&still), "a still picture makes no sound");
    }

    #[test]
    fn fades_stay_at_the_ends_of_a_split_clip() {
        let (mut p, clip) = film(ntsc());
        p.run(SetSound { clip, sound: Sound { volume: 500, fade_in: 10_000, fade_out: 20_000 } }).unwrap();
        let whole = only(&p);
        assert_eq!((whole.fade_in, whole.fade_out), (10_000, 20_000));
        let right = p.run(Split { clip, at: p.at(100) }).unwrap().unwrap();
        assert_eq!(p.clip(clip).sound, Sound { volume: 500, fade_in: 10_000, fade_out: 0 });
        assert_eq!(p.clip(right).sound, Sound { volume: 500, fade_in: 0, fade_out: 20_000 });
        assert_eq!(only(&p), whole);
        // Heard apart as soon as they differ.
        p.run(SetSound { clip: right, sound: Sound { volume: 400, ..FULL } }).unwrap();
        assert_eq!(segments(&p).len(), 2);
        p.run(SetSound { clip: right, sound: Sound { volume: 500, fade_in: 1, fade_out: 0 } }).unwrap();
        assert_eq!(segments(&p).len(), 2);
    }

    #[test]
    fn fades_longer_than_the_clip_share_it() {
        let (mut p, clip) = film(fps(30));
        p.run(SetSound { clip, sound: Sound { volume: 1000, fade_in: 48_000, fade_out: 144_000 } }).unwrap();
        p.run(TrimEnd { clip, at: p.at(67) }).unwrap();
        let s = only(&p);
        assert_eq!((s.len, s.fade_in, s.fade_out), (96_000, 24_000, 72_000));
        // They are back once there is room.
        p.run(TrimEnd { clip, at: p.at(207) }).unwrap();
        assert_eq!((only(&p).fade_in, only(&p).fade_out), (48_000, 144_000));
        p.run(SetSound { clip, sound: Sound { volume: 1000, fade_in: -5, fade_out: i64::MAX } }).unwrap();
        assert_eq!(p.clip(clip).sound, Sound { volume: 1000, fade_in: 0, fade_out: 480_000 });
    }

    #[test]
    fn a_fade_and_a_transition_meet_at_a_cut() {
        let (mut p, clip) = film(fps(30));
        let right = p.run(Split { clip, at: p.at(107) }).unwrap().unwrap();
        p.run(TrimStart { clip: right, at: p.at(127) }).unwrap();
        let track = p.track_of(clip);
        p.run(MoveClip { clip: right, track, at: p.at(107) }).unwrap();
        let transition = Some(Transition { kind: TransitionKind::Blur, len: 10 });
        p.run(SetTransition { clip: right, transition }).unwrap();
        let fades = |p: &Project| (segments(p)[0].fade_out, segments(p)[1].fade_in);
        assert_eq!(fades(&p), (16_000, 16_000));
        // A longer one of its own goes on to the end of the transition; a shorter one is no more.
        p.run(SetSound { clip, sound: Sound { fade_out: 48_000, ..FULL } }).unwrap();
        p.run(SetSound { clip: right, sound: Sound { fade_in: 1600, ..FULL } }).unwrap();
        assert_eq!(fades(&p), (48_000 + 8000, 16_000));
    }

    #[test]
    fn a_split_clip_sounds_the_same_at_any_speed() {
        for rate in FrameRate::PRESETS {
            for speed in [100, 333, 1500, 4000] {
                let (mut p, mut clip) = film(rate);
                p.run(TrimStart { clip, at: p.at(20) }).unwrap();
                p.run(SetSpeed { clip, speed }).unwrap();
                let whole = only(&p);
                assert_eq!((whole.speed, whole.start), (speed, p.at(20)));
                assert_eq!((whole.source_in, whole.lead), (p.at(13), 0));
                for f in [31, 32, 45, 52] {
                    clip = p.run(Split { clip, at: p.at(f) }).unwrap().unwrap();
                }
                assert_eq!(only(&p), whole, "{rate:?} at {speed}");
                // What is left after the first pieces goes on in the middle of it.
                p.run(TrimStart { clip, at: p.at(54) }).unwrap();
                let rest = *segments(&p).last().unwrap();
                assert_eq!((rest.source_in, rest.lead), (p.at(13), p.at(54) - p.at(20)));
            }
        }
    }

    #[test]
    fn a_transition_reaches_into_sound_at_its_own_speed() {
        let (mut p, clip) = film(fps(30));
        // 40 source frames are cut off the end of the first and the start of the second.
        let right = p.run(Split { clip, at: p.at(157) }).unwrap().unwrap();
        p.run(TrimEnd { clip, at: p.at(117) }).unwrap();
        p.run(TrimStart { clip: right, at: p.at(197) }).unwrap();
        p.run(SetSpeed { clip, speed: 2000 }).unwrap();
        p.run(SetSpeed { clip: right, speed: 500 }).unwrap();
        let track = p.track_of(clip);
        p.run(MoveClip { clip: right, track, at: p.at(62) }).unwrap();
        let transition = Some(Transition { kind: TransitionKind::Blur, len: 20 });
        p.run(SetTransition { clip: right, transition }).unwrap();
        let [a, b] = segments(&p)[..] else { panic!() };
        assert_eq!((a.start, a.end(), a.fade_out), (p.at(7), p.at(72), 20 * 1600));
        assert_eq!((b.start, b.lead, b.fade_in), (p.at(52), -10 * 1600, 20 * 1600));
        // Without anything to spare it ends with the clip.
        p.run(TrimEnd { clip: right, at: i64::MAX / 2 }).unwrap();
        let still = p.add_asset(Kind::Image, 0);
        let end = p.at(p.clip(right).end());
        let still = p.put(still, track, end);
        p.run(SetTransition { clip: still, transition }).unwrap();
        assert_eq!(segments(&p)[1].end(), end);
    }

    #[test]
    fn detached_sound_is_heard_where_it_was() {
        for rate in FrameRate::PRESETS {
            for speed in [1000, 333, 2500] {
                let (mut p, clip) = film(rate);
                p.run(TrimStart { clip, at: p.at(20) }).unwrap();
                p.run(SetSpeed { clip, speed }).unwrap();
                p.run(TrimStart { clip, at: p.at(25) }).unwrap();
                p.run(TrimEnd { clip, at: p.at(60) }).unwrap();
                let sound = Sound { volume: 700, fade_in: 2000, fade_out: 3000 };
                p.run(SetSound { clip, sound }).unwrap();
                let before = only(&p);
                let detached = p.run(DetachSound { clip }).unwrap().unwrap();
                let after = only(&p);
                assert_eq!(p.clip(detached).sound, sound);
                assert_eq!(p.clip(clip).sound.volume, 0);
                assert_eq!(
                    after,
                    Segment { clip: detached, asset: after.asset, ..before },
                    "{rate:?} {speed}"
                );
                let (video, audio) = (p.asset(before.asset).unwrap(), p.asset(after.asset).unwrap());
                assert_eq!(
                    (&audio.uri, audio.kind, audio.duration_us),
                    (&video.uri, Kind::Audio, video.duration_us)
                );
            }
        }
    }

    #[test]
    fn sound_can_be_detached_to_the_very_end() {
        for rate in FrameRate::PRESETS {
            for duration in [1_000_000, 2_345_678, 3_336_667] {
                for speed in [100, 700, 1000, 1300] {
                    let mut p = project(rate);
                    let v = p.add_asset(Kind::Video, duration);
                    let clip =
                        p.run(InsertMedia { asset: v, track: None, at: 0, over: false }).unwrap().unwrap();
                    p.run(SetSpeed { clip, speed }).unwrap();
                    let before = only(&p);
                    p.run(DetachSound { clip }).unwrap();
                    let after = only(&p);
                    let missing = before.len - after.len;
                    // The last picture may last longer than the file.
                    let most = (p.at(1) + 1) * (1000 + 1000 * 1000 / i64::from(speed)) / 1000;
                    assert_eq!(after.start, before.start);
                    assert!((0..=most).contains(&missing), "{rate:?} {duration} {speed}: {missing}");
                }
            }
        }
    }

    #[test]
    fn detached_sounds_share_a_file_and_find_a_track() {
        let (mut p, clip) = film(fps(30));
        let right = p.run(Split { clip, at: p.at(57) }).unwrap().unwrap();
        let locked = p.add_track(Kind::Audio);
        p.run(SetTrack { track: locked, flag: TrackFlag::Locked, on: true }).unwrap();
        let a = p.run(DetachSound { clip }).unwrap().unwrap();
        let b = p.run(DetachSound { clip: right }).unwrap().unwrap();
        assert_eq!(p.assets.len(), 2);
        assert_eq!(p.track_of(a), p.track_of(b));
        assert_ne!(p.track_of(a), locked);
        assert_eq!(p.clip(a).end(), p.clip(b).start);
        assert_eq!(segments(&p).len(), 1, "still seamless");
        // Once more, for when the first was deleted. It is on another track, as this one is full.
        let again = p.run(DetachSound { clip }).unwrap().unwrap();
        assert_eq!(p.clip(again).sound.volume, 1000, "to be heard");
        assert_ne!(p.track_of(again), p.track_of(a));
    }

    #[test]
    fn detached_sound_follows_its_picture() {
        let (mut p, clip) = film(ntsc());
        p.run(SetMagnet { on: true }).unwrap();
        let right = p.run(Split { clip, at: p.at(57) }).unwrap().unwrap();
        let sound = p.run(DetachSound { clip: right }).unwrap().unwrap();
        p.run(TrimEnd { clip, at: p.at(30) }).unwrap();
        assert_eq!(p.clip(sound).start, p.at(p.clip(right).start));
    }

    #[test]
    fn sound_stays_when_the_rate_changes() {
        let (mut p, clip) = film(fps(30));
        let sound = Sound { volume: 700, fade_in: 2000, fade_out: 3000 };
        p.run(SetSound { clip, sound }).unwrap();
        let composition = Composition::new(1920, 1080, fps(60)).unwrap();
        p.run(UpdateComposition { composition }).unwrap();
        assert_eq!(p.clip(clip).sound, sound);
    }
}
