# SALEP Editör Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Kare-hassas Rust çekirdeği ve Compose arayüzü olan, MP4 çıktısı verebilen Android 16 uyumlu video düzenleyici.

**Architecture:** `salep-core` saf Rust'tır ve bütün zaman/düzenleme kararlarını verir. `salep-media` NDK kod çözücü, GLES birleştirici, AAudio ve kodlayıcıyı içerir; önizleme ve çıktı aynı birleştirici ile karıştırıcıyı kullanır. Kotlin, komutları ve anlık görüntüyü JSON olarak `salep-jni` üzerinden taşır.

**Tech Stack:** Rust 2021 (serde, glow, khronos-egl, ndk-sys, jni 0.21), NDK 28.2, AGP 8.13, Kotlin 2.2, Compose, Material 3, kotlinx.serialization, Robolectric.

**Spec:** docs/superpowers/specs/2026-12-24-salep-editor-design.md

## Global Constraints

- `compileSdk`/`targetSdk` 36, `minSdk` 30; ABI: `arm64-v8a`, `x86_64`; paket `app.salep.editor`.
- `.so` dosyalarında LOAD hizası ≥ 0x4000.
- Zaman değerleri yalnızca tam sayı: kare veya 48 000 Hz örnek. `salep-core` zaman kodunda `f32`/`f64` yok (ses genliği ve ekran geometrisi hariç).
- Arayüzden gelen her konum **örnek** birimindedir; kareye oturtma yalnızca Rust'ta yapılır.
- Görsel klip birimi kare, ses klip birimi örnek ("kanalın birimi").
- Bütün metinler `values/` (İngilizce) ve `values-tr/` (Türkçe) içinde.

## Review Focus

1. Dik çekilmiş telefon videosu (`rotation-degrees` 90): dik görünmeli, en-boy oranı bozulmamalı → Task 5.
2. Kaynak dosya sonradan silinmiş ya da izni düşmüş: proje açılmalı, klip "kayıp" görünmeli, çıktı anlaşılır hatayla durmalı → Task 8, 11.
3. Değişken kare hızlı kaynak: seçilen kare daima PTS ≤ hedef olan son kare olmalı → Task 5.
4. 44,1 kHz veya mono ses: perde ve süre değişmemeli → Task 5.
5. Playhead klip sınırındayken ya da klip dışındayken bölme: sıfır uzunlukta klip oluşmamalı → Task 3.

## Dosya yapısı

- `core/Cargo.toml` çalışma alanı; `core/salep-core/src/{lib,time,composition,model,place,edit,history,store,view,plan,select,resample,mix}.rs`
- `core/salep-media/src/{lib,egl,compositor,ffi,probe,decode_video,decode_audio,image,engine,audio_out,export}.rs`; `egl` ve `compositor` masaüstünde de derlenir, kalanı `cfg(target_os="android")`.
- `core/salep-jni/src/{lib,editor,engine}.rs`
- `app/src/main/kotlin/app/salep/editor/{core,data,media,ui}/…`

---

### Task 1: Zaman modeli

**Files:** Create `core/Cargo.toml`, `core/salep-core/{Cargo.toml,src/lib.rs,src/time.rs}`

**Interfaces — Produces:**
```rust
pub const SAMPLE_RATE: i64 = 48_000;
pub const PTS_SLACK_US: i64 = 600;              // kapsayıcı PTS yuvarlama payı
pub struct FrameRate { num: u32, den: u32 }     // new(num, den) -> Option<Self>, indirger
impl FrameRate {
  pub const PRESETS: [FrameRate; 8];            // 24000/1001 24 25 30000/1001 30 50 60000/1001 60
  pub fn frame_to_sample(self, f: i64) -> i64;  // floor(f*48000*den/num)
  pub fn sample_to_frame_floor(self, s: i64) -> i64; // frame_to_sample(f) <= s olan en büyük f
  pub fn sample_to_frame_ceil(self, s: i64) -> i64;
  pub fn sample_to_frame_round(self, s: i64) -> i64; // eşitlikte sonraki kare
  pub fn frame_to_us(self, f: i64) -> i64; pub fn frame_to_ns(self, f: i64) -> i64;
  pub fn us_to_frames(self, us: i64) -> i64;    // süre: floor, PTS_SLACK_US payıyla
  pub fn convert_frame(self, f: i64, to: FrameRate) -> i64; // en yakın
}
```

- [ ] Testleri yaz: `frame_sample_roundtrip` (8 hızın her birinde f ∈ 0..20 000 ve 5 000 000 civarı: floor, ceil ve round üçü de `f` verir); `known_values` (29,97'de kare 1→1601, 5→8008; 30'da 1→1600); `boundaries_tile` (ardışık kare uzunlukları 1601 veya 1602 ve toplamı `frame_to_sample(n)`); `ten_hours_no_drift` (29,97'de 1 078 921 karenin örneği `i128` tam değerinin tabanı); `duration_tolerates_truncated_us` (33 366 µs → 1 kare); `rate_is_reduced` (60/2 == 30/1; 0 payda → None).
- [ ] `cargo test -p salep-core` başarısız → uygula (`i128` + `div_euclid`) → geçer → commit.

### Task 2: Kompozisyon ve model

**Files:** Create `composition.rs`, `model.rs`

**Interfaces — Produces:**
```rust
pub struct Composition { width, height, rate, background }  // alanlar private, getter'lı, Copy
Composition::new(w: u32, h: u32, rate: FrameRate) -> Result<Self, EditError> // çift, 16..=4096
pub fn dimensions(short_edge: u32, aspect_w: u32, aspect_h: u32) -> (u32, u32) // çifte yuvarlar
pub enum TrackKind { Video, Image, Text, Audio }  // accepts(ClipKind), is_audio()
pub struct Track { id: u32, kind, number: u32, visible, locked, muted, subframe: bool, clips: Vec<Clip> }
pub struct Clip { id: u32, start: i64, len: i64, source_in: i64, content: Content, placement: Placement }
pub enum Content { Media { asset: u32 }, Text(TextStyle) }
pub struct TextStyle { text, size: u16 /*tuval yüksekliğinin binde*/, color: u32, background: u32, bold, italic, align: Align }
pub struct Placement { x: i32, y: i32, scale: i32 }  // binde; varsayılan 500,500,1000
pub enum AssetKind { Video, Image, Audio }
pub struct Asset { id, kind, uri, name, duration_us: i64, width, height, rotation: u16, has_audio }
pub struct Project { name, composition, quantize: bool, tracks: Vec<Track> /*0 = en alt*/, assets, next_id }
```
- [ ] Testler: `dimensions` (1080,16:9→1920×1080; 9:16→1080×1920; 4:5→1080×1350; 21:9→2520×1080; 720,4:3→960×720); tek sayı/sınır dışı boyut reddi; `accepts` matrisi (Video↔Image, Text→Text, Audio→Audio).
- [ ] Uygula → geçer → commit.

### Task 3: Düzenleme komutları

**Files:** Create `place.rs`, `edit.rs`

**Interfaces — Produces:**
```rust
pub enum Command {  // serde tag = "type", camelCase
  UpdateComposition{composition}, SetQuantize{on}, AddTrack{kind}, RemoveTrack{track},
  MoveTrack{track,to}, SetTrack{track, flag: TrackFlag, on},   // Visible|Locked|Muted|Subframe
  AddAsset{asset}, InsertMedia{asset, track: Option<u32>, at}, InsertText{style, track: Option<u32>, at},
  MoveClip{clip, track, at}, TrimStart{clip, at}, TrimEnd{clip, at}, Split{clip, at},
  Nudge{clip, by}, DeleteClip{clip}, SetText{clip, style}, SetPlacement{clip, placement} } // at: örnek
pub enum EditError { Locked, Incompatible, NotFound, OutsideClip, NoRoom, Invalid }
pub fn apply(p: &mut Project, c: Command) -> Result<Option<u32>, EditError>; // etkilenen kimlik
pub fn resolve_move(p, clip, track, at) -> Result<i64, EditError>;           // kanal biriminde
pub fn resolve_trim(p, clip, edge: Edge, at) -> Result<i64, EditError>;
```
Kurallar: ses kanalı `quantize && !subframe` ise kare sınırına oturur. Dolu yere bırakma → istenen konuma en yakın, ızgaraya uyan boşluk (eşitlikte soldaki). `track: None` → o türde kilitsiz ve boş yeri olan en üst kanal; yoksa yeni kanal. Yeni görsel/metin süresi 3 sn, karede. Yeni görsel kanal en üste, ses kanalı en alta eklenir. Kareye oturan sesin bitişi sınıra ±1 örnek yakınsa sınıra çekilir (29,97'de kare uzunluğu 1601/1602 değiştiği için). Kilitli kanal silinemez; gizleme, sessize alma ve sıralama serbesttir. `Nudge.by`: karede ±1, serbest seste ±48 örnek (1 ms) katı.

- [ ] Testler: `visual_moves_land_on_frames` (quantize açık ve kapalı); `audio_snaps_only_when_quantized` (açık→kare, kapalı→ham örnek, `subframe`→ham örnek); `drop_on_occupied_goes_to_nearest_gap`; `adjacent_audio_never_overlaps_at_2997` (0..200 kare taşımada); `split_partitions_exactly` (len toplamı ve `source_in` sürekliliği); `split_at_edges_or_outside_fails` → `OutsideClip`, proje değişmez; `trim_stops_at_source_and_neighbour`; `trim_keeps_one_unit`; `locked_track_rejects_every_clip_edit`; `vertical_move_checks_compatibility`; `move_track_changes_z`; `rate_change_keeps_adjacent_cuts_adjacent`; `foreign_fps_length_floors_to_project_frames` (25 fps 1,00 sn → 29,97'de 29 kare); rastgele 20 000 komutluk `invariants_hold` (sıralı, bindirmesiz, len ≥ 1, kaynak sınırı içinde, ses kareye oturma).
- [ ] Uygula → geçer → commit.

### Task 4: Geçmiş, kayıt, görünüm

**Files:** Create `history.rs`, `store.rs`, `view.rs`

**Interfaces — Produces:**
```rust
pub struct Editor { .. } // new(Project), project(), apply(Command, merge: bool), undo()->bool, redo()->bool, can_undo(), can_redo()
pub fn save(&Project) -> String; pub fn load(&str) -> Result<Project, LoadError>; // {"version":1, ...}, yüklerken doğrular
pub fn view(&Editor) -> String; // JSON: composition, quantize, canUndo, canRedo, durationFrames, assets, tracks[clips[startSample,endSample,…]]
Project::duration_frames(&self) -> i64 // ses için yukarı yuvarlar
```
- [ ] Testler: `undo_redo_restores`, `merge_collapses_gesture`, `failed_command_adds_no_history`, `history_is_capped_at_100`, `save_load_roundtrip`, `load_rejects_overlap_and_future_version`, `duration_covers_partial_audio_frame`.
- [ ] Uygula → geçer → commit.

### Task 5: Çizim planı, kare seçimi, ses

**Files:** Create `plan.rs`, `select.rs`, `resample.rs`, `mix.rs`

**Interfaces — Produces:**
```rust
pub struct Layer { clip: u32, source: LayerSource, placement: Placement }
pub enum LayerSource { Video{asset: u32, target_us: i64}, Image{asset: u32}, Text(TextStyle) }
pub fn layers(p: &Project, frame: i64) -> Vec<Layer>;     // alttan üste, gizli kanal yok
pub fn upcoming(p: &Project, frame: i64, within: i64) -> Vec<(u32, u32, i64)>; // (clip, asset, ilk target_us)
pub struct Quad { x, y, w, h: f32 }  // tuval pikseli
pub fn fit(canvas: (u32,u32), content: (u32,u32), rotation: u16, pl: Placement) -> Quad;
pub struct FrameSelector; // new(target_us), offer(pts, last: bool) -> Choice{Replace, ShowHeld, ShowThis}
pub struct Segment { clip, asset, start, len, source_in: i64 } // örnek
pub fn segments(p: &Project) -> Vec<Segment>;             // sessiz kanallar hariç, video sesi dâhil
pub struct Resampler; // new(src_rate, src_channels), push(&[i16]), pull(&mut Vec<f32>) -> stereo 48k
pub fn mix_into(out: &mut [f32], input: &[f32]); pub fn limit(out: &mut [f32]);
```
- [ ] Testler: `layers_follow_track_order`, `hidden_track_is_skipped`, `muted_video_still_draws`, `portrait_video_fits_upright` (1920×1080 rot 90, 1080×1920 tuvalde tam kaplar), `selector_same_rate_hits_every_frame` (8 hız, PTS µs'ye yuvarlı), `selector_60_to_30_takes_even_frames`, `selector_vfr`, `selector_before_first_pts_shows_first`, `split_video_audio_is_gapless`, `resample_44100_mono_keeps_pitch_and_length` (1 sn 1 kHz → 48 000±1 örnek, sıfır geçişi 2000±2), `resample_48000_is_identity`.
- [ ] Uygula → geçer → commit.

### Task 6: Android iskeleti ve JNI köprüsü

**Files:** Create `core/salep-jni/*`, `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, wrapper, `app/build.gradle.kts` (cargo görevleri), `core/NativeCore.kt`, `core/Model.kt`, `core/EditorSession.kt`

**Interfaces — Produces:**
```kotlin
class EditorSession : AutoCloseable { // create(name, w, h, rate), load(json)
  val state: StateFlow<ProjectView>
  fun apply(c: Command, merge: Boolean = false): Int?   // EditException(code)
  fun undo(); fun redo(); fun resolveMove(clip, track, at): Long?; fun resolveTrim(clip, edge, at): Long?; fun save(): String }
data class FrameRate(num, den) { fun frameToSample(f: Long): Long; fun sampleToFrame(s: Long): Long } // Rust'a gider
```
- [ ] JVM testleri masaüstü için derlenen gerçek `.so` ile çalışır: `kotlin_command_json_matches_rust` (her komut türü), `locked_error_reaches_kotlin`, `ntsc_roundtrip`, `bad_json_throws_not_crashes`.
- [ ] `./gradlew :app:testDebugUnitTest :app:assembleDebug` geçer; `llvm-readelf -l` hizayı 0x4000 gösterir → commit.

### Task 7: Tema, ana ekran, yeni proje

**Files:** Create `ui/theme/*`, `ui/home/*`, `data/ProjectStore.kt`, `MainActivity.kt`, dizeler

- [ ] Testler: `ProjectStore` yaz/oku/sil ve bozuk dosyayı atlama; Compose: çözünürlük + oran + kare hızı seçimi önizlenen boyutu günceller ve doğru proje oluşturur.
- [ ] Uygula, ekran görüntüsüyle kontrol et → commit.

### Task 8: Düzenleyici ekranı ve zaman çizelgesi

**Files:** Create `ui/editor/{EditorScreen,EditorViewModel,Timeline,TrackHeader,TimelineState,TextSheet,Toolbar}.kt`, `media/PreviewEngine.kt` (arayüz)

**Interfaces — Produces:** `interface PreviewEngine { setProject(session); setSurface(Surface?, w, h); seek(frame); play(); pause(); val frame: Long; val playing: Boolean; release() }`

Playhead ortada sabittir; çizelge altında kayar. Yakınlaştırma tam sayı `samplesPerPx`. Kanal başlığında sürükleme tutamacı sıralar; göz, kilit, hoparlör düğmeleri vardır. Klip uzun basınca sürüklenir, seçili klipte uç tutamaçları kırpar. Hayalet klip Rust'ın `resolve*` sonucunu gösterir. Geniş ekranda önizleme ile çizelge yan yana gelmez, önizleme alanı büyür.

- [ ] Testler (Robolectric + gerçek Rust): klip sürükleme kareye oturur; dikey sürükleme kanal değiştirir; kilitli kanalda sürükleme etkisiz; bölme/geri al; başlık sürükleme z sırasını değiştirir; Quantize anahtarı; kayıp medya işareti.
- [ ] Uygula, ekran görüntüsüyle kontrol et → commit.

### Task 9: GLES birleştirici

**Files:** Create `core/salep-media/src/{egl,compositor}.rs`

**Interfaces — Produces:** `Compositor::new(gl) `, `draw(&self, canvas: (u32,u32), viewport: (i32,i32), items: &[DrawItem])`, `DrawItem { quad: Quad, texture, external: bool, uv: [f32; 8], premultiplied: bool }`, `uv_for(crop, buffer, rotation) -> [f32; 8]`, `upload_rgba(w, h, &[u8]) -> Texture`.

- [ ] Testler (Mesa llvmpipe, `glReadPixels`): üstteki katman alttakini örter; yarı saydam karışım; 90° dönüşte köşe renkleri; tuval dışına taşan katman kırpılır.
- [ ] Uygula → geçer → commit.

### Task 10: Kod çözme ve önizleme motoru

**Files:** Create `ffi.rs`, `probe.rs`, `decode_video.rs`, `decode_audio.rs`, `image.rs`, `engine.rs`, `audio_out.rs`, `salep-jni/src/engine.rs`, `media/NativeEngine.kt`, `media/EngineHost.kt` (`openFd(uri)`, `rasterizeText(styleJson, w, h)`), `media/AudioFocus.kt`

MediaCodec → AImageReader → AHardwareBuffer → EGLImage. Saat ses akışıdır; video ses konumuna göre kare seçer, geç kalırsa kare atlar. Kod çözücü havuzu en çok 6; bölünmüş klipte aynı kod çözücü devam eder; sonraki klip 15 kare önceden hazırlanır. Ses aygıtı değişirse akış yeniden açılır.

- [ ] İki ABI için derlenir, `clippy -D warnings` temiz; emülatörde duman testi → commit.

### Task 11: MP4 çıktısı

**Files:** Create `export.rs`, `media/ExportService.kt`, `ui/editor/ExportSheet.kt`

H.264 yüzey girişi + AAC-LC 48 kHz stereo 192 kb/s; kare PTS'i `frame_to_ns(f)`; `MediaStore` Movies/SALEP, `IS_PENDING`; API 35+ `mediaProcessing`, altında `dataSync` ön plan hizmeti; iptalde ve hatada yarım dosya silinir. Kayıp medya varsa başlamaz.

- [ ] Testler: `video_bitrate` ve `export_frame_times` (tam sayı, artan); emülatörde çıktı → `ffprobe` kare sayısı ve hızı → commit.

### Task 12: Uçtan uca doğrulama ve README

- [ ] Emülatör (KVM yok, yavaş) açılabilirse: içe aktar → böl → oynat → çıktı; açılamazsa neyin denenmediğini yaz.
- [ ] README: derleme adımları, yapı, sınırlar. Kod incelemesi, düzeltmeler, push, PR.
