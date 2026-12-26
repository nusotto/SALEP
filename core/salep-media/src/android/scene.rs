//! Turns a project frame into pixels. The preview and the export both draw through this.

use std::ffi::c_void;
use std::os::fd::{FromRawFd, OwnedFd};
use std::ptr::{null, null_mut};
use std::sync::{Arc, Weak};
use std::time::Duration;

use glow::HasContext;
use ndk_sys::AHardwareBuffer;
use salep_core::model::{Content, Project, TextStyle};
use salep_core::plan::{fit, layers, place, upcoming, Arrival, Drawn, Layer, LayerSource};
use salep_core::pose::Pose;
use salep_core::transition::TransitionKind;

use super::background::{arrived, in_background, Loading, LEAVING};
use super::still;
use super::sys::log;
use super::video::{Image, VideoDecoder};
use super::window::Window;
use crate::compositor::{cut, uv_for, Compositor, Crop, DrawItem, Passing, Picture, EXTERNAL, WHOLE};
use crate::egl::{Gpu, Screen};
use crate::quality::{picture_side, picture_side_on};
use crate::stale::spare;
use crate::{Error, Host, Pixels, Result};

/// Phones promise about this many video decoders at once.
const MAX_VIDEOS: usize = 6;
const MAX_PICTURES: usize = 8;
/// How many of either are opened at once. A fast finger passes more clips than that, and what it
/// has started has to be finished.
const MAX_LOADING: usize = 3;
/// How many decoders stay open that no clip needs now. The next one may go on with them, but they
/// take a lot of memory.
const MAX_IDLE: usize = 2;
/// How long before it comes into the picture a clip gets ready.
const LOOK_AHEAD_US: i64 = 1_000_000;

type EglImage = *mut c_void;

/// Extension functions that connect decoders and encoders to the GPU.
struct Bridge {
    client_buffer: unsafe extern "system" fn(*const AHardwareBuffer) -> *mut c_void,
    create_image:
        unsafe extern "system" fn(*mut c_void, *mut c_void, u32, *mut c_void, *const i32) -> EglImage,
    destroy_image: unsafe extern "system" fn(*mut c_void, EglImage) -> u32,
    texture_from_image: unsafe extern "system" fn(u32, EglImage),
    presentation_time: unsafe extern "system" fn(*mut c_void, *mut c_void, i64) -> u32,
    create_sync: unsafe extern "system" fn(*mut c_void, u32, *const i32) -> *mut c_void,
    destroy_sync: unsafe extern "system" fn(*mut c_void, *mut c_void) -> u32,
    fence: unsafe extern "system" fn(*mut c_void, *mut c_void) -> i32,
}

impl Bridge {
    fn new(gpu: &Gpu) -> Result<Self> {
        unsafe {
            Ok(Self {
                client_buffer: gpu.function("eglGetNativeClientBufferANDROID")?,
                create_image: gpu.function("eglCreateImageKHR")?,
                destroy_image: gpu.function("eglDestroyImageKHR")?,
                texture_from_image: gpu.function("glEGLImageTargetTexture2DOES")?,
                presentation_time: gpu.function("eglPresentationTimeANDROID")?,
                create_sync: gpu.function("eglCreateSyncKHR")?,
                destroy_sync: gpu.function("eglDestroySyncKHR")?,
                fence: gpu.function("eglDupNativeFenceFDANDROID")?,
            })
        }
    }
}

/// A picture from a decoder, bound to a texture.
struct Shown {
    image: Image,
    egl_image: EglImage,
    crop: Crop,
    buffer: (u32, u32),
}

/// As long as this is kept, a decoder may take its time to get to its place in the background. After
/// that it comes as it is.
type Leisure = Arc<()>;

enum Decoder {
    Loading(Loading<(VideoDecoder, Option<Image>)>, Option<Leisure>),
    Ready(VideoDecoder),
    Failed,
}

/// A decoder and the picture it produced last, kept for one clip.
struct Video {
    asset: u32,
    clip: u32,
    decoder: Decoder,
    texture: glow::Texture,
    shown: Option<Shown>,
    used: u64,
    /// It has not been in the picture yet, so nobody misses it if it cannot be had.
    ahead: bool,
}

impl Video {
    fn loading(&self) -> bool {
        matches!(self.decoder, Decoder::Loading(..))
    }

    fn hurry(&mut self) {
        if let Decoder::Loading(_, leisure) = &mut self.decoder {
            *leisure = None;
        }
    }
}

#[derive(PartialEq)]
enum Subject {
    /// With how many pixels its longer side may have.
    Picture(u32, u32),
    /// The canvas it is for, how much finer than that, and after how many letters it breaks off.
    Text(TextStyle, (u32, u32), u32, Option<u32>),
}

enum Texture {
    Loading(Loading<Pixels>),
    /// With its size, and how much finer it is than the canvas, which only counts for text.
    Ready(glow::Texture, (u32, u32), f32),
    Failed,
}

struct Still {
    subject: Subject,
    texture: Texture,
    used: u64,
}

impl Still {
    fn loading(&self) -> bool {
        matches!(self.texture, Texture::Loading(_))
    }
}

/// Belongs to the thread that made it.
pub struct Scene {
    host: Arc<dyn Host>,
    videos: Vec<Video>,
    stills: Vec<Still>,
    /// Counts drawn frames, to tell what has not been needed for longest.
    now: u64,
    /// How many pixels of the screen lie on one of the canvas.
    zoom: f32,
    /// How many pixels a picture may have on its longer side.
    side: u32,
    /// Pictures need not be any finer than what the screen shows of them.
    for_screen: bool,
    /// What went wrong with a clip that should be in the picture.
    trouble: Option<Error>,
    /// There was no time to wait for something that belongs in the picture.
    unready: bool,
    bridge: Bridge,
    compositor: Compositor,
    gpu: Gpu,
}

impl Scene {
    /// Draws for a screen, which may be smaller than the film.
    pub fn for_screen(host: Arc<dyn Host>) -> Result<Self> {
        let mut scene = Self::new(host)?;
        scene.for_screen = true;
        Ok(scene)
    }

    pub fn new(host: Arc<dyn Host>) -> Result<Self> {
        let gpu = Gpu::new()?;
        Ok(Self {
            host,
            videos: Vec::new(),
            stills: Vec::new(),
            now: 0,
            zoom: 1.0,
            side: 0,
            for_screen: false,
            trouble: None,
            unready: false,
            bridge: Bridge::new(&gpu)?,
            compositor: Compositor::new(gpu.gl().clone())?,
            gpu,
        })
    }

    // --- Where to ---

    pub fn open(&self, window: &Window) -> Result<Screen> {
        let screen = unsafe { self.gpu.open(window.as_ptr().cast()) }?;
        self.gpu.target(Some(&screen))?;
        Ok(screen)
    }

    pub fn close(&self, screen: Screen) {
        self.gpu.close(screen);
    }

    /// Hands the drawn frame over, for an encoder with the time it belongs to.
    pub fn show(&self, screen: &Screen, time_ns: Option<i64>) -> Result<()> {
        if let Some(ns) = time_ns {
            unsafe { (self.bridge.presentation_time)(self.gpu.display_ptr(), Gpu::screen_ptr(screen), ns) };
        }
        self.gpu.show(screen)
    }

    // --- What ---

    /// Why the last frame was drawn without a clip that belongs in it.
    pub fn trouble(&mut self) -> Option<Error> {
        self.trouble.take()
    }

    fn report(&mut self, clip: u32, e: Error) {
        log(&format!("clip {clip}: {e}"));
        self.trouble = Some(e);
    }

    /// Draws a project frame, waiting for whatever is not decoded yet. As soon as `go_on` says no,
    /// it makes do with what is there. Returns whether that is a picture at all.
    pub fn draw(&mut self, p: &Project, frame: i64, viewport: (u32, u32), go_on: &dyn Fn() -> bool) -> bool {
        self.now += 1;
        self.unready = false;
        let canvas = p.composition.size();
        self.zoom = viewport.0 as f32 / canvas.0 as f32;
        let side = if self.for_screen { picture_side_on(viewport, canvas) } else { picture_side(canvas) };
        if side != self.side {
            self.side = side;
            self.drop_stills(|s| matches!(s.subject, Subject::Picture(..)));
        }
        let tracks = layers(p, frame);
        let on_screen: Vec<u32> = tracks.iter().flat_map(Drawn::layers).map(|l| l.clip).collect();
        let mut pictures = Vec::new();
        for track in &tracks {
            match track {
                Drawn::One(layer) => {
                    pictures.extend(self.item(p, layer, canvas, &on_screen, go_on).map(Picture::One));
                }
                Drawn::Passing { from, to, kind, at } => {
                    self.prepare(*kind);
                    let from = self.item(p, from, canvas, &on_screen, go_on);
                    let to = self.item(p, to, canvas, &on_screen, go_on);
                    pictures.push(Picture::Passing(Passing { from, to, kind: *kind, at: *at }));
                }
            }
        }
        if !self.unready {
            self.compositor.draw(canvas, viewport, p.composition.background(), &pictures);
        }
        !self.unready
    }

    /// Asks again and again until `there` says yes, or `go_on` no.
    fn wait(&mut self, go_on: &dyn Fn() -> bool, there: impl Fn(&mut Self) -> bool) -> bool {
        const MOMENT: Duration = Duration::from_millis(5);
        while !there(self) {
            if !go_on() {
                self.unready = true;
                return false;
            }
            std::thread::sleep(MOMENT);
        }
        true
    }

    fn prepare(&self, kind: TransitionKind) {
        if let Err(e) = self.compositor.prepare(kind) {
            log(&format!("transition {kind:?}: {e}"));
        }
    }

    /// Gets the clips ready that come into the picture soon, while the film `runs`, and gives up
    /// what is not needed for that.
    pub fn look_ahead(&mut self, p: &Project, frame: i64, runs: bool) {
        let within = if runs { p.rate().us_to_frames(LOOK_AHEAD_US) } else { 0 };
        let (now, soon) = (layers(p, frame), upcoming(p, frame, within));
        let now = now.iter().flat_map(Drawn::layers);
        let needed: Vec<u32> = now.chain(soon.iter().map(|a| &a.layer)).map(|l| l.clip).collect();
        // The clips that have a decoder, or that the one of the clip before goes on to.
        let mut served: Vec<_> = self.videos.iter().map(|v| (v.asset, v.clip)).collect();
        for Arrival { layer, kind, follows, .. } in soon {
            if let Some(kind) = kind {
                self.prepare(kind);
            }
            match layer.source {
                LayerSource::Video { asset, target_us } => {
                    if !follows.is_some_and(|before| served.contains(&(asset, before))) {
                        self.send_ahead(p, asset, layer.clip, target_us, &needed);
                    }
                    served.push((asset, layer.clip));
                }
                LayerSource::Image { asset } => {
                    self.still(p, Subject::Picture(asset, self.side), &|| false);
                }
                LayerSource::Text(style) => {
                    let subject = text(style, p.composition.size(), &layer.pose, self.zoom);
                    self.still(p, subject, &|| false);
                }
            }
        }
        self.under_way(&needed);
        let idle = |(_, v): &(usize, &Video)| !v.loading() && !needed.contains(&v.clip);
        let kept = |(i, v): (usize, &Video)| (i, v.used, false);
        while let Some(i) = spare(self.videos.iter().enumerate().filter(idle).map(kept), MAX_IDLE + 1) {
            self.drop_video(i);
        }
    }

    /// Forgets what the project no longer has, and tries again what failed before.
    pub fn refresh(&mut self, p: &Project) {
        let clips = || p.tracks.iter().flat_map(|t| &t.clips);
        let uses = |id: u32| clips().any(|c| matches!(c.content, Content::Media { asset } if asset == id));
        self.drop_videos(|v| !uses(v.asset) || matches!(v.decoder, Decoder::Failed));
        self.drop_stills(|s| {
            matches!(s.texture, Texture::Failed)
                || match &s.subject {
                    Subject::Picture(asset, _) => !uses(*asset),
                    Subject::Text(text, ..) => {
                        !clips().any(|c| matches!(&c.content, Content::Text { style } if style == text))
                    }
                }
        });
    }

    /// Gives every decoder back to the system, which takes until [`LEAVING`] is done.
    pub fn clear(&mut self) {
        self.drop_videos(|_| true);
        self.drop_stills(|_| true);
    }

    fn item(
        &mut self,
        p: &Project,
        layer: &Layer,
        canvas: (u32, u32),
        on_screen: &[u32],
        go_on: &dyn Fn() -> bool,
    ) -> Option<DrawItem> {
        let Layer { pose, crop, mirror, .. } = *layer;
        let opacity = pose.opacity;
        match &layer.source {
            LayerSource::Video { asset, target_us } => {
                let i = self.video(p, *asset, layer.clip, *target_us, on_screen, go_on)?;
                let v = &self.videos[i];
                let Decoder::Ready(decoder) = &v.decoder else { return None };
                let Some(shown) = &v.shown else {
                    self.trouble = Some(Error::new("a video without pictures"));
                    return None;
                };
                let (l, t, r, b) = shown.crop;
                let size = ((r - l) as u32, (b - t) as u32);
                Some(DrawItem {
                    quad: fit(canvas, size, decoder.rotation, crop, pose),
                    texture: v.texture,
                    external: true,
                    uv: cut(uv_for(shown.crop, shown.buffer, decoder.rotation), crop, mirror),
                    opacity,
                })
            }
            LayerSource::Image { asset } => {
                let (texture, size, _) = self.finished(p, Subject::Picture(*asset, self.side), go_on)?;
                let quad = fit(canvas, size, 0, crop, pose);
                Some(DrawItem { quad, texture, external: false, uv: cut(WHOLE, crop, mirror), opacity })
            }
            LayerSource::Text(style) => {
                let subject = text(style.clone(), canvas, &pose, self.zoom);
                let (texture, size, detail) = self.finished(p, subject, go_on)?;
                // The extra detail does not make it any larger.
                let quad = place(canvas, size, pose).shrink(detail);
                Some(DrawItem { quad, texture, external: false, uv: WHOLE, opacity })
            }
        }
    }

    // --- Video ---

    /// Finds or makes the decoder for a clip and brings it to `target_us`, or as near as there is
    /// time for.
    fn video(
        &mut self,
        p: &Project,
        asset: u32,
        clip: u32,
        target_us: i64,
        on_screen: &[u32],
        go_on: &dyn Fn() -> bool,
    ) -> Option<usize> {
        let i = self
            .nearest(asset, clip, target_us, on_screen)
            .or_else(|| self.own(asset, clip))
            .or_else(|| self.second(asset, on_screen))
            .or_else(|| {
                let room = self.wait(go_on, |scene| scene.room_for_video(on_screen, false));
                room.then(|| self.load_video(p, asset, clip, target_us, false)).flatten()
            })?;
        self.hand_over(i, clip);
        if !self.wait(go_on, |scene| scene.opened(i)) {
            return None;
        }
        // What could not be had ahead of time may be had by now.
        if self.videos[i].ahead && matches!(self.videos[i].decoder, Decoder::Failed) {
            self.drop_video(i);
            return self.video(p, asset, clip, target_us, on_screen, go_on);
        }
        self.videos[i].ahead = false;
        let Decoder::Ready(decoder) = &mut self.videos[i].decoder else { return None };
        let trouble = match decoder.frame(target_us, go_on) {
            Ok(image) => image.and_then(|image| self.put_on_screen(i, image).err()),
            Err(e) => {
                self.videos[i].decoder = Decoder::Failed;
                Some(e)
            }
        };
        if let Some(e) = trouble {
            self.report(clip, e);
        }
        Some(i)
    }

    /// Whether the decoder that was to be opened is there by now, or never will be.
    fn opened(&mut self, i: usize) -> bool {
        let Decoder::Loading(loading, _) = &self.videos[i].decoder else { return true };
        let Some(result) = arrived(loading) else { return false };
        let ready = result.and_then(|(decoder, first)| {
            first.map_or(Ok(()), |image| self.put_on_screen(i, image))?;
            Ok(decoder)
        });
        let Video { clip, ahead, .. } = self.videos[i];
        self.videos[i].decoder = match ready {
            Ok(decoder) => Decoder::Ready(decoder),
            Err(e) => {
                if ahead {
                    log(&format!("clip {clip} is not ready ahead of time: {e}"));
                } else {
                    self.report(clip, e);
                }
                Decoder::Failed
            }
        };
        true
    }

    /// The decoder that is there with the least decoding: that of the clip itself, or one of the same
    /// file that another clip is done with, as after a split.
    fn nearest(&self, asset: u32, clip: u32, target_us: i64, on_screen: &[u32]) -> Option<usize> {
        let free = |v: &Video| v.asset == asset && (v.clip == clip || !on_screen.contains(&v.clip));
        let way = |(i, v): (usize, &Video)| match &v.decoder {
            Decoder::Ready(d) if free(v) => Some((d.way_to(target_us)?, v.clip != clip, i)),
            _ => None,
        };
        self.videos.iter().enumerate().filter_map(way).min().map(|(.., i)| i)
    }

    fn own(&self, asset: u32, clip: u32) -> Option<usize> {
        self.videos.iter().position(|v| v.clip == clip && v.asset == asset)
    }

    /// When a file has two decoders or more, the one that has been idle for longest. To seek with it
    /// is quicker than to open another.
    fn second(&self, asset: u32, needed: &[u32]) -> Option<usize> {
        let busy = |v: &Video| needed.contains(&v.clip) || !matches!(v.decoder, Decoder::Ready(_));
        let of_file = self.videos.iter().enumerate().filter(|(_, v)| v.asset == asset);
        spare(of_file.map(|(i, v)| (i, v.used, busy(v))), 2)
    }

    /// Gives a decoder to a clip. If that had another of its own, the two change places.
    fn hand_over(&mut self, i: usize, clip: u32) {
        let Video { asset, clip: before, .. } = self.videos[i];
        if let Some(own) = self.own(asset, clip) {
            self.videos[own].clip = before;
            self.videos[own].hurry();
        }
        let v = &mut self.videos[i];
        (v.clip, v.used) = (clip, self.now);
        v.hurry();
    }

    /// Gets a decoder to where a clip begins, in the background and if there is room.
    fn send_ahead(&mut self, p: &Project, asset: u32, clip: u32, target_us: i64, needed: &[u32]) {
        if self.under_way(needed) >= MAX_LOADING {
            return;
        }
        let Some(i) = self.own(asset, clip).or_else(|| self.second(asset, needed)) else {
            if self.room_for_video(needed, true) {
                self.load_video(p, asset, clip, target_us, true);
            }
            return;
        };
        let v = &mut self.videos[i];
        v.clip = clip;
        v.decoder = match std::mem::replace(&mut v.decoder, Decoder::Failed) {
            Decoder::Ready(decoder) if decoder.way_to(target_us) != Some(0) => {
                (v.used, v.ahead) = (self.now, true);
                on_the_way(move || Ok(decoder), target_us, true)
            }
            // It is there, or will be soon, or cannot be had.
            decoder => decoder,
        };
    }

    /// Opens a decoder in the background. If that is `ahead` of time it goes to `target_us` as well.
    /// Otherwise it is needed here at once, where the search can be interrupted.
    fn load_video(
        &mut self,
        p: &Project,
        asset: u32,
        clip: u32,
        target_us: i64,
        ahead: bool,
    ) -> Option<usize> {
        let texture = self.compositor.external().map_err(|e| self.report(clip, e)).ok()?;
        let (host, uri) = (self.host.clone(), p.asset(asset).map(|a| a.uri.clone()));
        let open = move || {
            let file = uri.and_then(|uri| host.open(&uri)).ok_or(Error::new("the file cannot be opened"))?;
            VideoDecoder::open(file)
        };
        let decoder = on_the_way(open, target_us, ahead);
        self.videos.push(Video { asset, clip, decoder, texture, shown: None, used: self.now, ahead });
        Some(self.videos.len() - 1)
    }

    /// Takes in the decoders that have got to their places, and tells how many have not. Those that
    /// are not `needed` are to come as they are.
    fn under_way(&mut self, needed: &[u32]) -> usize {
        for i in 0..self.videos.len() {
            if !self.opened(i) && !needed.contains(&self.videos[i].clip) {
                self.videos[i].hurry();
            }
        }
        self.videos.iter().filter(|v| v.loading()).count()
    }

    /// Whether one more decoder can be opened now, after those that have been idle for longest made
    /// room. The clips that are `needed` keep theirs.
    fn room_for_video(&mut self, needed: &[u32], ahead: bool) -> bool {
        let under_way = self.under_way(needed);
        let needed = |v: &Video| needed.contains(&v.clip);
        let kept = |(i, v): (usize, &Video)| (i, v.used, needed(v) || v.loading());
        while let Some(i) = spare(self.videos.iter().enumerate().map(kept), MAX_VIDEOS) {
            self.drop_video(i);
        }
        let closing = LEAVING.count();
        // A clip that is due does with one more if none will go.
        let none_will = closing == 0 && self.videos.iter().all(|v| needed(v) || !v.loading());
        under_way < MAX_LOADING && (self.videos.len() + closing < MAX_VIDEOS || !ahead && none_will)
    }

    fn put_on_screen(&mut self, i: usize, image: Image) -> Result<()> {
        const NATIVE_BUFFER: u32 = 0x3140;
        const PRESERVED: [i32; 3] = [0x30D2, 1, 0x3038];
        let (crop, buffer) = image.layout()?;
        let display = self.gpu.display_ptr();
        let egl_image = unsafe {
            let client = (self.bridge.client_buffer)(image.buffer()?);
            (self.bridge.create_image)(display, null_mut(), NATIVE_BUFFER, client, PRESERVED.as_ptr())
        };
        if egl_image.is_null() {
            return Err(Error::new("the GPU cannot read this picture"));
        }
        let texture = self.videos[i].texture;
        unsafe {
            self.gpu.gl().bind_texture(EXTERNAL, Some(texture));
            (self.bridge.texture_from_image)(EXTERNAL, egl_image);
        }
        let last = self.videos[i].shown.replace(Shown { image, egl_image, crop, buffer });
        if let Some(last) = last {
            self.give_back(last);
        }
        Ok(())
    }

    /// Returns a picture to its decoder without waiting for the GPU to finish reading it.
    fn give_back(&self, shown: Shown) {
        const NATIVE_FENCE: u32 = 0x3144;
        let display = self.gpu.display_ptr();
        unsafe {
            (self.bridge.destroy_image)(display, shown.egl_image);
            let sync = (self.bridge.create_sync)(display, NATIVE_FENCE, null());
            self.gpu.gl().flush();
            let fence = if sync.is_null() { -1 } else { (self.bridge.fence)(display, sync) };
            if !sync.is_null() {
                (self.bridge.destroy_sync)(display, sync);
            }
            if fence >= 0 {
                shown.image.release(OwnedFd::from_raw_fd(fence));
            } else {
                self.gpu.gl().finish();
            }
        }
    }

    fn drop_videos(&mut self, unwanted: impl Fn(&Video) -> bool) {
        while let Some(i) = self.videos.iter().position(&unwanted) {
            self.drop_video(i);
        }
    }

    fn drop_video(&mut self, i: usize) {
        let Video { decoder, texture, shown, .. } = self.videos.swap_remove(i);
        if let Some(shown) = shown {
            self.give_back(shown);
        }
        self.compositor.delete(texture);
        LEAVING.run(move || {
            if let Decoder::Loading(result, leisure) = decoder {
                drop(leisure);
                // It has to come before it can go.
                drop(result.recv());
            }
        });
    }

    // --- Pictures and text ---

    /// Finds a picture or begins to load it, if there is time to wait for room.
    fn still(&mut self, p: &Project, subject: Subject, go_on: &dyn Fn() -> bool) -> Option<usize> {
        if let Some(i) = self.stills.iter().position(|s| s.subject == subject) {
            self.stills[i].used = self.now;
            return Some(i);
        }
        // Text is drawn at once, so it only needs the room.
        let loads = matches!(subject, Subject::Picture(..));
        if !self.wait(go_on, |scene| scene.room_for_still() || !loads) {
            return None;
        }
        let host = self.host.clone();
        let texture = match &subject {
            &Subject::Picture(asset, side) => {
                let uri = p.asset(asset).map(|a| a.uri.clone());
                Texture::Loading(in_background(move || {
                    let file =
                        uri.and_then(|uri| host.open(&uri)).ok_or(Error::new("the file cannot be opened"))?;
                    still::decode(&file, side)
                }))
            }
            Subject::Text(style, canvas, scale, letters) => match host.text(style, *canvas, *scale, *letters)
            {
                Some(text) => self.upload(Ok(text.pixels), text.detail),
                None => Texture::Failed,
            },
        };
        self.stills.push(Still { subject, texture, used: self.now });
        Some(self.stills.len() - 1)
    }

    /// Whether one more picture can be loaded now, after those that nobody has needed for longest
    /// made room.
    fn room_for_still(&mut self) -> bool {
        for i in 0..self.stills.len() {
            self.read(i);
        }
        let kept = |(i, s): (usize, &Still)| (i, s.used, s.used == self.now || s.loading());
        while let Some(i) = spare(self.stills.iter().enumerate().map(kept), MAX_PICTURES) {
            let still = self.stills.swap_remove(i);
            self.delete_still(&still);
        }
        self.stills.iter().filter(|s| s.loading()).count() < MAX_LOADING
    }

    /// Whether the picture that was to be read is there by now, or never will be.
    fn read(&mut self, i: usize) -> bool {
        let Texture::Loading(loading) = &self.stills[i].texture else { return true };
        let Some(pixels) = arrived(loading) else { return false };
        self.stills[i].texture = self.upload(pixels, 1.0);
        true
    }

    fn finished(
        &mut self,
        p: &Project,
        subject: Subject,
        go_on: &dyn Fn() -> bool,
    ) -> Option<(glow::Texture, (u32, u32), f32)> {
        let i = self.still(p, subject, go_on)?;
        if !self.wait(go_on, |scene| scene.read(i)) {
            return None;
        }
        match self.stills[i].texture {
            Texture::Ready(texture, size, detail) => Some((texture, size, detail)),
            _ => {
                self.trouble = Some(Error::new("a picture is not available"));
                None
            }
        }
    }

    fn upload(&self, pixels: Result<Pixels>, detail: f32) -> Texture {
        let texture = pixels.and_then(|p| {
            let texture = self.compositor.upload(p.width, p.height, &p.rgba)?;
            Ok(Texture::Ready(texture, (p.width, p.height), detail))
        });
        texture.unwrap_or_else(|e| {
            log(&format!("picture: {e}"));
            Texture::Failed
        })
    }

    fn delete_still(&self, still: &Still) {
        if let Texture::Ready(texture, ..) = still.texture {
            self.compositor.delete(texture);
        }
    }

    fn drop_stills(&mut self, unwanted: impl Fn(&Still) -> bool) {
        let (gone, kept) = std::mem::take(&mut self.stills).into_iter().partition(unwanted);
        self.stills = kept;
        let gone: Vec<Still> = gone;
        gone.iter().for_each(|s| self.delete_still(s));
    }
}

impl Drop for Scene {
    fn drop(&mut self) {
        self.clear();
    }
}

/// What to draw of a title: finer when it is shown enlarged, and only as far as it is written.
fn text(style: TextStyle, canvas: (u32, u32), pose: &Pose, zoom: f32) -> Subject {
    let finer = match pose.scale * zoom {
        ..=1000.0 => 1,
        ..=2000.0 => 2,
        _ => 4,
    };
    let letters = pose.written.map(|part| (part * style.text.chars().count() as f32).round() as u32);
    Subject::Text(style, canvas, finer, letters)
}

/// Gets a decoder and brings it to `target_us` in the background, or only as far as it gets before
/// somebody needs it. Without `leisure` that is at once.
fn on_the_way(
    get: impl FnOnce() -> Result<VideoDecoder> + Send + 'static,
    target_us: i64,
    leisure: bool,
) -> Decoder {
    let leisure = leisure.then(Leisure::default);
    let left = leisure.as_ref().map_or_else(Weak::new, Arc::downgrade);
    let go_on = move || left.strong_count() > 0;
    let result = in_background(move || {
        let mut decoder = get()?;
        let first = if go_on() { decoder.frame(target_us, &go_on)? } else { None };
        Ok((decoder, first))
    });
    Decoder::Loading(result, leisure)
}
