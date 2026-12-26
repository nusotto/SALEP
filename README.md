# SALEP

Android için kare hassasiyetinde, çok kanallı bir video düzenleyici. Zaman çizelgesi, düzenleme kuralları, önizleme ve MP4 çıktısı Rust ile; arayüz Kotlin ve Jetpack Compose ile yazıldı.

- Tuvalin boyutunu, en-boy oranını ve sabit kare hızını (23,976'dan 60'a) proje başında seçersin. En-boy oranını sonradan da değiştirebilirsin.
- Video, görsel, metin ve ses için istediğin kadar kanal ekler, adlandırır, sürükleyerek ya da menüden sıralar, gizler, kilitler, sessize alırsın. Yeni görüntü katmanı yazıların altına gelir, böylece yazıyı örtmez.
- Bir klibi iki kanalın arasına bırakınca orada kendi kanalı açılır. Son klibi giden kanal kendiliğinden kalkar; adını verdiğin, boş eklediğin ve ana kanal kalır. Sürüklerken çizelge kenarlarda yukarı ve aşağı da kayar.
- Cetvele dokunarak o ana gider, bütün videoyu gösteren şeritle uzağa atlar, düğmelerle kare kare ilerler ya da süreye dokunup gideceğin zamanı yazarsın. Çizgi, yakınındaki kesimlere tutunur.
- Klipleri kaydırır, uyumlu kanallar arasında taşır, böler, iki ucundan kırpar, çoğaltırsın. Video kliplerinde kareleri, ses kliplerinde dalgayı görürsün.
- "Mıknatıs" açıkken ana kanalda boşluk kalmaz: sildiğin, kısalttığın ya da araya koyduğun her şeyde sonraki klipler ve onlara bağlı yazılar, sesler birlikte kayar. Kapatınca her klip bıraktığın yerde kalır.
- Görüntüyü önizlemenin üstünde parmakla taşır, iki parmakla büyütür ve döndürürsün. Aynısını panelde sayılarla da yaparsın; opaklık, ayna ve kırpma da oradadır. Anahtar karelerle zaman içinde hareket ettirirsin.
- Klibi 0,1× ile 10× arasında hızlandırır ya da yavaşlatırsın, sesin perdesi bozulmaz. Bir kareyi dondurursun. Sesi %200'e kadar açar, yumuşak başlatıp bitirir, videodan ayırırsın.
- Yazıya 11 gömülü fonttan birini, kontur, gölge ya da hazır bir stil verirsin. Emoji çıkartmaları eklersin. Her görüntüye ve yazıya giriş, çıkış ve döngü animasyonu koyabilirsin.
- Yan yana iki klibin arasındaki düğmeden 32 hazır geçişten birini seçersin: yumuşak, itme ve silme, şekiller, hareketli, üç boyutlu ve komik. Üç boyutlularda eski görüntü takla atar, fırlar, sayfa gibi çevrilir ya da cam gibi kırılır; yenisi arkasından çıkar. Süresini ayarlar, istersen kanaldaki bütün kesimlere uygularsın. Videonun süresi değişmez.
- "Hizala" açıkken her şey karelere oturur. Kapalıyken görüntü yine karelerde kalır, ses serbest kalır. Tek bir ses kanalını kare aralarına da açabilirsin.
- Sonucu H.264 ve AAC içeren bir MP4 olarak Movies/SALEP klasörüne kaydeder. Çözünürlüğü (480p'den 4K'ya), kare hızını ve kaliteyi dışa aktarırken seçer, yaklaşık dosya boyutunu önceden görürsün.
- Projeleri yeniden adlandırır, kopyalar, silersin.

Android 11 (API 30) ve üstünde çalışır, Android 16'yı (API 36) hedefler. Arayüz Türkçe ve İngilizce.

## Derleme

Gerekenler: JDK 21, Android SDK (platform 36, build-tools 36.0.0, NDK 28.2.13676358) ve [rustup](https://rustup.rs). Rust'ın sürümünü ve Android hedeflerini `rust-toolchain.toml` belirler:

```bash
rustup toolchain install
```

```bash
./gradlew :app:assembleDebug
```

Rust çekirdeğini Gradle kendisi derler. APK `app/build/outputs/apk/debug` altına çıkar.

Akıcılığı bu derlemeyle ölçme: arayüz debug derlemesinde belirgin biçimde yavaştır. Yayın sürümünü kur ve takıldığını gördüğün işi yaparken günlüğe bak. Önizlemede 0,1 saniyeden uzun süren her resim orada saniyede en çok bir satır olarak görünür:

```bash
adb logcat -s Salep
```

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

**Hız kesirsiz saklanır.** Klip hızı binde olarak, kaynaktaki yer de ondan hesaplanarak tutulur. Hızlandırılmış bir klibi bölsen de iki yarı, bölünmemiş klibin tam olarak aynı karelerini gösterir.

Ayrıntılar: [ilk tasarım](docs/superpowers/specs/2026-12-24-salep-editor-design.md), [klip araçları, hareket ve mıknatıs](docs/superpowers/specs/2026-12-25-salep-clip-tools-design.md), [katmanlar](docs/superpowers/specs/2026-12-25-salep-layers-design.md), [akıcılık](docs/superpowers/specs/2026-12-25-salep-smoothness-design.md).

Gömülü fontların hepsi SIL Open Font License ile gelir. Lisans metinleri fontların yanında, `app/src/main/assets/fonts` içindedir.

## Bilinen sınırlar

- Dosyalar projeye kopyalanmaz. Asıl dosya silinirse klip "Dosya bulunamadı" der ve çıktı başlamaz.
- Android, SALEP'in seçtiğin en çok 512 dosyaya erişimini hatırlar. Kullanılmayanlar proje kapanınca ve silinince bırakılır. Sınıra gelince uygulama uyarır.
- Android, arka planda çıktı almaya günde birkaç saat izin verir. Süre dolunca çıktı durur ve uygulama nedenini söyler.
- Geçiş, kliplerin kırpılmış kısmını gösterir. O kısım yoksa ilk ya da son kare donar. Bölünüp hiç kırpılmamış bir klibin iki yarısı arasında çapraz geçiş ve silme görünmez, çünkü iki yanda aynı görüntü sürer.
- Geçiş sırasında iki video birden çözülür. Yavaş telefonlarda önizleme o anda kare atlayabilir; çıktı hiç kare atlamaz.
- Hızlandırılmış videoda çözülecek kare de artar. 10×'e yaklaşınca önizleme kare atlayabilir; çıktı atlamaz.
- Parmağın hızla giderken önizleme, tam kare yetişmezse ona en yakın hazır kareyi gösterebilir. Durunca ve kare kare ilerlerken hep tam kareyi görürsün.
- İki kattan fazla büyüttüğün fotoğraf önizlemede çıktıdakinden yumuşak görünebilir.
- Kesimin geçiş olan ucunda giriş ya da çıkış animasyonu oynamaz.
- Çizelgedeki kareler en yakın anahtar kareden gelir, tam o anı göstermeyebilir; kırpmayı ve aynayı da göstermez. Kesin görüntü önizlemededir.
- Yeni sürümle kaydedilen projeyi eski sürüm açmaz, "güncelle" der. Eski projeler yeni sürümde açılır ve mıknatıs onlarda kapalı gelir.
- Gizlenen kanalın görüntüsü kalkar, sesi sürer. Sesi, kanal başlığındaki hoparlörle ayrıca kapatırsın.
- Bir klibi tersten oynatma, filtre, renk ayarı ve yeşil perde yok.
- HDR videolar SDR'ye çevrilir. Çevirmeyi desteklemeyen cihazlarda renkler soluk görünebilir.
- Aynı karede üst üste altıdan fazla video, telefonun kod çözücü sınırına takılabilir.
