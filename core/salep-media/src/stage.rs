//! A small canvas on a software GPU, for tests that look at pixels.

use glow::HasContext;
use salep_core::plan::Quad;

use crate::compositor::{uv_for, Compositor, DrawItem, Picture};
use crate::egl::Gpu;

pub const RED: [u8; 4] = [255, 0, 0, 255];
pub const GREEN: [u8; 4] = [0, 255, 0, 255];
pub const BLUE: [u8; 4] = [0, 0, 255, 255];
pub const WHITE: [u8; 4] = [255; 4];
pub const BLACK: [u8; 4] = [0, 0, 0, 255];

/// A canvas drawn into a buffer that the test can look at.
pub struct Stage {
    pub compositor: Compositor,
    gpu: Gpu,
    pub size: (u32, u32),
}

impl Stage {
    pub fn new(size: (u32, u32)) -> Self {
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

    pub fn picture(&self, w: u32, h: u32, pixels: &[[u8; 4]]) -> glow::Texture {
        self.compositor.upload(w, h, &pixels.concat()).unwrap()
    }

    pub fn draw(&self, canvas: (u32, u32), pictures: &[Picture]) {
        self.compositor.draw(canvas, self.size, 0xFF00_0000, pictures);
    }

    /// The colour at a point counted from the top left.
    pub fn at(&self, x: u32, y: u32) -> [u8; 4] {
        self.read(x, self.size.1 - 1 - y, 1, 1)[0]
    }

    /// Every colour, row by row from the top left.
    pub fn all(&self) -> Vec<[u8; 4]> {
        let (w, h) = self.size;
        let pixels = self.read(0, 0, w, h);
        pixels.chunks_exact(w as usize).rev().flatten().copied().collect()
    }

    fn read(&self, x: u32, y: u32, w: u32, h: u32) -> Vec<[u8; 4]> {
        let mut bytes = vec![0; (w * h * 4) as usize];
        let (format, kind) = (glow::RGBA, glow::UNSIGNED_BYTE);
        let into = glow::PixelPackData::Slice(Some(&mut bytes));
        unsafe { self.gpu.gl().read_pixels(x as i32, y as i32, w as i32, h as i32, format, kind, into) };
        bytes.chunks_exact(4).map(|p| [p[0], p[1], p[2], p[3]]).collect()
    }
}

pub fn quad(x: f32, y: f32, w: f32, h: f32) -> Quad {
    Quad { x, y, w, h, turn: 0.0 }
}

pub fn item(texture: glow::Texture, quad: Quad) -> DrawItem {
    DrawItem { quad, texture, external: false, uv: uv_for((0, 0, 1, 1), (1, 1), 0), opacity: 1.0 }
}

pub fn one(texture: glow::Texture, quad: Quad) -> Picture {
    Picture::One(item(texture, quad))
}
