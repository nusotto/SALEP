//! `NativeCore`: editing.

use std::sync::{Mutex, MutexGuard, PoisonError};

use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jfloatArray, jint, jlong, jstring, JNI_FALSE};
use jni::JNIEnv;
use salep_core::composition::{dimensions, Composition};
use salep_core::edit::{resolve_lift, resolve_move, resolve_trim, Edge, EditError};
use salep_core::history::Editor;
use salep_core::model::Project;
use salep_core::output::{film_bytes, video_bitrate};
use salep_core::plan::{outline, Quad};
use salep_core::store::{self, LoadError};
use salep_core::time::FrameRate;
use salep_core::view::view;

use crate::{guard, text, Thrown, EDIT_EXCEPTION, LOAD_EXCEPTION};

const NOTHING: jlong = -1;

/// Said instead of a position, which can lie before the start of the film.
const NOWHERE: jlong = jlong::MIN;

fn open(editor: Editor) -> jlong {
    Box::into_raw(Box::new(Mutex::new(editor))) as jlong
}

/// # Safety
/// `handle` must come from `open` and not have been destroyed.
pub(crate) unsafe fn editor<'a>(handle: jlong) -> MutexGuard<'a, Editor> {
    (*(handle as *const Mutex<Editor>)).lock().unwrap_or_else(PoisonError::into_inner)
}

fn refused(e: EditError) -> Thrown {
    Thrown::new(EDIT_EXCEPTION, e.code())
}

fn rate(num: jint, den: jint) -> Result<FrameRate, Thrown> {
    let positive = |v: jint| u32::try_from(v).unwrap_or(0);
    FrameRate::new(positive(num), positive(den))
        .ok_or_else(|| Thrown::new("java/lang/IllegalArgumentException", "invalid frame rate"))
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_create(
    env: JNIEnv,
    _: JObject,
    name: JString,
    width: jint,
    height: jint,
    num: jint,
    den: jint,
) -> jlong {
    guard(env, 0, |env| {
        let rate = rate(num, den)?;
        let canvas = Composition::new(width.max(0) as u32, height.max(0) as u32, rate)
            .map_err(|e| Thrown::new("java/lang/IllegalArgumentException", e.to_string()))?;
        Ok(open(Editor::new(Project::new(text(env, &name)?, canvas))))
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_load(
    env: JNIEnv,
    _: JObject,
    json: JString,
) -> jlong {
    guard(env, 0, |env| {
        let project = store::load(&text(env, &json)?).map_err(|e| {
            let code = match e {
                LoadError::TooNew => "tooNew".into(),
                LoadError::Damaged(why) => format!("damaged: {why}"),
            };
            Thrown::new(LOAD_EXCEPTION, code)
        })?;
        Ok(open(Editor::new(project)))
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_destroy(_: JNIEnv, _: JObject, handle: jlong) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut Mutex<Editor>) });
    }
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_view(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    guard(env, std::ptr::null_mut(), |env| {
        let editor = unsafe { editor(handle) };
        let json = view(&editor);
        Ok(env.new_string(json)?.into_raw())
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_save(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jstring {
    guard(env, std::ptr::null_mut(), |env| {
        let json = store::save(unsafe { editor(handle) }.project());
        Ok(env.new_string(json)?.into_raw())
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_apply(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    command: JString,
    merge: jboolean,
) -> jlong {
    guard(env, NOTHING, |env| {
        let command = serde_json::from_str(&text(env, &command)?)
            .map_err(|e| Thrown::new("java/lang/IllegalArgumentException", e.to_string()))?;
        let id = unsafe { editor(handle) }.apply(command, merge != JNI_FALSE).map_err(refused)?;
        Ok(id.map_or(NOTHING, jlong::from))
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_undo(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jboolean {
    guard(env, JNI_FALSE, |_| Ok(unsafe { editor(handle) }.undo().into()))
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_redo(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
) -> jboolean {
    guard(env, JNI_FALSE, |_| Ok(unsafe { editor(handle) }.redo().into()))
}

/// Called for every move of a finger, so refusal is a value and not an exception.
#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_resolveMove(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    clip: jint,
    track: jint,
    at: jlong,
) -> jlong {
    guard(env, NOWHERE, |_| {
        let editor = unsafe { editor(handle) };
        Ok(resolve_move(editor.project(), clip as u32, track as u32, at).unwrap_or(NOWHERE))
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_resolveLift(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    clip: jint,
    to: jint,
    at: jlong,
) -> jlong {
    guard(env, NOWHERE, |_| {
        let editor = unsafe { editor(handle) };
        Ok(resolve_lift(editor.project(), clip as u32, to.max(0) as usize, at).unwrap_or(NOWHERE))
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_resolveTrim(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    clip: jint,
    end: jboolean,
    at: jlong,
) -> jlong {
    let edge = if end != JNI_FALSE { Edge::End } else { Edge::Start };
    guard(env, NOWHERE, |_| {
        let editor = unsafe { editor(handle) };
        Ok(resolve_trim(editor.project(), clip as u32, edge, at).unwrap_or(NOWHERE))
    })
}

/// Where the clip was put for sample `at`, as JSON; null for a sound.
#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_placementAt(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    clip: jint,
    at: jlong,
) -> jstring {
    guard(env, std::ptr::null_mut(), |env| {
        let placement = unsafe { editor(handle) }.project().placement_at(clip as u32, at);
        let Some(placement) = placement else { return Ok(std::ptr::null_mut()) };
        let json = serde_json::to_string(&placement).unwrap_or_default();
        Ok(env.new_string(json)?.into_raw())
    })
}

/// Left, top, width, height and clockwise degrees of the clip on the canvas; null for a sound.
#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_outline(
    env: JNIEnv,
    _: JObject,
    handle: jlong,
    clip: jint,
    at: jlong,
    text_width: jint,
    text_height: jint,
) -> jfloatArray {
    guard(env, std::ptr::null_mut(), |env| {
        let text = (text_width.max(0) as u32, text_height.max(0) as u32);
        let quad = outline(unsafe { editor(handle) }.project(), clip as u32, at, text);
        let Some(Quad { x, y, w, h, turn }) = quad else { return Ok(std::ptr::null_mut()) };
        let numbers = env.new_float_array(5)?;
        env.set_float_array_region(&numbers, 0, &[x, y, w, h, turn])?;
        Ok(numbers.into_raw())
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_frameToSample(
    env: JNIEnv,
    _: JObject,
    num: jint,
    den: jint,
    frame: jlong,
) -> jlong {
    guard(env, 0, |_| Ok(rate(num, den)?.frame_to_sample(frame)))
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_sampleToFrame(
    env: JNIEnv,
    _: JObject,
    num: jint,
    den: jint,
    sample: jlong,
) -> jlong {
    guard(env, 0, |_| Ok(rate(num, den)?.sample_to_frame_round(sample)))
}

/// Width in the upper and height in the lower 32 bits.
#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_dimensions(
    env: JNIEnv,
    _: JObject,
    short_edge: jint,
    aspect_w: jint,
    aspect_h: jint,
) -> jlong {
    guard(env, 0, |_| {
        let (w, h) = dimensions(short_edge.max(0) as u32, aspect_w.max(1) as u32, aspect_h.max(1) as u32);
        Ok(((w as jlong) << 32) | h as jlong)
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_videoBitrate(
    env: JNIEnv,
    _: JObject,
    width: jint,
    height: jint,
    num: jint,
    den: jint,
    quality: jint,
) -> jint {
    guard(env, 0, |_| {
        let size = (width.max(0) as u32, height.max(0) as u32);
        Ok(video_bitrate(size, rate(num, den)?, quality.max(0) as u32) as jint)
    })
}

#[no_mangle]
extern "system" fn Java_app_salep_editor_core_NativeCore_filmBytes(
    env: JNIEnv,
    _: JObject,
    bitrate: jint,
    samples: jlong,
) -> jlong {
    guard(env, 0, |_| Ok(film_bytes(bitrate.max(0) as u32, samples)))
}
