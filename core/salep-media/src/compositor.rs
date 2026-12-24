//! Draws layers onto the canvas. The preview and the exported film both come from here.

use std::cell::OnceCell;
use std::rc::Rc;

use glow::HasContext;
use salep_core::plan::Quad;

use crate::Error;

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

const VERTEX: &str = "#version 300 es
in vec2 position;
in vec2 corner;
out vec2 uv;
void main() {
    uv = corner;
    gl_Position = vec4(position, 0.0, 1.0);
}";

const PICTURE: &str = "#version 300 es
precision mediump float;
uniform sampler2D picture;
in highp vec2 uv;
out vec4 color;
void main() {
    color = texture(picture, uv);
}";

const VIDEO: &str = "#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES picture;
in highp vec2 uv;
out vec4 color;
void main() {
    color = vec4(texture(picture, uv).rgb, 1.0);
}";

const POSITION: u32 = 0;
const CORNER: u32 = 1;

pub struct Compositor {
    gl: Rc<glow::Context>,
    picture: glow::Program,
    /// Built on first use, because it needs an extension that only video asks for.
    video: OnceCell<Option<glow::Program>>,
    corners: glow::Buffer,
    layout: glow::VertexArray,
}

impl Compositor {
    pub fn new(gl: Rc<glow::Context>) -> Result<Self, Error> {
        unsafe {
            let picture = program(&gl, PICTURE)?;
            let layout = gl.create_vertex_array().map_err(Error)?;
            let corners = gl.create_buffer().map_err(Error)?;
            gl.bind_vertex_array(Some(layout));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(corners));
            gl.buffer_data_size(glow::ARRAY_BUFFER, 64, glow::STREAM_DRAW);
            for (slot, offset) in [(POSITION, 0), (CORNER, 8)] {
                gl.enable_vertex_attrib_array(slot);
                gl.vertex_attrib_pointer_f32(slot, 2, glow::FLOAT, false, 16, offset);
            }
            Ok(Self { gl, picture, video: OnceCell::new(), corners, layout })
        }
    }

    /// Draws `items` bottom to top. Positions are canvas pixels; the canvas fills the viewport.
    pub fn draw(&self, canvas: (u32, u32), viewport: (u32, u32), background: u32, items: &[DrawItem]) {
        let gl = &self.gl;
        let part = |shift: u32| (background >> shift & 0xFF) as f32 / 255.0;
        unsafe {
            gl.viewport(0, 0, viewport.0 as i32, viewport.1 as i32);
            gl.clear_color(part(16), part(8), part(0), 1.0);
            gl.clear(glow::COLOR_BUFFER_BIT);
            gl.enable(glow::BLEND);
            gl.blend_func(glow::ONE, glow::ONE_MINUS_SRC_ALPHA);
            gl.active_texture(glow::TEXTURE0);
            gl.bind_vertex_array(Some(self.layout));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(self.corners));
            for item in items {
                let (program, target) = if item.external {
                    let Some(video) = self.video_program() else { continue };
                    (video, EXTERNAL)
                } else {
                    (self.picture, glow::TEXTURE_2D)
                };
                gl.use_program(Some(program));
                gl.bind_texture(target, Some(item.texture));
                gl.buffer_data_u8_slice(glow::ARRAY_BUFFER, &corners(canvas, item), glow::STREAM_DRAW);
                gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            }
        }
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

    fn video_program(&self) -> Option<glow::Program> {
        *self.video.get_or_init(|| unsafe { program(&self.gl, VIDEO) }.ok())
    }
}

impl Drop for Compositor {
    fn drop(&mut self) {
        unsafe {
            self.gl.delete_program(self.picture);
            if let Some(Some(video)) = self.video.get() {
                self.gl.delete_program(*video);
            }
            self.gl.delete_buffer(self.corners);
            self.gl.delete_vertex_array(self.layout);
        }
    }
}

/// Position and texture corner of each vertex, ready for the GPU.
fn corners(canvas: (u32, u32), item: &DrawItem) -> [u8; 64] {
    let Quad { x, y, w, h } = item.quad;
    let mut bytes = [0; 64];
    let mut out = bytes.chunks_exact_mut(4);
    for (i, (px, py)) in [(x, y), (x + w, y), (x, y + h), (x + w, y + h)].into_iter().enumerate() {
        let position = [px / canvas.0 as f32 * 2.0 - 1.0, 1.0 - py / canvas.1 as f32 * 2.0];
        for value in position.into_iter().chain([item.uv[2 * i], item.uv[2 * i + 1]]) {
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
    use crate::egl::Gpu;

    const RED: [u8; 4] = [255, 0, 0, 255];
    const GREEN: [u8; 4] = [0, 255, 0, 255];
    const BLUE: [u8; 4] = [0, 0, 255, 255];
    const WHITE: [u8; 4] = [255; 4];
    const BLACK: [u8; 4] = [0, 0, 0, 255];

    /// A canvas drawn into a buffer that the test can look at.
    struct Stage {
        compositor: Compositor,
        gpu: Gpu,
        size: (u32, u32),
    }

    impl Stage {
        fn new(size: (u32, u32)) -> Self {
            let gpu = Gpu::new().expect("a software GPU");
            unsafe {
                let gl = gpu.gl();
                let (buffer, colour) = (gl.create_framebuffer().unwrap(), gl.create_renderbuffer().unwrap());
                gl.bind_renderbuffer(glow::RENDERBUFFER, Some(colour));
                gl.renderbuffer_storage(glow::RENDERBUFFER, glow::RGBA8, size.0 as i32, size.1 as i32);
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(buffer));
                gl.framebuffer_renderbuffer(
                    glow::FRAMEBUFFER,
                    glow::COLOR_ATTACHMENT0,
                    glow::RENDERBUFFER,
                    Some(colour),
                );
            }
            Self { compositor: Compositor::new(gpu.gl().clone()).unwrap(), gpu, size }
        }

        fn picture(&self, w: u32, h: u32, pixels: &[[u8; 4]]) -> glow::Texture {
            self.compositor.upload(w, h, &pixels.concat()).unwrap()
        }

        fn draw(&self, canvas: (u32, u32), items: &[DrawItem]) {
            self.compositor.draw(canvas, self.size, 0xFF00_0000, items);
        }

        /// The colour at a point counted from the top left.
        fn at(&self, x: u32, y: u32) -> [u8; 4] {
            let mut pixel = [0; 4];
            unsafe {
                self.gpu.gl().read_pixels(
                    x as i32,
                    (self.size.1 - 1 - y) as i32,
                    1,
                    1,
                    glow::RGBA,
                    glow::UNSIGNED_BYTE,
                    glow::PixelPackData::Slice(Some(&mut pixel)),
                );
            }
            pixel
        }
    }

    fn quad(x: f32, y: f32, w: f32, h: f32) -> Quad {
        Quad { x, y, w, h }
    }

    fn item(texture: glow::Texture, quad: Quad) -> DrawItem {
        DrawItem { quad, texture, external: false, uv: uv_for((0, 0, 1, 1), (1, 1), 0) }
    }

    #[test]
    fn later_layers_cover_earlier_ones() {
        let s = Stage::new((40, 20));
        let (red, blue) = (s.picture(1, 1, &[RED]), s.picture(1, 1, &[BLUE]));
        s.draw((40, 20), &[item(red, quad(0.0, 0.0, 30.0, 20.0)), item(blue, quad(20.0, 0.0, 20.0, 10.0))]);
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
        s.draw((10, 10), &[item(white, all), item(shade, all)]);
        assert!(s.at(5, 5)[..3].iter().all(|c| c.abs_diff(127) <= 1), "{:?}", s.at(5, 5));
        // The colours arrive multiplied by their alpha already.
        s.draw((10, 10), &[item(glow, all)]);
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
            s.draw((40, 40), &[DrawItem { quad: all, texture: four, external: false, uv }]);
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
            &[DrawItem { quad: quad(0.0, 0.0, 60.0, 20.0), texture: padded, external: false, uv }],
        );
        for x in [0, 30, 59] {
            assert_eq!(s.at(x, 10), RED, "column {x}");
        }
    }

    #[test]
    fn layers_are_cut_off_at_the_canvas_and_scale_with_it() {
        // A 400 × 200 canvas shown on 40 × 20 pixels.
        let s = Stage::new((40, 20));
        let red = s.picture(1, 1, &[RED]);
        s.draw((400, 200), &[item(red, quad(-500.0, -50.0, 600.0, 150.0))]);
        assert_eq!(s.at(9, 9), RED);
        assert_eq!(s.at(10, 9), BLACK);
        assert_eq!(s.at(9, 10), BLACK);
    }
}
