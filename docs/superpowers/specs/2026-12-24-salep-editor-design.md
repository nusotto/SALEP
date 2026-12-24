# SALEP — kare-hassas mobil video düzenleyici: tasarım

Durum: onaylandı (24.12.2026), MP4 dışa aktarma dahil.

## Amaç

Boş bir tuvalle başlayan, çok kanallı, yalın ve hızlı bir Android video düzenleyici.
Asıl hedef: uzun projelerde bile kesimlerin kaymaması. Zaman hesabının hiçbir yerinde
kayan noktalı saniye yoktur.

## Hedefler

- Çözünürlük, en-boy oranı ve sabit kare hızı seçilerek proje oluşturma.
- Video, görsel, metin ve ses için sınırsız sayıda, sıralanabilir (z-index) kanal; ekle, sil,
  sürükleyerek sırala, gizle, kilitle, sessize al.
- Klip taşıma (yatay ve uyumlu kanallar arasında dikey), playhead'den bölme, baştan/sondan
  kırpma, metin stili ve süresi.
- Quantize to Frames ayarı; ses için alt-kare hassasiyeti.
- Donanım hızlandırmalı önizleme ve aynı çizim motoruyla MP4 (H.264 + AAC) çıktısı.
- Klipler arası 32 hazır geçiş.
- Geri al/yinele, otomatik kayıt, Türkçe ve İngilizce arayüz.

## Hedef dışı

Efekt, keyframe animasyonu, hız değiştirme, bulut, hesap, şablon mağazası.

## Kaçınılacaklar

- Kesimlerin bir kare bile kayması ya da iki klip arasında yarım kare boşluk oluşması.
- Önizlemede görünenin çıktıda farklı olması.
- Arayüzde süs: gölge yığınları, gereksiz animasyon, reklam benzeri kartlar.

## Kısıtlar

- `compileSdk`/`targetSdk` 36, `minSdk` 30 (Android 11).
- Android 16: kenardan kenara yerleşim zorunlu; geniş ekranda yön kilidi yok sayılır, yerleşim
  uyarlanır; tahminli geri hareketi açık; yerel kitaplıklar 16 KB sayfaya hizalı.
- Rust: proje modeli, düzenleme kuralları, kod çözme, katman birleştirme, ses karıştırma, çıktı.
- Kotlin: arayüz, dosya seçimi, metnin görüntüye çevrilmesi (Android'in yazı motoru).

## Zaman modeli

- `FrameRate { num, den }` indirgenmiş kesir: 24000/1001, 24, 25, 30000/1001, 30, 50, 60000/1001, 60.
- Görsel klipler tam sayı **kare**, ses klipleri 48 kHz **örnek** olarak saklanır.
- Kare → örnek dönüşümü tek yerde, `i128` ara değerle ve aşağı yuvarlayarak yapılır:
  `sample(f) = floor(f * 48000 * den / num)`. Bir karenin bitişi daima sonraki karenin başıdır;
  bu yüzden boşluk veya bindirme oluşamaz.
- Medya motorunun mikrosaniye/nanosaniye değerleri yalnızca sınırda, tam sayıdan türetilir.

### Quantize to Frames

| | Açık | Kapalı |
|---|---|---|
| Video, görsel, metin, playhead | tam kare | tam kare |
| Ses kanalı | tam kare | örnek hassasiyeti |
| "Alt-kare" işaretli ses kanalı | örnek hassasiyeti | örnek hassasiyeti |

### Farklı kare hızlı kaynak

- Klibin kaynağa göre başlangıcı proje karesi cinsinden tutulur.
- Her proje karesi için, o karenin başlangıç anında ekranda olan kaynak karesi seçilir
  (PTS değeri hedefi aşmayan son kare).
- Kaynak süresi tam proje karesine aşağı yuvarlanır; son karede boş görüntü olmaz.

## Düzenleme kuralları

- Aynı kanalda klipler üst üste binemez; dolu yere bırakılan klip en yakın uygun boşluğa oturur,
  yer yoksa eski yerine döner.
- Video ve görsel klipler birbirinin kanalına geçebilir. Metin yalnız metin, ses yalnız ses kanalına.
- Kilitli kanalda klip eklenemez, taşınamaz, kırpılamaz, bölünemez, silinemez, biçimlenemez.
- Kırpma, kaynağın sınırını ve komşu klibi aşamaz; klip en az bir kare (ses: bir örnek) kalır.
- Her değişiklik tek bir komuttur; geri al/yinele bunun üzerinden çalışır.
- Kompozisyon ayarı değişmez bir değerdir; yalnızca denetimli bir güncelleme komutuyla değişir.
  Kare hızı değişirse görsel klipler yeni ızgaraya, bitişik kesimler bitişik kalacak şekilde taşınır.

### Geçişler

- Geçiş bir kesime aittir ve kesimden sonra gelen klipte saklanır (tür ve kare cinsinden süre).
  Kesim de filmin süresi de değişmez; geçiş kesimin iki yanına yarı yarıya yayılır.
- İki klip de o sırada kırpılmış kısmından devam eder. Kaynakta öyle bir kısım yoksa ilk ya da
  son kare donar.
- En çok 3 saniye sürer, ama iki klibin kısasından uzun olamaz. Böylece art arda iki geçiş hiç
  üst üste gelmez.
- Klipler artık birbirine değmiyorsa geçiş silinir. Taşınan klip geçişini götürmez, bölünme yeri
  düz kesmedir.
- Videoların kendi sesi geçiş boyunca eşit yükseklikte birinden diğerine geçer. Ses kanallarında
  geçiş yoktur.

## Approaches

1. **Seçilen — Rust çekirdek + NDK MediaCodec + OpenGL ES.** Çözülen kare GPU'da kalır, önizleme ve
   çıktı aynı kodu kullanır, kitaplık küçüktür. Bedeli: NDK ile elle yazılan bağlama katmanı.
2. **Rust modeli + Media3 (Kotlin) oynatma.** Daha az kod; ancak medya işleme Rust dışına çıkar,
   önizleme/çıktı tutarlılığı Media3'e bağlı kalır. İstekle çelişiyor.
3. **Rust + FFmpeg.** Her biçimi açar; ancak yazılımsal kod çözme telefonda yavaş, paket büyük,
   lisans yükü var.

## Yapı

- `core/salep-core` — saf Rust; zaman, kompozisyon, kanal, klip, komut, geçmiş, kayıt biçimi, çizim
  planı ve ses karıştırma. Masaüstünde test edilir.
- `core/salep-media` — Android'e özgü Rust; kod çözücü, GLES birleştirici, ses çıkışı, kodlayıcı.
- `core/salep-jni` — Kotlin köprüsü. Arayüze anlık görüntü (snapshot) verir, komut alır.
- `app` — Jetpack Compose arayüzü.

## Yapana bırakılanlar

Sürüm seçimleri, renk paleti, simgeler, kayıt biçiminin ayrıntıları, tampon boyutları.

## Doğrulama

Rust birim ve özellik testleri, Kotlin birim testleri, arayüz ekran görüntüsü testleri ve APK derlemesi
bu ortamda çalışır. Donanım kod çözücüsü ve gerçek oynatma akıcılığı fiziksel cihazda denenmelidir.
