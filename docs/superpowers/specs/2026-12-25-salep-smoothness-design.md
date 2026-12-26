# SALEP — akıcılık: tasarım

Durum: onaylandı (25.12.2026). Önceki tasarımların (`2026-12-24-salep-editor-design.md`,
`2026-12-25-salep-clip-tools-design.md`, `2026-12-25-salep-layers-design.md`) nasıl çalıştığını
değiştirir, ne yaptığını değiştirmez.

## Amaç

Önizleme parmağı izlesin, kesimlerde ve sesler başlarken durmasın. Zaman çizelgesi klip sayısından
etkilenmesin. Ekran motoru beklemesin.

## Neden takılıyordu, ne değişti

| Ne zaman | Neden | Şimdi |
| --- | --- | --- |
| Çizelge kaydırılırken | Hedefe kadar bütün kareler çözülüyor, iş yarıda bırakılamıyordu | Parmak başka yere gittiyse 80 ms sonra bırakılır. Eldeki kare hedefe daha yakınsa gösterilir, arama kaldığı yerden sürer |
| Kesimlerde | Sonraki klip 15 kare önce hazırlanıyor, aynı dosyadan kısa parça atılmışsa hiç hazırlanmıyordu | Bir saniye içinde gelen her klip arka planda ilk karesine götürülür |
| Bir ses başlarken | Dosya sırası gelince açılıyor, saat hoparlör olduğu için görüntü de duruyordu | Sesler iki saniye önceden açılır |
| Her düzenlemede | Bütün klipler yeniden kuruluyordu | Değişmeyen klip aynı nesne kalır. Yalnızca görünenler kurulur |
| Çizgi ilerlerken | Küçük resimler ve kırpma resmi de kod çözücü istiyordu | İkisi de çizginin durmasını bekler |
| Klavye açılırken, projeden çıkarken | Ana iş parçacığı motorun cevabını bekliyordu | Yalnızca pencere geri istenince beklenir. Pencerenin boyu klavyeyle değişmez |

## Kurallar

- **Çıktı hiç değişmez.** Yarıda bırakmak ve atlamak yalnızca önizlemededir. Çıktı her kareyi bekler.
- **Duran parmak tam kareyi görür.** Yaklaşık kare yalnızca parmak hızla giderken görünür.
- **Hazırlık sınır aşmaz.** En çok altı video kod çözücü açıktır, kapanmakta olanlar da sayılır.
  Sınırı yalnızca o anda görünen klip aşar, o da başka boş kod çözücü yoksa.
- **Boşta iki kod çözücü kalır.** Fazlası hemen kapanır, çünkü çok bellek tutarlar.
- **Kesimde en az çözecek olan devralır.** 150 ms'den az şey atlanmışsa önceki klibin kod çözücüsü
  sürer, yeni açılmaz.
- **Önceden açılamayan klip bozuk sayılmaz.** Sırası gelince bir kez daha denenir.
- **Kapatmak kimseyi bekletmez.** Yalnızca çıktı, kod çözücüler gerçekten boşalana kadar bekler.
- **Fotoğraf görüldüğünün iki katı incelikte açılır.** Çıktı tuvalin iki katını kullanır.

## Ölçüm

KVM'siz bir Android 14 emülatöründe, eski ve yeni sürüm aynı testlerle, art arda. Telefondan çok daha
yavaştır: sayılar telefonda ne kadar süreceğini değil, neyin değiştiğini söyler.

| | Önce | Sonra |
| --- | --- | --- |
| 3 sn kaydırırken resmin en uzun durduğu süre | 2,2–2,5 sn | 0,5–0,6 sn |
| Bu sırada görünen resim | 4 | 11–16 |
| Aynı dosyadan atılmış parçadan sonra ilk doğru resim (20 kesimin ortancası) | 2,6 sn, 7'sinde hiç gelmedi | 0,3 sn |
| Dört ses başladıktan sonra filmin geri kaldığı süre | 2,0 sn | 0,2 sn |
| Pencere değişirken ana iş parçacığının beklediği süre | 1,2–2,3 sn | 0 |
| Pencere geri verilirken | 0,6–3,4 sn | 0,02–0,3 sn |
| 60 klipte bir düzenlemeden sonra yeniden kurulan klip | 60 | 1 |

Başka dosyaya geçişte bu emülatörde kazanç yok: video kod çözücüyü açmak orada iki, üç saniye sürer,
bir saniye önceden başlamak yetmez.

## ARM yongaları

26.12.2026'da eklendi. Videoyu çözmek ve kodlamak telefonda ayrı bir donanımın işidir. İşlemciye
kalan hesap sestir, asıl konu da az sayıdaki hızlı çekirdeği kimin kullandığıdır.

- **Ses hesabı şeritlerle toplanır** (`lanes.rs`). Çarpmalar dörder dörder, toplamalar tek tek ve
  sırayla yapılıyordu. Şimdi birkaç toplam yan yana tutulur, çarpma ve toplama tek komuttur. Derleyici
  bu düzeni kolay bozar: burada bir şey değişirse üretilen ARM koduna bakılmalıdır.
- **Önce ses, sonra görüntü, sonra dosyalar** (`threads.rs`). Yeni bir iş parçacığı kendisini
  başlatanın önceliğini alır. Bu yüzden dosya açıp kapatmak bile arayüzü çizmekle aynı öncelikteydi
  (-10). Şimdi ses -16, görüntü -4, dosyalar 0.
- **Videonun örttüğü çizilmez** (`compositor.rs`). Tuvali dolduran bir videonun altı çizilmez. Opak
  video altındakiyle karıştırılmaz, böylece Mali örtülen pikselleri kendisi de eleyebilir.

LLVM'in çekirdek modellerine göre çevrim. Telefonda ölçülmedi:

| | Cortex-A55 | Cortex-A510 | Neoverse N1 | Neoverse V1 |
| --- | --- | --- | --- | --- |
| 44,1 kHz sesin bir örneğini 48 kHz'e çevirmek | 253 → 148 | 213 → 99 | 75 → 31 | 66 → 28 |
| Hızı değişen seste 16 örneği karşılaştırmak | 46 → 26 | 32 → 10 | 8 → 4 | 4 → 4 |

N1 ve V1, telefonlardaki Cortex-A76 ve Cortex-X1'in sunucudaki karşılığıdır.

## Hedef dışı

Kod çözücü hız ayarları (`operating-rate`, `low-latency`) telefona göre değişir: bazı yongalarda video
hiç açılmayabilir. Ölçüm ister. Tamamen örtülen videoyu çözmemek hâlâ sonraya bırakılmıştır, yalnızca
çizilmez.
