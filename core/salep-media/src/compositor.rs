//! Draws layers onto the canvas. The preview and the exported film both come from here.

use std::cell::{OnceCell, RefCell};
use std::rc::Rc;

use glow::HasContext;
use salep_core::model::Crop as Cut;
use salep_core::plan::Quad;
use salep_core::transition::TransitionKind;

use crate::{transitions, Error};

/// What a camera or decoder produces; needs its own kind of sampler.
pub const EXTERNAL: u32 = 0x8D65;

/// One layer. Colours are expected to be multiplied by their alpha.
pub struct DrawItem {
    pub quad: Quad,
    pub texture: glow::Texture,
    /// Whether the texture wraps a decoder's buffer.
    pub external: bool,
    /// Where the corners of the quad look in the texture, in the order of [`uv_for`].
    pub uv: [f32; 8],
    /// From 0 to 1.
    pub opacity: f32,
}

impl DrawItem {
    /// Whether nothing shows through it. A photo or a text may have holes, a video has none.
    fn is_opaque(&self) -> bool {
        self.external && self.opacity >= 1.0 && self.quad.turn % 90.0 == 0.0
    }

    fn hides_all_of(&self, canvas: (u32, u32)) -> bool {
        let Quad { x, y, w, h, turn } = self.quad;
        let fills = x <= 0.0 && y <= 0.0 && x + w >= canvas.0 as f32 && y + h >= canvas.1 as f32;
        fills && turn % 180.0 == 0.0 && self.is_opaque()
    }
}

/// Leaves out what a video above it hides altogether.
fn in_sight(canvas: (u32, u32), pictures: &[Picture]) -> &[Picture] {
    let hides = |p: &Picture| matches!(p, Picture::One(item) if item.hides_all_of(canvas));
    &pictures[pictures.iter().rposition(hides).unwrap_or(0)..]
}

/// What one track adds to the canvas.
pub enum Picture {
    One(DrawItem),
    Passing(Passing),
}

/// Two layers on the way from one to the other. Either may be missing.
pub struct Passing {
    pub from: Option<DrawItem>,
    pub to: Option<DrawItem>,
    pub kind: TransitionKind,
    /// From 0, only the old one, to 1.
    pub at: f32,
}

/// Left, top, right and bottom.
pub type Crop = (i32, i32, i32, i32);

/// Texture corners for a picture that fills `crop` of a larger `buffer` and has to be turned `rotation` degrees clockwise. The result lists top left, top
/// right, bottom left and bottom right as seen on the canvas.
pub fn uv_for(crop: Crop, buffer: (u32, u32), rotation: u16) -> [f32; 8] {
    // Smoothing reaches half a pixel further, and for colour in video a whole one. Next to
    // padding it must not reach across.
    let edge = |at: i32, size: u32, inwards: f32| {
        let size = size.max(1) as f32;
        let at = at as f32;
        (if at <= 0.0 || at >= size { at.clamp(0.0, size) } else { at + inwards }) / size
    };
    let (l, r) = (edge(crop.0, buffer.0, 1.0), edge(crop.2, buffer.0, -1.0));
    let (t, b) = (edge(crop.1, buffer.1, 1.0), edge(crop.3, buffer.1, -1.0));
    let clockwise = [(l, t), (r, t), (r, b), (l, b)];
    let turn = usize::from(rotation / 90 % 4);
    let corner = |i: usize| clockwise[(i + 4 - turn) % 4];
    let (tl, tr, br, bl) = (corner(0), corner(1), corner(2), corner(3));
    [tl.0, tl.1, tr.0, tr.1, bl.0, bl.1, br.0, br.1]
}

/// The corners of what a crop leaves of a picture that is seen through `uv`, and the other way
/// round in a mirror.
pub fn cut(uv: [f32; 8], crop: Cut, mirror: bool) -> [f32; 8] {
    let [left, top, right, bottom] =
        [crop.left, crop.top, 1000 - crop.right, 1000 - crop.bottom].map(|v| v as f32 / 1000.0);
    let (left, right) = if mirror { (right, left) } else { (left, right) };
    let look = |x: f32, y: f32| [0, 1].map(|i| uv[i] + (uv[2 + i] - uv[i]) * x + (uv[4 + i] - uv[i]) * y);
    let [tl, tr, bl, br] = [look(left, top), look(right, top), look(left, bottom), look(right, bottom)];
    [tl[0], tl[1], tr[0], tr[1], bl[0], bl[1], br[0], br[1]]
}

const VERTEX: &str = "#version 300 es
in vec2 position;
in vec2 corner;
out vec2 uv;
out vec2 place;
void main() {
    uv = corner;
    place = vec2(gl_VertexID & 1, gl_VertexID >> 1);
    gl_Position = vec4(position, 0.0, 1.0);
}";

const PICTURE: &str = "#version 300 es
precision mediump float;
uniform sampler2D picture;
in highp vec2 uv;
out vec4 color;
float shade();
void main() {
    color = texture(picture, uv) * shade();
}";

const VIDEO: &str = "#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES picture;
in highp vec2 uv;
out vec4 color;
float shade();
void main() {
    color = vec4(texture(picture, uv).rgb, 1.0) * shade();
}";

/// Goes with both: how opaque a layer is. A slanted edge fades out over its last pixel, as nothing
/// else would keep it from looking like stairs.
const SHADE: &str = "
uniform float opacity;
// How large the layer is on the screen, or nothing for one with straight edges.
uniform highp vec2 size;
in highp vec2 place;
float shade() {
    if (size.x <= 0.0) return opacity;
    highp vec2 inside = min(place, 1.0 - place) * size;
    return opacity * clamp(min(inside.x, inside.y), 0.0, 1.0);
}";

const POSITION: u32 = 0;
const CORNER: u32 = 1;

/// Texture corners that show all of a texture.
pub const WHOLE: [f32; 8] = [0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0];

/// What draws one layer, and where to tell it about that.
struct Painter {
    program: glow::Program,
    opacity: Option<glow::UniformLocation>,
    size: Option<glow::UniformLocation>,
}

impl Painter {
    unsafe fn new(gl: &glow::Context, picture: &str) -> Result<Self, Error> {
        let program = program(gl, &format!("{picture}{SHADE}"))?;
        let place = |name| gl.get_uniform_location(program, name);
        Ok(Self { program, opacity: place("opacity"), size: place("size") })
    }
}

/// The program for one kind of transition.
struct Mix {
    kind: TransitionKind,
    /// `None` when this GPU does not take it, which leaves a plain cut.
    program: Option<glow::Program>,
}

/// A canvas of its own for one layer of a transition.
struct Aside {
    buffer: glow::Framebuffer,
    texture: glow::Texture,
    size: (u32, u32),
}

pub struct Compositor {
    gl: Rc<glow::Context>,
    picture: Painter,
    /// Built on first use, because it needs an extension that only video asks for.
    video: OnceCell<Option<Painter>>,
    mixes: RefCell<Vec<Mix>>,
    asides: RefCell<Vec<Aside>>,
    corners: glow::Buffer,
    layout: glow::VertexArray,
}

impl Compositor {
    pub fn new(gl: Rc<glow::Context>) -> Result<Self, Error> {
        unsafe {
            let picture = Painter::new(&gl, PICTURE)?;
            let layout = gl.create_vertex_array().map_err(Error)?;
            let corners = gl.create_buffer().map_err(Error)?;
            gl.bind_vertex_array(Some(layout));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(corners));
            gl.buffer_data_size(glow::ARRAY_BUFFER, 64, glow::STREAM_DRAW);
            for (slot, offset) in [(POSITION, 0), (CORNER, 8)] {
                gl.enable_vertex_attrib_array(slot);
                gl.vertex_attrib_pointer_f32(slot, 2, glow::FLOAT, false, 16, offset);
            }
            let (mixes, asides) = (RefCell::default(), RefCell::default());
            Ok(Self { gl, picture, video: OnceCell::new(), mixes, asides, corners, layout })
        }
    }

    /// Draws `pictures` bottom to top. Positions are canvas pixels; the canvas fills the viewport.
    pub fn draw(&self, canvas: (u32, u32), viewport: (u32, u32), background: u32, pictures: &[Picture]) {
        let gl = &self.gl;
        let pictures = in_sight(canvas, pictures);
        let part = |shift: u32| (background >> shift & 0xFF) as f32 / 255.0;
        unsafe {
            gl.viewport(0, 0, viewport.0 as i32, viewport.1 as i32);
            gl.blend_func(glow::ONE, glow::ONE_MINUS_SRC_ALPHA);
            gl.active_texture(glow::TEXTURE0);
            gl.bind_vertex_array(Some(self.layout));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(self.corners));
            // Before anything else, as phones pay dearly for coming back to a half-drawn canvas.
            self.draw_aside(canvas, viewport, pictures);
            gl.clear_color(part(16), part(8), part(0), 1.0);
            gl.clear(glow::COLOR_BUFFER_BIT);
            let mut asides = 0;
            for picture in pictures {
                match picture {
                    Picture::One(item) => self.draw_item(canvas, viewport, item),
                    Picture::Passing(passing) => {
                        self.draw_passing(canvas, viewport, passing, asides);
                        asides += 2;
                    }
                }
            }
        }
    }

    /// Gets a kind of transition ready, so that its first frame is not late. Fails once if the GPU
    /// does not take it; from then on it is a plain cut.
    pub fn prepare(&self, kind: TransitionKind) -> Result<(), Error> {
        let mut mixes = self.mixes.borrow_mut();
        if mixes.iter().any(|m| m.kind == kind) {
            return Ok(());
        }
        let built = unsafe { program(&self.gl, &transitions::source(kind)) };
        let (program, result) = match built {
            Ok(program) => (Some(program), Ok(())),
            Err(e) => (None, Err(e)),
        };
        mixes.push(Mix { kind, program });
        result
    }

    /// Whether the next layer is mixed with what is there. Where nothing would show through, a GPU
    /// that knows can leave out what is below, pixel by pixel, and need not look it up.
    unsafe fn blend(&self, on: bool) {
        if on {
            self.gl.enable(glow::BLEND);
        } else {
            self.gl.disable(glow::BLEND);
        }
    }

    /// Draws one layer onto the current target.
    unsafe fn draw_item(&self, canvas: (u32, u32), viewport: (u32, u32), item: &DrawItem) {
        let (painter, target) = if item.external {
            let Some(video) = self.video_painter() else { return };
            (video, EXTERNAL)
        } else {
            (&self.picture, glow::TEXTURE_2D)
        };
        let Quad { w, h, turn, .. } = item.quad;
        let zoom = if turn % 90.0 == 0.0 { 0.0 } else { viewport.0 as f32 / canvas.0 as f32 };
        self.gl.use_program(Some(painter.program));
        self.gl.uniform_1_f32(painter.opacity.as_ref(), item.opacity);
        self.gl.uniform_2_f32(painter.size.as_ref(), w * zoom, h * zoom);
        self.gl.bind_texture(target, Some(item.texture));
        self.blend(!item.is_opaque());
        self.draw_quad(canvas, item.quad, item.uv);
    }

    unsafe fn draw_quad(&self, canvas: (u32, u32), quad: Quad, uv: [f32; 8]) {
        let corners = corners(canvas, quad, uv);
        self.gl.buffer_data_u8_slice(glow::ARRAY_BUFFER, &corners, glow::STREAM_DRAW);
        self.gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
    }

    /// Draws both layers of every transition on canvases of their own, in the order in which they
    /// come up.
    unsafe fn draw_aside(&self, canvas: (u32, u32), viewport: (u32, u32), pictures: &[Picture]) {
        let gl = &self.gl;
        let passing = || {
            pictures.iter().filter_map(|p| match p {
                Picture::Passing(passing) => Some(passing),
                Picture::One(_) => None,
            })
        };
        if passing().next().is_none() {
            return;
        }
        let target = gl.get_parameter_framebuffer(glow::DRAW_FRAMEBUFFER_BINDING);
        let mut asides = self.asides.borrow_mut();
        let layers = passing().flat_map(|p| [(p.kind, &p.from), (p.kind, &p.to)]);
        for (i, (kind, layer)) in layers.enumerate() {
            if asides.get(i).is_none_or(|a| a.size != viewport) {
                let Ok(aside) = Aside::new(gl, viewport) else {
                    // What is left there shows something else, or in another size.
                    let kept = asides.len().min(i);
                    asides.drain(kept..).for_each(|a| a.delete(gl));
                    break;
                };
                if i < asides.len() {
                    std::mem::replace(&mut asides[i], aside).delete(gl);
                } else {
                    asides.push(aside);
                }
            }
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(asides[i].buffer));
            gl.clear_color(0.0, 0.0, 0.0, 0.0);
            gl.clear(glow::COLOR_BUFFER_BIT);
            if let Some(item) = layer {
                self.draw_item(canvas, viewport, item);
            }
            gl.bind_texture(glow::TEXTURE_2D, Some(asides[i].texture));
            let smaller = if transitions::looks_from_afar(kind) {
                gl.generate_mipmap(glow::TEXTURE_2D);
                glow::LINEAR_MIPMAP_LINEAR
            } else {
                glow::LINEAR
            };
            gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_MIN_FILTER, smaller as i32);
        }
        gl.bind_framebuffer(glow::FRAMEBUFFER, target);
    }

    /// Mixes two layers that were drawn aside. `first` counts them.
    unsafe fn draw_passing(&self, canvas: (u32, u32), viewport: (u32, u32), passing: &Passing, first: usize) {
        let gl = &self.gl;
        // What went wrong was told to whoever prepared it.
        let _ = self.prepare(passing.kind);
        let mixes = self.mixes.borrow();
        let program = mixes.iter().find(|m| m.kind == passing.kind).and_then(|m| m.program);
        let asides = self.asides.borrow();
        let (Some(program), Some([from, to])) = (program, asides.get(first..first + 2)) else {
            let nearer = if passing.at < 0.5 { &passing.from } else { &passing.to };
            if let Some(item) = nearer {
                self.draw_item(canvas, viewport, item);
            }
            return;
        };
        gl.use_program(Some(program));
        let place = |name| gl.get_uniform_location(program, name);
        gl.uniform_1_i32(place("first").as_ref(), 0);
        gl.uniform_1_i32(place("second").as_ref(), 1);
        gl.uniform_1_f32(place("at").as_ref(), passing.at);
        gl.uniform_1_f32(place("ratio").as_ref(), canvas.0 as f32 / canvas.1 as f32);
        gl.active_texture(glow::TEXTURE1);
        gl.bind_texture(glow::TEXTURE_2D, Some(to.texture));
        gl.active_texture(glow::TEXTURE0);
        gl.bind_texture(glow::TEXTURE_2D, Some(from.texture));
        let all = Quad { x: 0.0, y: 0.0, w: canvas.0 as f32, h: canvas.1 as f32, turn: 0.0 };
        self.blend(true);
        self.draw_quad(canvas, all, WHOLE);
    }

    /// Makes a texture from RGBA rows, smooth at any smaller size.
    pub fn upload(&self, w: u32, h: u32, rgba: &[u8]) -> Result<glow::Texture, Error> {
        assert_eq!(rgba.len(), w as usize * h as usize * 4);
        let gl = &self.gl;
        unsafe {
            let texture = gl.create_texture().map_err(Error)?;
            gl.bind_texture(glow::TEXTURE_2D, Some(texture));
            gl.tex_image_2d(
                glow::TEXTURE_2D,
                0,
                glow::RGBA8 as i32,
                w as i32,
                h as i32,
                0,
                glow::RGBA,
                glow::UNSIGNED_BYTE,
                glow::PixelUnpackData::Slice(Some(rgba)),
            );
            gl.generate_mipmap(glow::TEXTURE_2D);
            smooth(gl, glow::TEXTURE_2D, glow::LINEAR_MIPMAP_LINEAR);
            Ok(texture)
        }
    }

    /// An empty texture that a decoder's buffers can be attached to.
    pub fn external(&self) -> Result<glow::Texture, Error> {
        unsafe {
            let texture = self.gl.create_texture().map_err(Error)?;
            self.gl.bind_texture(EXTERNAL, Some(texture));
            smooth(&self.gl, EXTERNAL, glow::LINEAR);
            Ok(texture)
        }
    }

    pub fn delete(&self, texture: glow::Texture) {
        unsafe { self.gl.delete_texture(texture) }
    }

    fn video_painter(&self) -> Option<&Painter> {
        self.video.get_or_init(|| unsafe { Painter::new(&self.gl, VIDEO) }.ok()).as_ref()
    }
}

impl Drop for Compositor {
    fn drop(&mut self) {
        unsafe {
            self.gl.delete_program(self.picture.program);
            if let Some(Some(video)) = self.video.get() {
                self.gl.delete_program(video.program);
            }
            for program in self.mixes.take().into_iter().filter_map(|m| m.program) {
                self.gl.delete_program(program);
            }
            for aside in self.asides.take() {
                aside.delete(&self.gl);
            }
            self.gl.delete_buffer(self.corners);
            self.gl.delete_vertex_array(self.layout);
        }
    }
}

impl Aside {
    unsafe fn new(gl: &glow::Context, size: (u32, u32)) -> Result<Self, Error> {
        let texture = gl.create_texture().map_err(Error)?;
        gl.bind_texture(glow::TEXTURE_2D, Some(texture));
        let (w, h) = (size.0 as i32, size.1 as i32);
        let nothing = glow::PixelUnpackData::Slice(None);
        let (format, kind) = (glow::RGBA, glow::UNSIGNED_BYTE);
        gl.tex_image_2d(glow::TEXTURE_2D, 0, glow::RGBA8 as i32, w, h, 0, format, kind, nothing);
        smooth(gl, glow::TEXTURE_2D, glow::LINEAR);
        let buffer = gl.create_framebuffer().map_err(Error)?;
        gl.bind_framebuffer(glow::FRAMEBUFFER, Some(buffer));
        let slot = glow::COLOR_ATTACHMENT0;
        gl.framebuffer_texture_2d(glow::FRAMEBUFFER, slot, glow::TEXTURE_2D, Some(texture), 0);
        let aside = Self { buffer, texture, size };
        if gl.check_framebuffer_status(glow::FRAMEBUFFER) != glow::FRAMEBUFFER_COMPLETE {
            aside.delete(gl);
            return Err(Error::new("no room to draw a transition"));
        }
        Ok(aside)
    }

    unsafe fn delete(self, gl: &glow::Context) {
        gl.delete_framebuffer(self.buffer);
        gl.delete_texture(self.texture);
    }
}

/// Position and texture corner of each vertex, ready for the GPU.
fn corners(canvas: (u32, u32), quad: Quad, uv: [f32; 8]) -> [u8; 64] {
    let Quad { x, y, w, h, turn } = quad;
    // Right angles come out exact, so that straight edges stay straight.
    let (sin, cos) = match turn.rem_euclid(360.0) {
        0.0 => (0.0, 1.0),
        90.0 => (1.0, 0.0),
        180.0 => (0.0, -1.0),
        270.0 => (-1.0, 0.0),
        turn => turn.to_radians().sin_cos(),
    };
    let around = |px: f32, py: f32| {
        if sin == 0.0 && cos == 1.0 {
            return (px, py);
        }
        let (mx, my) = (x + w / 2.0, y + h / 2.0);
        (mx + (px - mx) * cos - (py - my) * sin, my + (px - mx) * sin + (py - my) * cos)
    };
    let mut bytes = [0; 64];
    let mut out = bytes.chunks_exact_mut(4);
    for (i, (px, py)) in [(x, y), (x + w, y), (x, y + h), (x + w, y + h)].into_iter().enumerate() {
        let (px, py) = around(px, py);
        let position = [px / canvas.0 as f32 * 2.0 - 1.0, 1.0 - py / canvas.1 as f32 * 2.0];
        for value in position.into_iter().chain([uv[2 * i], uv[2 * i + 1]]) {
            if let Some(slot) = out.next() {
                slot.copy_from_slice(&value.to_ne_bytes());
            }
        }
    }
    bytes
}

unsafe fn smooth(gl: &glow::Context, target: u32, smaller: u32) {
    gl.tex_parameter_i32(target, glow::TEXTURE_MIN_FILTER, smaller as i32);
    gl.tex_parameter_i32(target, glow::TEXTURE_MAG_FILTER, glow::LINEAR as i32);
    gl.tex_parameter_i32(target, glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE as i32);
    gl.tex_parameter_i32(target, glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE as i32);
}

unsafe fn program(gl: &glow::Context, fragment: &str) -> Result<glow::Program, Error> {
    let program = gl.create_program().map_err(Error)?;
    for (kind, source) in [(glow::VERTEX_SHADER, VERTEX), (glow::FRAGMENT_SHADER, fragment)] {
        let shader = gl.create_shader(kind).map_err(Error)?;
        gl.shader_source(shader, source);
        gl.compile_shader(shader);
        if !gl.get_shader_compile_status(shader) {
            return Err(Error(gl.get_shader_info_log(shader)));
        }
        gl.attach_shader(program, shader);
        // Goes away together with the program.
        gl.delete_shader(shader);
    }
    gl.bind_attrib_location(program, POSITION, "position");
    gl.bind_attrib_location(program, CORNER, "corner");
    gl.link_program(program);
    if !gl.get_program_link_status(program) {
        return Err(Error(gl.get_program_info_log(program)));
    }
    Ok(program)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::stage::*;

    #[test]
    fn later_layers_cover_earlier_ones() {
        let s = Stage::new((40, 20));
        let (red, blue) = (s.picture(1, 1, &[RED]), s.picture(1, 1, &[BLUE]));
        s.draw((40, 20), &[one(red, quad(0.0, 0.0, 30.0, 20.0)), one(blue, quad(20.0, 0.0, 20.0, 10.0))]);
        assert_eq!(s.at(5, 5), RED);
        assert_eq!(s.at(25, 5), BLUE, "the overlap belongs to the upper layer");
        assert_eq!(s.at(25, 15), RED);
        assert_eq!(s.at(35, 15), BLACK, "nothing there but the background");
    }

    #[test]
    fn translucent_layers_let_the_picture_through() {
        let s = Stage::new((10, 10));
        let white = s.picture(1, 1, &[WHITE]);
        let shade = s.picture(1, 1, &[[0, 0, 0, 128]]);
        let glow = s.picture(1, 1, &[[64, 0, 0, 64]]);
        let all = quad(0.0, 0.0, 10.0, 10.0);
        s.draw((10, 10), &[one(white, all), one(shade, all)]);
        assert!(s.at(5, 5)[..3].iter().all(|c| c.abs_diff(127) <= 1), "{:?}", s.at(5, 5));
        // The colours arrive multiplied by their alpha already.
        s.draw((10, 10), &[one(glow, all)]);
        assert!(s.at(5, 5)[0].abs_diff(64) <= 1, "{:?}", s.at(5, 5));
        assert_eq!(s.at(5, 5)[3], 255, "the canvas itself stays opaque");
    }

    #[test]
    fn pictures_are_turned_clockwise() {
        let s = Stage::new((40, 40));
        let four = s.picture(2, 2, &[RED, GREEN, BLUE, WHITE]);
        let corners = |rotation| {
            let uv = uv_for((0, 0, 2, 2), (2, 2), rotation);
            let all = quad(0.0, 0.0, 40.0, 40.0);
            s.draw(
                (40, 40),
                &[Picture::One(DrawItem { quad: all, texture: four, external: false, uv, opacity: 1.0 })],
            );
            [s.at(2, 2), s.at(37, 2), s.at(2, 37), s.at(37, 37)]
        };
        assert_eq!(corners(0), [RED, GREEN, BLUE, WHITE]);
        assert_eq!(corners(90), [BLUE, RED, WHITE, GREEN]);
        assert_eq!(corners(180), [WHITE, BLUE, GREEN, RED]);
        assert_eq!(corners(270), [GREEN, WHITE, RED, BLUE]);
    }

    #[test]
    fn padding_around_the_picture_never_shows() {
        // Decoders pad their buffers: here two green columns on the right.
        let s = Stage::new((60, 20));
        let row = [RED, RED, RED, RED, GREEN, GREEN];
        let padded = s.picture(6, 2, &[row, row].concat());
        let uv = uv_for((0, 0, 4, 2), (6, 2), 0);
        s.draw(
            (60, 20),
            &[Picture::One(DrawItem {
                quad: quad(0.0, 0.0, 60.0, 20.0),
                texture: padded,
                external: false,
                uv,
                opacity: 1.0,
            })],
        );
        for x in [0, 30, 59] {
            assert_eq!(s.at(x, 10), RED, "column {x}");
        }
    }

    #[test]
    fn a_turned_layer_turns_clockwise_around_its_centre() {
        let s = Stage::new((60, 60));
        let four = s.picture(2, 2, &[RED, GREEN, BLUE, WHITE]);
        let corners = |turn: f32| {
            let quad = Quad { turn, ..quad(10.0, 20.0, 40.0, 20.0) };
            let uv = uv_for((0, 0, 2, 2), (2, 2), 0);
            s.draw((60, 60), &[Picture::One(DrawItem { uv, ..item(four, quad) })]);
            // Standing upright it reaches from 20 to 40 across and from 10 to 50 down.
            [s.at(22, 12), s.at(37, 12), s.at(22, 47), s.at(37, 47)]
        };
        assert_eq!(corners(90.0), [BLUE, RED, WHITE, GREEN]);
        assert_eq!(corners(-90.0), [GREEN, WHITE, RED, BLUE]);
        assert_eq!(corners(450.0), [BLUE, RED, WHITE, GREEN]);
        assert_eq!(corners(0.0), [BLACK; 4]);
        // Canvas pixels are square on any screen. The tips fade away with the edges.
        let red = s.picture(1, 1, &[RED]);
        let square = Quad { turn: 45.0, ..quad(100.0, 100.0, 100.0, 100.0) };
        s.draw((300, 300), &[one(red, square)]);
        let reach = |line: Vec<[u8; 4]>| line.iter().filter(|c| c[0] > 127).count();
        let across = reach((0..60).map(|x| s.at(x, 30)).collect());
        let down = reach((0..60).map(|y| s.at(30, y)).collect());
        assert!((26..=29).contains(&across) && across == down, "{across} by {down}");
    }

    #[test]
    fn slanted_edges_are_smooth_and_straight_ones_sharp() {
        let s = Stage::new((60, 60));
        let white = s.picture(1, 1, &[WHITE]);
        let greys = |turn| {
            let quad = Quad { turn, ..quad(15.0, 15.0, 30.0, 30.0) };
            s.draw((60, 60), &[one(white, quad)]);
            s.all().iter().filter(|c| (20..235).contains(&c[0])).count()
        };
        for straight in [0.0, 90.0, 180.0, -270.0, 360.0] {
            assert_eq!(greys(straight), 0, "{straight}");
        }
        assert!(greys(10.0) > 60, "{}", greys(10.0));
    }

    #[test]
    fn a_faint_layer_lets_the_picture_through() {
        let s = Stage::new((10, 10));
        let (red, blue) = (s.picture(1, 1, &[RED]), s.picture(1, 1, &[BLUE]));
        let all = quad(0.0, 0.0, 10.0, 10.0);
        let faint = |opacity| DrawItem { opacity, ..item(blue, all) };
        s.draw((10, 10), &[one(red, all), Picture::One(faint(0.25))]);
        let [r, _, b, a] = s.at(5, 5);
        assert!(r.abs_diff(191) <= 1 && b.abs_diff(64) <= 1 && a == 255, "{r} {b} {a}");
        s.draw((10, 10), &[one(red, all), Picture::One(faint(0.0))]);
        assert_eq!(s.at(5, 5), RED);
        // In a transition too.
        let passing = Passing {
            from: Some(faint(0.5)),
            to: Some(faint(0.5)),
            kind: TransitionKind::Crossfade,
            at: 0.5,
        };
        s.draw((10, 10), &[one(red, all), Picture::Passing(passing)]);
        assert!(s.at(5, 5)[0].abs_diff(128) <= 2, "{:?}", s.at(5, 5));
    }

    #[test]
    fn a_video_hides_what_is_below_if_it_is_whole_and_straight() {
        let s = Stage::new((40, 20));
        let any = s.picture(1, 1, &[RED]);
        let video = |quad| DrawItem { external: true, ..item(any, quad) };
        let all = quad(0.0, 0.0, 40.0, 20.0);
        assert!(video(all).is_opaque());
        assert!(video(Quad { turn: -90.0, ..all }).is_opaque());
        assert!(!video(Quad { turn: 5.0, ..all }).is_opaque(), "its edges are smooth");
        assert!(!DrawItem { opacity: 0.99, ..video(all) }.is_opaque());
        assert!(!item(any, all).is_opaque(), "a picture may have holes");

        let seen = |pictures: &[Picture]| pictures.len() - in_sight((40, 20), pictures).len();
        let below = || one(any, all);
        assert_eq!(seen(&[]), 0);
        assert_eq!(seen(&[below(), below()]), 0);
        assert_eq!(seen(&[below(), Picture::One(video(all)), below(), Picture::One(video(all)), below()]), 3);
        assert_eq!(seen(&[below(), Picture::One(video(quad(-5.0, -5.0, 50.0, 30.0)))]), 1);
        assert_eq!(seen(&[below(), Picture::One(video(Quad { turn: 180.0, ..all }))]), 1);
        for part in [quad(1.0, 0.0, 40.0, 20.0), quad(0.0, 0.0, 40.0, 19.0), Quad { turn: 90.0, ..all }] {
            assert_eq!(seen(&[below(), Picture::One(video(part))]), 0, "{part:?}");
        }
        let (from, to, kind) = (Some(video(all)), Some(video(all)), TransitionKind::Crossfade);
        assert_eq!(seen(&[below(), Picture::Passing(Passing { from, to, kind, at: 0.5 })]), 0);
    }

    #[test]
    fn what_comes_after_a_video_lets_it_through() {
        let s = Stage::new((40, 20));
        let (white, blue) = (s.picture(1, 1, &[WHITE]), s.picture(1, 1, &[BLUE]));
        let (all, left) = (quad(0.0, 0.0, 40.0, 20.0), quad(0.0, 0.0, 20.0, 20.0));
        // No decoder has drawn into it, so it is black.
        let video = |quad| {
            let texture = s.compositor.external().unwrap();
            DrawItem { quad, texture, external: true, uv: WHOLE, opacity: 1.0 }
        };
        let faint = || Picture::One(DrawItem { opacity: 0.5, ..item(blue, all) });
        s.draw((40, 20), &[one(white, all), Picture::One(video(left)), faint()]);
        let (over_video, over_white) = (s.at(5, 5), s.at(30, 5));
        assert!(over_video[0] == 0 && over_video[2].abs_diff(128) <= 1, "{over_video:?}");
        assert!(over_white[0].abs_diff(128) <= 1 && over_white[2] == 255, "{over_white:?}");
        // A transition is mixed from videos, and shows what is below it as well.
        let (from, to, kind) = (Some(video(left)), Some(video(left)), TransitionKind::Crossfade);
        let passing = Picture::Passing(Passing { from, to, kind, at: 0.5 });
        s.draw((40, 20), &[one(white, all), Picture::One(video(left)), passing]);
        assert_eq!((s.at(5, 5), s.at(30, 5)), (BLACK, WHITE));
    }

    #[test]
    fn a_crop_shows_a_part_and_a_mirror_the_other_way_round() {
        let s = Stage::new((40, 40));
        let four = s.picture(2, 2, &[RED, GREEN, BLUE, WHITE]);
        let look = |rotation, crop: (u16, u16, u16, u16), mirror| {
            let crop = Cut { left: crop.0, top: crop.1, right: crop.2, bottom: crop.3 };
            let uv = cut(uv_for((0, 0, 2, 2), (2, 2), rotation), crop, mirror);
            s.draw((40, 40), &[Picture::One(DrawItem { uv, ..item(four, quad(0.0, 0.0, 40.0, 40.0)) })]);
            [s.at(1, 1), s.at(38, 1), s.at(1, 38), s.at(38, 38)]
        };
        let none = (0, 0, 0, 0);
        assert_eq!(look(0, none, false), [RED, GREEN, BLUE, WHITE]);
        assert_eq!(look(0, none, true), [GREEN, RED, WHITE, BLUE]);
        // Down to a quarter: only one colour is left, far enough from the others.
        assert_eq!(look(0, (750, 0, 0, 750), false), [GREEN; 4]);
        assert_eq!(look(0, (0, 800, 800, 0), true), [BLUE; 4]);
        // Of the picture as it stands upright, whichever way it was filmed.
        assert_eq!(look(90, none, true), [RED, BLUE, GREEN, WHITE]);
        assert_eq!(look(90, (750, 0, 0, 750), false), [RED; 4]);
        assert_eq!(look(270, (0, 750, 750, 0), false), [RED; 4]);
    }

    #[test]
    fn layers_are_cut_off_at_the_canvas_and_scale_with_it() {
        // A 400 × 200 canvas shown on 40 × 20 pixels.
        let s = Stage::new((40, 20));
        let red = s.picture(1, 1, &[RED]);
        s.draw((400, 200), &[one(red, quad(-500.0, -50.0, 600.0, 150.0))]);
        assert_eq!(s.at(9, 9), RED);
        assert_eq!(s.at(10, 9), BLACK);
        assert_eq!(s.at(9, 10), BLACK);
    }

    #[test]
    fn a_transition_mixes_only_its_own_two_pictures() {
        let s = Stage::new((40, 20));
        let [red, green, blue, white] = [RED, GREEN, BLUE, WHITE].map(|c| s.picture(1, 1, &[c]));
        let (left, right) = (quad(0.0, 0.0, 20.0, 20.0), quad(20.0, 0.0, 20.0, 20.0));
        let half = |from, to, quad| {
            Picture::Passing(Passing {
                from: Some(item(from, quad)),
                to: Some(item(to, quad)),
                kind: TransitionKind::Crossfade,
                at: 0.5,
            })
        };
        let below = one(white, quad(0.0, 0.0, 40.0, 10.0));
        s.draw((40, 20), &[below, half(red, green, left), half(blue, blue, right)]);
        let mixed = s.at(5, 5);
        assert!(mixed[0].abs_diff(128) <= 1 && mixed[1].abs_diff(128) <= 1 && mixed[2] == 0, "{mixed:?}");
        assert_eq!(s.at(30, 5), BLUE);
        // Placed on half of the canvas, they leave the other half to the tracks below.
        let below = one(white, quad(0.0, 0.0, 40.0, 10.0));
        s.draw((40, 20), &[below, half(red, green, left)]);
        assert_eq!((s.at(30, 5), s.at(30, 15)), (WHITE, BLACK));
    }

    #[test]
    fn a_transition_from_or_to_a_missing_picture_still_plays() {
        let s = Stage::new((10, 10));
        let red = s.picture(1, 1, &[RED]);
        let all = quad(0.0, 0.0, 10.0, 10.0);
        let kind = TransitionKind::WipeRight;
        s.draw(
            (10, 10),
            &[Picture::Passing(Passing { from: Some(item(red, all)), to: None, kind, at: 0.5 })],
        );
        assert_eq!((s.at(1, 5), s.at(8, 5)), (BLACK, RED));
    }

    #[test]
    fn transitions_follow_the_size_of_the_screen() {
        let mut s = Stage::new((80, 40));
        let (red, blue) = (s.picture(1, 1, &[RED]), s.picture(1, 1, &[BLUE]));
        let all = quad(0.0, 0.0, 800.0, 400.0);
        let kind = TransitionKind::PushRight;
        for size in [(40, 20), (80, 40), (20, 10)] {
            s.size = size;
            let (from, to) = (Some(item(red, all)), Some(item(blue, all)));
            s.draw((800, 400), &[Picture::Passing(Passing { from, to, kind, at: 0.5 })]);
            assert_eq!(s.at(size.0 / 4, size.1 / 2), BLUE, "{size:?}");
            assert_eq!(s.at(size.0 * 3 / 4, size.1 / 2), RED, "{size:?}");
        }
    }

    #[test]
    fn without_room_for_a_transition_it_is_a_plain_cut() {
        let mut s = Stage::new((40, 20));
        let [red, green, blue, white] = [RED, GREEN, BLUE, WHITE].map(|c| s.picture(1, 1, &[c]));
        let all = quad(0.0, 0.0, 40.0, 20.0);
        let kind = TransitionKind::Crossfade;
        let passing = |from, to, at| {
            [Picture::Passing(Passing { from: Some(item(from, all)), to: Some(item(to, all)), kind, at })]
        };
        s.draw((40, 20), &passing(red, green, 0.5));
        // No GPU has textures this wide.
        s.size = (1 << 20, 20);
        for (at, colour) in [(0.4, BLUE), (0.6, WHITE)] {
            s.draw((40, 20), &passing(blue, white, at));
            assert_eq!(s.at(5, 5), colour);
        }
    }
}
