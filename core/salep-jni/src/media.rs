//! `NativeMedia`: preview, export and looking into files.

use std::os::fd::{FromRawFd, OwnedFd};
use std::sync::Arc;

use jni::objects::{GlobalRef, JObject, JString, JValue};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::{JNIEnv, JavaVM};
use salep_core::model::TextStyle;
use salep_core::output::Target;
use salep_core::store;
use salep_core::time::FrameRate;
use salep_media::export::{export, Outcome, Settings};
use salep_media::preview::Preview;
use salep_media::probe::probe;
use salep_media::sound::loudness;
use salep_media::window::Window;
use salep_media::{Host, Lettering, Pixels};
use serde_json::json;

use crate::editor::editor;
use crate::{guard, text, Thrown};

const FAILED: &str = "java/lang/IllegalStateException";

/// `EngineHost` on the Kotlin side.
struct JavaHost {
    vm: JavaVM,
    object: GlobalRef,
}

impl JavaHost {
    fn wrap(env: &mut JNIEnv, object: &JObject) -> Result<Arc<dyn Host>, Thrown> {
        Ok(Arc::new(Self { vm: env.get_java_vm()?, object: env.new_global_ref(object)? }))
    }

    /// Calls into Kotlin from any thread. A failure there counts as "not available".
    fn call<T>(&self, body: impl FnOnce(&mut JNIEnv) -> jni::errors::Result<Option<T>>) -> Option<T> {
        let mut env = self.vm.attach_current_thread_permanently().ok()?;
        let result = env.with_local_frame(8, body);
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_describe();
            let _ = env.exception_clear();
        }
        result.ok().flatten()
    }
}

impl Host for JavaHost {
    fn open(&self, uri: &str) -> Option<OwnedFd> {
        self.call(|env| {
            let uri = env.new_string(uri)?;
            let fd =
                env.call_method(&self.object, "openFd", "(Ljava/lang/String;)I", &[(&uri).into()])?.i()?;
            Ok(owned(fd))
        })
    }

    fn text(
        &self,
        style: &TextStyle,
        canvas: (u32, u32),
        scale: u32,
        letters: Option<u32>,
    ) -> Option<Lettering> {
        let style = serde_json::to_string(style).ok()?;
        self.call(|env| {
            let style = env.new_string(style)?;
            let letters = letters.map_or(-1, |n| n as jint);
            let numbers = [canvas.0 as jint, canvas.1 as jint, scale as jint, letters].map(JValue::Int);
            let drawn = env
                .call_method(
                    &self.object,
                    "rasterizeText",
                    "(Ljava/lang/String;IIII)Lapp/salep/editor/media/DrawnText;",
                    &[(&style).into(), numbers[0], numbers[1], numbers[2], numbers[3]],
                )?
                .l()?;
            if drawn.is_null() {
                return Ok(None);
            }
            let bitmap = env.get_field(&drawn, "bitmap", "Landroid/graphics/Bitmap;")?.l()?;
            let detail = env.get_field(&drawn, "detail", "F")?.f()?;
            Ok(pixels(env, &bitmap).map(|pixels| Lettering { pixels, detail }))
        })
    }
}

fn owned(fd: jint) -> Option<OwnedFd> {
    (fd >= 0).then(|| unsafe { OwnedFd::from_raw_fd(fd) })
}

/// Copies an ARGB_8888 bitmap, whose bytes are RGBA in memory.
fn pixels(env: &JNIEnv, bitmap: &JObject) -> Option<Pixels> {
    let (env, bitmap) = (env.get_raw(), bitmap.as_raw());
    unsafe {
        let mut info: ndk_sys::AndroidBitmapInfo = std::mem::zeroed();
        let mut data = std::ptr::null_mut();
        if ndk_sys::AndroidBitmap_getInfo(env, bitmap, &mut info) != 0
            || ndk_sys::AndroidBitmap_lockPixels(env, bitmap, &mut data) != 0
        {
            return None;
        }
        let row = info.width as usize * 4;
        let mut rgba = Vec::with_capacity(row * info.height as usize);
        for y in 0..info.height as usize {
            let start = data.cast::<u8>().add(y * info.stride as usize);
            rgba.extend_from_slice(std::slice::from_raw_parts(start, row));
        }
        ndk_sys::AndroidBitmap_unlockPixels(env, bitmap);
        Some(Pixels { width: info.width, height: info.height, rgba })
    }
}

/// # Safety
/// `handle` must come from `create` and not have been destroyed.
unsafe fn preview<'a>(handle: jlong) -> &'a Preview {
    &*(handle as *const Preview)
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_create(
    env: JNIEnv,
    _: JObject,
    host: JObject,
) -> jlong {
    guard(env, 0, |env| Ok(Box::into_raw(Box::new(Preview::new(JavaHost::wrap(env, &host)?))) as jlong))
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_destroy(_: JNIEnv, _: JObject, handle: jlong) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut Preview) });
    }
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_setProject(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    session: jlong,
) {
    guard(env, (), |_| {
        let project = unsafe { editor(session) }.project().clone();
        unsafe { preview(handle) }.set_project(project);
        Ok(())
    });
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_setSurface(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    surface: JObject,
    width: jint,
    height: jint,
) {
    guard(env, (), |env| {
        let window = if surface.is_null() {
            None
        } else {
            unsafe {
                Window::from_owned(ndk_sys::ANativeWindow_fromSurface(env.get_raw(), surface.as_raw()).cast())
            }
        };
        let size = (width.max(1) as u32, height.max(1) as u32);
        unsafe { preview(handle) }.set_window(window.map(|w| (w, size)));
        Ok(())
    });
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_seek(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    frame: jlong,
) {
    unsafe { preview(handle) }.seek(frame);
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_play(_: JNIEnv, _: JObject, handle: jlong) {
    unsafe { preview(handle) }.play();
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_pause(_: JNIEnv, _: JObject, handle: jlong) {
    unsafe { preview(handle) }.pause();
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_rest(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
    on: jboolean,
) {
    unsafe { preview(handle) }.rest(on != JNI_FALSE);
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_frame(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jlong {
    unsafe { preview(handle) }.frame()
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_playing(
    _: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jboolean {
    unsafe { preview(handle) }.playing().into()
}

/// Takes over `fd`.
#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_probe(
    env: JNIEnv,
    _: JObject,
    fd: jint,
    picture: jboolean,
) -> jstring {
    guard(env, std::ptr::null_mut(), |env| {
        let file = owned(fd).ok_or_else(|| Thrown::new(FAILED, "no file"))?;
        let found = probe(file, picture != JNI_FALSE).map_err(|e| Thrown::new(FAILED, e.to_string()))?;
        let json = json!({
            "kind": found.kind,
            "uri": "",
            "name": "",
            "durationUs": found.duration_us,
            "width": found.width,
            "height": found.height,
            "rotation": found.rotation,
            "hasAudio": found.has_audio,
        });
        Ok(env.new_string(json.to_string())?.into_raw())
    })
}

/// Takes over `fd`. One byte for every step of a hundredth of a second.
#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_loudness(
    env: JNIEnv,
    _: JObject,
    fd: jint,
    from: jlong,
    steps: jint,
) -> jbyteArray {
    guard(env, std::ptr::null_mut(), |env| {
        let file = owned(fd).ok_or_else(|| Thrown::new(FAILED, "no file"))?;
        let steps = steps.clamp(0, 60_000) as usize;
        let loud = loudness(file, from.max(0), steps).map_err(|e| Thrown::new(FAILED, e.to_string()))?;
        Ok(env.byte_array_from_slice(&loud)?.into_raw())
    })
}

/// Takes over `fd`. Returns whether the film was finished, rather than cancelled.
#[no_mangle]
extern "system" fn Java_app_salep_editor_media_NativeMedia_export(
    env: JNIEnv,
    _: JObject,
    host: JObject,
    project: JString,
    fd: jint,
    codec: JString,
    mime: JString,
    width: jint,
    height: jint,
    num: jint,
    den: jint,
    bitrate: jint,
    listener: JObject,
) -> jboolean {
    guard(env, JNI_FALSE, |env| {
        let file = owned(fd).ok_or_else(|| Thrown::new(FAILED, "no file"))?;
        let project =
            store::load(&text(env, &project)?).map_err(|_| Thrown::new(FAILED, "unreadable project"))?;
        let (codec, mime) = (text(env, &codec)?, text(env, &mime)?);
        let positive = |v: jint| v.max(0) as u32;
        let target = FrameRate::new(positive(num), positive(den))
            .and_then(|rate| Target::new(&project, positive(width), positive(height), rate).ok())
            .ok_or_else(|| Thrown::new(FAILED, "no film of this kind"))?;
        let settings = Settings { codec: &codec, mime: &mime, bitrate: bitrate.max(1) as u32, target };
        let host = JavaHost::wrap(env, &host)?;
        let outcome = export(host, &project, file, &settings, |done, all| {
            env.call_method(&listener, "onProgress", "(JJ)Z", &[JValue::Long(done), JValue::Long(all)])
                .and_then(|go_on| go_on.z())
                .unwrap_or(false)
        });
        match outcome {
            Ok(Outcome::Finished) => Ok(JNI_TRUE),
            Ok(Outcome::Cancelled) => Ok(JNI_FALSE),
            Ok(Outcome::Unreadable) => Err(Thrown::new("java/io/FileNotFoundException", "a clip")),
            Err(e) => Err(Thrown::new(FAILED, e.to_string())),
        }
    })
}
