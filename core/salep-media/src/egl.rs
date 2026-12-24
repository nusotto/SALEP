//! An OpenGL ES context on the current thread.

use std::ffi::c_void;
use std::fmt;
use std::rc::Rc;

use khronos_egl as egl;

type Egl = egl::DynamicInstance<egl::EGL1_4>;

/// Makes a configuration usable for the input of a video encoder.
const RECORDABLE_ANDROID: egl::Int = 0x3142;
const OPENGL_ES3_BIT: egl::Int = 0x40;

#[cfg(target_os = "android")]
const LIBRARY: &str = "libEGL.so";
#[cfg(not(target_os = "android"))]
const LIBRARY: &str = "libEGL.so.1";

#[derive(Debug)]
pub struct GpuError(pub String);

impl fmt::Display for GpuError {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        write!(f, "graphics: {}", self.0)
    }
}

impl std::error::Error for GpuError {}

impl From<egl::Error> for GpuError {
    fn from(e: egl::Error) -> Self {
        Self(e.to_string())
    }
}

/// The context belongs to the thread that made it, which `Rc` keeps true.
pub struct Gpu {
    egl: Egl,
    display: egl::Display,
    config: egl::Config,
    context: egl::Context,
    /// Current whenever there is no window.
    idle: egl::Surface,
    gl: Rc<glow::Context>,
}

/// A window that can be drawn to. Give it back with [`Gpu::close`].
pub struct Screen(egl::Surface);

impl Gpu {
    pub fn new() -> Result<Self, GpuError> {
        let egl = unsafe { Egl::load_required_from_filename(LIBRARY) }.map_err(|e| GpuError(e.to_string()))?;
        let display = display(&egl)?;
        egl.initialize(display)?;
        egl.bind_api(egl::OPENGL_ES_API)?;
        let config = choose_config(&egl, display)?;
        let version = [egl::CONTEXT_CLIENT_VERSION, 3, egl::NONE];
        let context = egl.create_context(display, config, None, &version)?;
        let size = [egl::WIDTH, 1, egl::HEIGHT, 1, egl::NONE];
        let idle = egl.create_pbuffer_surface(display, config, &size)?;
        egl.make_current(display, Some(idle), Some(idle), Some(context))?;
        let gl = unsafe {
            glow::Context::from_loader_function(|name| {
                egl.get_proc_address(name).map_or(std::ptr::null(), |f| f as *const c_void)
            })
        };
        Ok(Self { egl, display, config, context, idle, gl: Rc::new(gl) })
    }

    pub fn gl(&self) -> &Rc<glow::Context> {
        &self.gl
    }

    /// # Safety
    /// `window` must be a live native window that outlives the returned screen.
    pub unsafe fn open(&self, window: *mut c_void) -> Result<Screen, GpuError> {
        Ok(Screen(self.egl.create_window_surface(self.display, self.config, window, None)?))
    }

    /// Directs drawing to `screen`, or nowhere.
    pub fn target(&self, screen: Option<&Screen>) -> Result<(), GpuError> {
        let surface = screen.map_or(self.idle, |s| s.0);
        Ok(self.egl.make_current(self.display, Some(surface), Some(surface), Some(self.context))?)
    }

    pub fn show(&self, screen: &Screen) -> Result<(), GpuError> {
        Ok(self.egl.swap_buffers(self.display, screen.0)?)
    }

    pub fn close(&self, screen: Screen) {
        let _ = self.target(None);
        let _ = self.egl.destroy_surface(self.display, screen.0);
    }

    #[cfg(target_os = "android")]
    pub(crate) fn display_ptr(&self) -> *mut c_void {
        self.display.as_ptr()
    }

    #[cfg(target_os = "android")]
    pub(crate) fn screen_ptr(screen: &Screen) -> *mut c_void {
        screen.0.as_ptr()
    }

    /// Looks up an extension function.
    ///
    /// # Safety
    /// `F` must be the function pointer type of `name`.
    #[cfg(target_os = "android")]
    pub(crate) unsafe fn function<F: Copy>(&self, name: &str) -> Result<F, GpuError> {
        const { assert!(size_of::<F>() == size_of::<extern "system" fn()>()) };
        let f = self.egl.get_proc_address(name).ok_or_else(|| GpuError(format!("{name} is missing")))?;
        Ok(std::mem::transmute_copy(&f))
    }
}

impl Drop for Gpu {
    fn drop(&mut self) {
        let _ = self.egl.make_current(self.display, None, None, None);
        let _ = self.egl.destroy_surface(self.display, self.idle);
        let _ = self.egl.destroy_context(self.display, self.context);
        // The display is shared with the rest of the app and stays.
    }
}

#[cfg(target_os = "android")]
fn display(egl: &Egl) -> Result<egl::Display, GpuError> {
    unsafe { egl.get_display(egl::DEFAULT_DISPLAY) }.ok_or_else(|| GpuError("no display".into()))
}

/// Tests draw without any window system.
#[cfg(not(target_os = "android"))]
fn display(egl: &Egl) -> Result<egl::Display, GpuError> {
    const PLATFORM_SURFACELESS_MESA: egl::Enum = 0x31DD;
    type GetPlatformDisplay =
        extern "system" fn(egl::Enum, *mut c_void, *const egl::Int) -> egl::EGLDisplay;
    let f = egl
        .get_proc_address("eglGetPlatformDisplayEXT")
        .ok_or_else(|| GpuError("no eglGetPlatformDisplayEXT".into()))?;
    unsafe {
        let get: GetPlatformDisplay = std::mem::transmute(f);
        let display = get(PLATFORM_SURFACELESS_MESA, std::ptr::null_mut(), std::ptr::null());
        if display.is_null() {
            return Err(GpuError("no surfaceless display".into()));
        }
        Ok(egl::Display::from_ptr(display))
    }
}

fn choose_config(egl: &Egl, display: egl::Display) -> Result<egl::Config, GpuError> {
    let base = [
        egl::RENDERABLE_TYPE, OPENGL_ES3_BIT,
        egl::RED_SIZE, 8,
        egl::GREEN_SIZE, 8,
        egl::BLUE_SIZE, 8,
        egl::ALPHA_SIZE, 8,
    ];
    let window = [egl::SURFACE_TYPE, egl::WINDOW_BIT | egl::PBUFFER_BIT, RECORDABLE_ANDROID, 1, egl::NONE];
    let offscreen = [egl::SURFACE_TYPE, egl::PBUFFER_BIT, egl::NONE];
    let rest: &[egl::Int] = if cfg!(target_os = "android") { &window } else { &offscreen };
    egl.choose_first_config(display, &[&base, rest].concat())?
        .ok_or_else(|| GpuError("no suitable configuration".into()))
}
