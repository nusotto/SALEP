//! The boundary with Kotlin. Nothing here decides anything; it only translates.

mod editor;
#[cfg(target_os = "android")]
mod media;

use jni::objects::JString;
use jni::JNIEnv;

const EDIT_EXCEPTION: &str = "app/salep/editor/core/EditException";
const LOAD_EXCEPTION: &str = "app/salep/editor/core/ProjectLoadException";

/// A failure that becomes a Java exception.
struct Thrown {
    class: &'static str,
    message: String,
}

impl Thrown {
    fn new(class: &'static str, message: impl Into<String>) -> Self {
        Self { class, message: message.into() }
    }
}

impl From<jni::errors::Error> for Thrown {
    fn from(e: jni::errors::Error) -> Self {
        Self::new("java/lang/IllegalStateException", e.to_string())
    }
}

/// Runs `body`, turning errors and panics into Java exceptions instead of crashing the app.
fn guard<'l, T>(
    mut env: JNIEnv<'l>,
    fallback: T,
    body: impl FnOnce(&mut JNIEnv<'l>) -> Result<T, Thrown>,
) -> T {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| body(&mut env)));
    let thrown = match result {
        Ok(Ok(value)) => return value,
        Ok(Err(thrown)) => thrown,
        Err(_) => Thrown::new("java/lang/IllegalStateException", "the core panicked"),
    };
    // An exception that is already on its way says more than ours would.
    if !env.exception_check().unwrap_or(true) {
        let _ = env.throw_new(thrown.class, thrown.message);
    }
    fallback
}

fn text(env: &mut JNIEnv, s: &JString) -> Result<String, Thrown> {
    Ok(env.get_string(s)?.into())
}
