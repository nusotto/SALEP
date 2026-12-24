# SALEP

Android için kare hassasiyetinde, çok kanallı bir video düzenleyici. Zaman çizelgesi, düzenleme kuralları, önizleme ve MP4 çıktısı Rust ile; arayüz Kotlin ve Jetpack Compose ile yazıldı.

- Tuvalin boyutunu, en-boy oranını ve sabit kare hızını (23,976'dan 60'a) proje başında seçersin.
- Video, görsel, metin ve ses için istediğin kadar kanal ekler, sürükleyerek sıralar, gizler, kilitler, sessize alırsın.
- Cetvele dokunarak o ana gider, bütün videoyu gösteren şeritle uzağa atlar, düğmelerle kare kare ilerler ya da süreye dokunup gideceğin zamanı yazarsın. Çizgi, yakınındaki kesimlere tutunur.
- Klipleri kaydırır, uyumlu kanallar arasında taşır, böler, iki ucundan kırparsın.
- Yan yana iki klibin arasındaki düğmeden 32 hazır geçişten birini seçersin: yumuşak, itme ve silme, şekiller, hareketli, üç boyutlu ve komik. Üç boyutlularda eski görüntü takla atar, fırlar, sayfa gibi çevrilir ya da cam gibi kırılır; yenisi arkasından çıkar. Süresini ayarlar, istersen kanaldaki bütün kesimlere uygularsın. Videonun süresi değişmez.
- "Hizala" açıkken her şey karelere oturur. Kapalıyken görüntü yine karelerde kalır, ses serbest kalır. Tek bir ses kanalını kare aralarına da açabilirsin.
- Sonucu H.264 ve AAC içeren bir MP4 olarak Movies/SALEP klasörüne kaydeder.

Android 11 (API 30) ve üstünde çalışır, Android 16'yı (API 36) hedefler. Arayüz Türkçe ve İngilizce.

## Derleme

Gerekenler: JDK 21, Android SDK (platform 36, build-tools 36.0.0, NDK 28.2.13676358) ve Rust.

```bash
rustup target add aarch64-linux-android x86_64-linux-android
```

```bash
./gradlew :app:assembleDebug
```

Rust çekirdeğini Gradle kendisi derler. APK `app/build/outputs/apk/debug` altına çıkar.

Yayın sürümünü (`assembleRelease`) kendi anahtarınla imzalaman gerekir. Bunu GitHub'da yapan akış aşağıda.

## Sürüm yayımlama

`.github/workflows/release.yml` bütün denetimleri koşar, yayın sürümünü derler, senin anahtarınla imzalar ve APK'yı GitHub'da Release olarak yayımlar. Önce bir kez anahtar hazırlarsın:

1. Anahtarı üret. Soracağı parolayı kendin seçersin.

   ```bash
   keytool -genkeypair -keystore salep.p12 -storetype PKCS12 -alias salep -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=SALEP"
   ```

2. Dosyayı metne çevir ve çıkan metnin tamamını kopyala.

   ```bash
   base64 < salep.p12
   ```

   Windows'ta PowerShell ile:

   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\salep.p12"))
   ```

3. Depoda **Settings → Secrets and variables → Actions** altına iki sır ekle: `SIGNING_KEY` bu metin, `SIGNING_PASSWORD` parola.
4. `salep.p12` dosyasını ve parolayı güvenli bir yerde yedekle, depoya koyma. Kaybolursa yeni sürümler eskilerin üstüne kurulamaz.

Sonra her sürümde **Actions → Release → Run workflow** ile numarayı yazman yeter. Numara `0.2.0` biçimindedir ve öncekinden büyük olmalıdır. Bir şey eksikse akış uzun derlemeden önce durur ve nedenini söyler.

## Testler

| Komut | Neyi sınar |
| --- | --- |
| `cd core && cargo test --workspace` | Zaman, düzenleme, geri alma, kayıt, ses karıştırma; birleştiriciyi Mesa'nın yazılımsal GPU'sunda |
| `./gradlew :app:testDebugUnitTest` | Arayüzü bilgisayarda, gerçek Rust çekirdeğiyle. Ekran görüntüleri `app/build/screens` altına çıkar |
| `./gradlew :app:connectedDebugAndroidTest` | Cihazın gerçek kod çözücü ve kodlayıcısıyla önizlemeyi, çıktıyı ve baştan sona kullanımı |

Birleştirici testleri için Linux'ta `libegl1`, `libegl-mesa0` ve `libgles2` paketleri gerekir.

İlk iki satır, clippy, Android lint ve APK derlemesi her PR'da GitHub Actions'ta da koşar (`.github/workflows/ci.yml`). Cihaz testleri orada yalnızca derlenir; onları bir telefon veya emülatörde kendin çalıştırman gerekir.

## Yapı

```
core/salep-core    Zaman modeli, proje, düzenleme komutları, çizim ve ses planı. Android'i bilmez.
core/salep-media   Kod çözme, GLES birleştirici, ses çıkışı, önizleme ve MP4.
core/salep-jni     Kotlin ile sınır. Karar vermez, yalnızca çevirir.
app                Arayüz, dosya seçme, kayıt, ön plan hizmeti.
```

**Zaman tam sayıdır.** Kare hızı 30000/1001 gibi bir kesirdir. Görüntü klipleri kare numarasıyla, ses klipleri 48 kHz örnek numarasıyla saklanır. Hiçbir yerde ondalıklı saniye yoktur, o yüzden uzun projelerde kayma birikmez. Hizalama yalnızca Rust tarafında yapılır.

**Kaynağın kare hızı projeninkine uyarlanır.** Her proje karesinde, kaynakta o anda gösterilmesi gereken en yeni kare çizilir. Süre değişmez.

**Önizleme ve çıktı aynı koddan geçer.** İkisi de aynı planı aynı birleştiriciyle çizer. Önizlemenin saati hoparlördür; görüntü geç kalırsa kare atlar. Çıktı hiçbir kareyi atlamaz.

Ayrıntılar: [tasarım](docs/superpowers/specs/2026-12-24-salep-editor-design.md).

## Bilinen sınırlar

- Dosyalar projeye kopyalanmaz. Asıl dosya silinirse klip "Dosya bulunamadı" der ve çıktı başlamaz.
- Android, SALEP'in seçtiğin en çok 512 dosyaya erişimini hatırlar. Kullanılmayanlar proje kapanınca ve silinince bırakılır. Sınıra gelince uygulama uyarır.
- Android, arka planda çıktı almaya günde birkaç saat izin verir. Süre dolunca çıktı durur ve uygulama nedenini söyler.
- Geçiş, kliplerin kırpılmış kısmını gösterir. O kısım yoksa ilk ya da son kare donar. Bölünüp hiç kırpılmamış bir klibin iki yarısı arasında çapraz geçiş ve silme görünmez, çünkü iki yanda aynı görüntü sürer.
- Geçiş sırasında iki video birden çözülür. Yavaş telefonlarda önizleme o anda kare atlayabilir; çıktı hiç kare atlamaz.
- HDR videolar SDR'ye çevrilir. Çevirmeyi desteklemeyen cihazlarda renkler soluk görünebilir.
- Aynı karede üst üste altıdan fazla video, telefonun kod çözücü sınırına takılabilir.
