# SALEP — katman yönetimi: tasarım

Durum: onaylandı (25.12.2026). İlk iki tasarımı (`2026-12-24-salep-editor-design.md`,
`2026-12-25-salep-clip-tools-design.md`) genişletir.

## Amaç

Her kanal bir katmandır. Eklenen şey görünsün, her katmana parmakla ulaşılsın, katman açmak ve
ayırt etmek kolay olsun. Zaman, kilit ve mıknatıs kuralları aynen geçerli.

## Hedefler

- Yeni katman yazıları örtmez, yeni yazı bir görüntünün altında kalmaz.
- Klip iki kanalın arasına bırakılınca kendi kanalını alır. Sürüklerken çizelge dikey de kayar.
- Kanala ad verilir; sıra menüden de değişir. Boşalan kanal kendiliğinden gider.
- Sesi olan her kanal başlığından susturulur.

## Hedef dışı

Çoklu seçim ve gruplama, karıştırma modu, kanal düzeyinde ses ve opaklık, solo, ayrı bir katman
paneli. Tam örtülen videoyu çözmemek ölçüm ister, sonraya kaldı.

## Approaches

1. **Seçilen — bugünkü "kanal = katman" modeli, kurallar çekirdekte.** Dosya ve arayüz tanıdık
   kalır; Kotlin yalnızca gösterir ve komut yollar.
2. **Ayrı katman paneli.** Telefonda çizelgenin yerini alır, aynı bilgiyi ikinci kez gösterir.
3. **Yazı ve görüntü için sabit bölgeler.** Kural en basiti; ancak elle sıralama özgürlüğünü alır
   ve eski projeleri bozar.

## Kurallar

- **Yeni kanalın yeri:** görüntü, en üstteki görüntü kanalının hemen üstüne; hiç yoksa bütün
  yazıların altına. Metin en üste, ses en alta. Sıra sonradan elle serbestçe değişir.
- **Kanal seçimi:** klip, türünün en üstteki uygun kanalına gider; o aralıkta üstünde görüntü klibi
  olan kanal uygun sayılmaz. Uygun kanal yoksa yenisi açılır.
- **Ana kanal kilitliyken** eklenen görüntü üst katmana gider ve uygulama bunu söyler.
- **`LiftClip`:** klibin türünde bir kanal açar ve klibi oraya taşır; tek geri alma adımıdır.
  Görünürlük, sessizlik ve alt-kare ayarı eski kanaldan gelir.
- **Araya bırakma:** kanal sınırının 10 dp yakını "ara" sayılır, ama parmak dikeyde en az 16 dp
  gitmişse. Kanalındaki tek klip kendi kanalının kenarına bırakılırsa kanalında kalır.
- **Boşalan kanal** silinir. Ana kanal, adı olan kanal ve hiç klibi olmamış kanal kalır.
- **Gizlemek** yalnızca görüntüyü etkiler, ses sürer. Sesi olan görüntü kanalının başlığında gözün
  altında hoparlör durur.
- **Kilitli kanal** önizlemede dokunuşu yutmaz: önce altındaki kilitsiz klip seçilir.
- **Ad** en çok 40 karakterdir; boş ad "V2" gibi etikete döner. Kilitli kanala da verilir.

## Dosya

Sürüm 3: kanalın adı eklendi, boşken yazılmaz. Sürüm 1 ve 2 açılır ve aynı görünür; eski uygulama
adları sessizce sileceği için sürüm 3'ü "güncelle" diyerek reddeder.
