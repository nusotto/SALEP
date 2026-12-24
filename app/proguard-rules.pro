# Looked up by name from Rust.
-keepclasseswithmembernames class * { native <methods>; }
-keep class app.salep.editor.core.EditException { <init>(java.lang.String); }
-keep class app.salep.editor.core.ProjectLoadException { <init>(java.lang.String); }
-keep class app.salep.editor.media.EngineHost { int openFd(java.lang.String); android.graphics.Bitmap rasterizeText(java.lang.String, int, int, int); }
-keep interface app.salep.editor.media.ExportListener { boolean onProgress(long); }
