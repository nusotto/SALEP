//! What to draw and what to play at a given moment. Preview and export both work from this.

use crate::model::{Clip, Content, Kind, Placement, Project, TextStyle, Track};
use crate::time::FrameRate;

#[derive(Clone, Debug, PartialEq)]
pub struct Layer {
    pub clip: u32,
    pub source: LayerSource,
    pub placement: Placement,
}

#[derive(Clone, Debug, PartialEq)]
pub enum LayerSource {
    /// Show the newest source frame due at `target_us`.
    Video {
        asset: u32,
        target_us: i64,
    },
    Image {
        asset: u32,
    },
    Text(TextStyle),
}

/// The visible layers of a project frame, bottom to top.
pub fn layers(p: &Project, frame: i64) -> Vec<Layer> {
    let mut layers = Vec::new();
    for track in p.tracks.iter().filter(|t| t.visible && t.kind != Kind::Audio) {
        let next = track.clips.partition_point(|c| c.start <= frame);
        let Some(clip) = next.checked_sub(1).map(|i| &track.clips[i]).filter(|c| frame < c.end()) else {
            continue;
        };
        layers.extend(layer(p, clip, frame));
    }
    layers
}

fn layer(p: &Project, clip: &Clip, frame: i64) -> Option<Layer> {
    let source = match &clip.content {
        Content::Text { style } => LayerSource::Text(style.clone()),
        Content::Media { asset } => match p.asset(*asset)?.kind {
            Kind::Video => {
                LayerSource::Video { asset: *asset, target_us: source_time(p.rate(), clip, frame) }
            }
            Kind::Image => LayerSource::Image { asset: *asset },
            _ => return None,
        },
    };
    Some(Layer { clip: clip.id, source, placement: clip.placement })
}

fn source_time(rate: FrameRate, clip: &Clip, frame: i64) -> i64 {
    rate.frame_to_us(clip.source_in + frame - clip.start)
}

/// The first frames of the clips that start within the next `within` frames, so that their
/// pictures can be ready in time.
pub fn upcoming(p: &Project, frame: i64, within: i64) -> Vec<Layer> {
    let mut soon = Vec::new();
    for track in p.tracks.iter().filter(|t| t.visible && t.kind != Kind::Audio) {
        let next = track.clips.partition_point(|c| c.start <= frame);
        let clips = track.clips[next..].iter().take_while(|c| c.start <= frame + within);
        soon.extend(clips.filter_map(|c| layer(p, c, c.start)));
    }
    soon
}

/// A rectangle in canvas pixels.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Quad {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

impl Quad {
    /// Divides the size around the same centre, for pictures drawn finer than they are shown.
    pub fn shrink(self, by: u32) -> Self {
        let (w, h) = (self.w / by as f32, self.h / by as f32);
        Self { x: self.x + (self.w - w) / 2.0, y: self.y + (self.h - h) / 2.0, w, h }
    }
}

/// Fits a picture inside the canvas, then applies the clip's own placement.
pub fn fit(canvas: (u32, u32), content: (u32, u32), rotation: u16, placement: Placement) -> Quad {
    let (w, h) = if rotation % 180 == 90 { (content.1, content.0) } else { content };
    let (w, h) = (w.max(1) as f32, h.max(1) as f32);
    let scale = (canvas.0 as f32 / w).min(canvas.1 as f32 / h);
    centred(canvas, w * scale, h * scale, placement)
}

/// Places a picture that is already at canvas scale, such as rendered text.
pub fn place(canvas: (u32, u32), size: (u32, u32), placement: Placement) -> Quad {
    centred(canvas, size.0 as f32, size.1 as f32, placement)
}

fn centred(canvas: (u32, u32), w: f32, h: f32, p: Placement) -> Quad {
    let (w, h) = (w * p.scale as f32 / 1000.0, h * p.scale as f32 / 1000.0);
    let x = canvas.0 as f32 * p.x as f32 / 1000.0 - w / 2.0;
    let y = canvas.1 as f32 * p.y as f32 / 1000.0 - h / 2.0;
    Quad { x, y, w, h }
}

/// A stretch of sound, in samples.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Segment {
    pub clip: u32,
    pub asset: u32,
    pub start: i64,
    pub len: i64,
    pub source_in: i64,
}

impl Segment {
    pub fn end(&self) -> i64 {
        self.start + self.len
    }
}

/// Everything audible: sound clips and the sound of video clips, without muted tracks. Clips that
/// continue each other, as after a split, come back as one segment.
pub fn segments(p: &Project) -> Vec<Segment> {
    let mut all = Vec::new();
    for track in p.tracks.iter().filter(|t| !t.muted) {
        let first = all.len();
        for clip in &track.clips {
            let Some(segment) = sound_of(p, track, clip) else { continue };
            match all[first..].last_mut() {
                Some(last) if continues(last, &segment) => last.len += segment.len,
                _ => all.push(segment),
            }
        }
    }
    all
}

fn continues(a: &Segment, b: &Segment) -> bool {
    a.asset == b.asset && a.end() == b.start && a.source_in + a.len == b.source_in
}

fn sound_of(p: &Project, track: &Track, clip: &Clip) -> Option<Segment> {
    let Content::Media { asset: id } = clip.content else { return None };
    let asset = p.asset(id)?;
    let (start, end) = (p.to_sample(track, clip.start), p.to_sample(track, clip.end()));
    let source_in = match asset.kind {
        Kind::Audio => clip.source_in,
        // Measured from where the source would begin on the timeline, so that the pieces of a
        // split clip agree on every sample.
        Kind::Video if asset.has_audio => start - p.rate().frame_to_sample(clip.start - clip.source_in),
        _ => return None,
    };
    Some(Segment { clip: clip.id, asset: id, start, len: end - start, source_in })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::edit::{Command::*, TrackFlag};
    use crate::model::Kind;
    use crate::testkit::*;

    #[test]
    fn layers_follow_track_order() {
        let mut p = project(ntsc());
        let v = p.add_asset(Kind::Video, 5_000_000);
        let i = p.add_asset(Kind::Image, 0);
        let clip = p.run(InsertMedia { asset: v, track: None, at: 0 }).unwrap().unwrap();
        p.run(TrimStart { clip, at: p.at(3) }).unwrap();
        let pic = p.run(InsertMedia { asset: i, track: None, at: 0 }).unwrap().unwrap();
        let title = p.run(InsertText { style: style("t"), track: None, at: 0 }).unwrap().unwrap();
        let ids = |p: &Project, f| layers(p, f).iter().map(|l| l.clip).collect::<Vec<_>>();
        assert_eq!(ids(&p, 2), [pic, title]);
        assert_eq!(ids(&p, 10), [clip, pic, title]);
        p.run(MoveTrack { track: p.track_of(title), to: 0 }).unwrap();
        assert_eq!(ids(&p, 10), [title, clip, pic]);
        // Frame 10 of the timeline shows frame 10 of the source: three were cut, three are empty.
        let LayerSource::Video { asset, target_us } = layers(&p, 10)[1].source.clone() else { panic!() };
        assert_eq!((asset, target_us), (v, 333_666));
        p.run(SetTrack { track: p.track_of(pic), flag: TrackFlag::Visible, on: false }).unwrap();
        assert_eq!(ids(&p, 10), [title, clip]);
        p.run(SetTrack { track: p.track_of(clip), flag: TrackFlag::Muted, on: true }).unwrap();
        assert_eq!(ids(&p, 10), [title, clip], "mute is about sound only");
        assert!(ids(&p, 5000).is_empty());
    }

    #[test]
    fn clip_end_is_exclusive() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 1_000_000);
        let t = p.add_track(Kind::Video);
        let (a, b) = (p.put(v, t, 0), p.put(v, t, p.at(30)));
        assert_eq!(layers(&p, 29)[0].clip, a);
        assert_eq!(layers(&p, 30)[0].clip, b);
        assert_eq!(layers(&p, 60), []);
    }

    #[test]
    fn upcoming_lists_the_next_cuts() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 1_000_000);
        let t = p.add_track(Kind::Video);
        p.put(v, t, 0);
        let b = p.put(v, t, p.at(30));
        p.run(TrimStart { clip: b, at: p.at(36) }).unwrap();
        let i = p.add_asset(Kind::Image, 0);
        let still = p.add_track(Kind::Image);
        let c = p.put(i, still, p.at(34));
        let clips = |frame, within| upcoming(&p, frame, within).iter().map(|l| l.clip).collect::<Vec<_>>();
        assert!(clips(10, 15).is_empty());
        assert_eq!(clips(21, 15), [b, c]);
        assert_eq!(clips(34, 15), [b]);
        assert!(clips(36, 15).is_empty());
        // Ready for its first frame, which is not the first one of the file.
        assert_eq!(upcoming(&p, 35, 1)[0].source, LayerSource::Video { asset: v, target_us: 200_000 });
    }

    #[test]
    fn portrait_video_fits_upright() {
        let whole = Placement::default();
        assert_eq!(fit((1080, 1920), (1920, 1080), 90, whole), Quad { x: 0.0, y: 0.0, w: 1080.0, h: 1920.0 });
        assert_eq!(fit((1920, 1080), (1920, 1080), 0, whole), Quad { x: 0.0, y: 0.0, w: 1920.0, h: 1080.0 });
        // A portrait clip on a landscape canvas keeps its shape between two bars.
        assert_eq!(
            fit((1920, 1080), (1920, 1080), 270, whole),
            Quad { x: 656.25, y: 0.0, w: 607.5, h: 1080.0 }
        );
        let corner = Placement { x: 250, y: 250, scale: 500 };
        assert_eq!(fit((1920, 1080), (640, 360), 0, corner), Quad { x: 0.0, y: 0.0, w: 960.0, h: 540.0 });
    }

    #[test]
    fn text_keeps_its_own_size() {
        let q = place((1000, 1000), (300, 100), Placement { x: 500, y: 900, scale: 1000 });
        assert_eq!(q, Quad { x: 350.0, y: 850.0, w: 300.0, h: 100.0 });
        let fine = place((1000, 1000), (600, 200), Placement { x: 500, y: 900, scale: 1000 });
        assert_eq!(fine.shrink(2), q, "drawn with twice the detail, it looks the same");
    }

    #[test]
    fn split_video_sound_is_one_seamless_segment() {
        for rate in FrameRate::PRESETS {
            let mut p = project(rate);
            let v = p.add_asset(Kind::Video, 10_000_000);
            let t = p.add_track(Kind::Video);
            let mut clip = p.put(v, t, p.at(7));
            p.run(TrimStart { clip, at: p.at(11) }).unwrap();
            let whole = segments(&p);
            for f in [50, 51, 88, 149] {
                clip = p.run(Split { clip, at: p.at(f) }).unwrap().unwrap();
            }
            assert_eq!(segments(&p), whole);
            assert_eq!(whole.len(), 1);
            assert_eq!(whole[0].start, p.at(11));
        }
    }

    #[test]
    fn sound_follows_mute_and_ignores_visibility() {
        let mut p = project(fps(30));
        let v = p.add_asset(Kind::Video, 1_000_000);
        let a = p.add_asset(Kind::Audio, 1_000_000);
        let i = p.add_asset(Kind::Image, 0);
        let clip = p.run(InsertMedia { asset: v, track: None, at: p.at(3) }).unwrap().unwrap();
        let sound = p.run(InsertMedia { asset: a, track: None, at: 0 }).unwrap().unwrap();
        p.run(InsertMedia { asset: i, track: None, at: 0 }).unwrap();
        let ids = |p: &Project| segments(p).iter().map(|s| s.clip).collect::<Vec<_>>();
        assert_eq!(ids(&p), [sound, clip]);
        assert_eq!((segments(&p)[1].start, segments(&p)[1].len), (4800, 48_000));
        p.run(SetTrack { track: p.track_of(clip), flag: TrackFlag::Visible, on: false }).unwrap();
        assert_eq!(ids(&p), [sound, clip]);
        p.run(SetTrack { track: p.track_of(clip), flag: TrackFlag::Muted, on: true }).unwrap();
        assert_eq!(ids(&p), [sound]);
    }
}
