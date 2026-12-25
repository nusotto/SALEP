# SALEP — klip araçları, hareket ve mıknatıslı çizelge: tasarım

Durum: onaylandı (25.12.2026). İlk tasarımı (`2026-12-24-salep-editor-design.md`) genişletir;
orada "hedef dışı" sayılan hız ve keyframe artık hedeftir.

## Amaç

"CapCut gibi ama yapay zekâsız." Klibi hızlandırmak, susturmak, döndürmek, canlandırmak ve yazıyı
süslemek, tek elle ve telefonda. Eski kurallar aynen geçerli: kesim bir kare bile kaymaz,
önizlemede görünen çıktıyla aynıdır, arayüz sade kalır.

## Hedefler

- Klip: hız (0,1×–10×), donmuş kare, ses seviyesi, sesin açılması ve kısılması, kırpma (crop),
  ayna, çoğaltma, sesi ayırma.
- Yerleşim: konum, boyut, açı ve opaklık; önizleme üstünde parmakla. Keyframe.
- Giriş, çıkış ve döngü animasyonu. Gömülü fontlar, kontur, gölge, hazır stiller, emoji çıkartma.
- Mıknatıslı ana kanal; kapatılınca bugünkü serbest çizelge.
- Çizelgede kareler ve ses dalgası. Çıktıda çözünürlük, kare hızı ve kalite. Sonradan değişen
  en-boy oranı. Projeyi yeniden adlandırma ve kopyalama.

## Hedef dışı

Filtre, renk ayarı, hareketli efekt, yeşil perde, karıştırma modu, bulanık arka plan, ters oynatma,
hız ve keyframe eğrisi, ses kaydı, içerik mağazası, hesap, bulut.

## Hız

- Klip `speed` (binde; 1000 = 1×, 100–10 000 arası, 0 = donmuş) ve `run` (kaynak başlangıcından
  sonra geçmiş kanal birimi) tutar. Klibin k'ıncı biriminin kaynaktaki yeri, binde birim olarak
  `source_in·1000 + (run + k)·speed`. Kesir saklanmaz.
- Bölme yalnızca `run`'ı ilerletir: iki yarı, bölünmemiş klibin tam olarak aynı karelerini ve aynı
  örneklerini verir. 1×'te `run` hep sıfırdır; eski projeler ve eski davranış aynen kalır.
- Hız değişince klibin başındaki görüntü aynı kalır, uzunluk aynı kaynağı kapsayacak şekilde
  değişir. Mıknatıssız kanalda yer yetmezse sonraki klipler gerektiği kadar sağa itilir.
- Donmuş karenin kaynağı bitmez, sesi yoktur.
- Sesin perdesi korunur (WSOLA). Önizleme ve çıktı aynı `Mixer`'ı kullanır.

## Mıknatıs

- `magnet` açıkken en alttaki görüntü kanalı **ana kanaldır**: ilk klibi sıfırda başlar, klipler
  arasında boşluk olmaz. Kanal, sırası değişse de ana kanal olarak kalır.
- Yeni projede açık, eski dosyada kapalıdır. Açmak ana kanaldaki boşlukları kapatır.
- Ana kanalda taşımak sırayı değiştirir, araya eklemek ve silmek sonrakileri kaydırır.
- **Bağ:** öteki kanallardaki klip, başladığı anda ana kanalda duran klibe ve o klibin içindeki ana
  bağlıdır. Bağ saklanmaz, her komutta eski düzenden okunur. Ana klip silinirse bağlı klip kesimin
  yerine gelir. Ana kanalın bittiği yerden sonra başlayan klip sonla birlikte kayar.
- Kayma sonunda üst üste binecek klipler, sıraları korunarak sağa itilir. Kilitli kanal hiç oynamaz.
- Sonuç 24 saati aşarsa komut bütünüyle reddedilir.

## Yerleşim ve hareket

- `Placement`: merkez ve boyut binde, açı onda bir derece, opaklık binde.
- Keyframe klibin başından kare sayısıyla saklanır; iki işaret arası doğrusal. İşaret varken yapılan
  yerleşim ayarı çizginin olduğu kareye işaret koyar. Bölmede iki yarı da işaretlerini korur.
- Giriş ve çıkış animasyonu kare sayısıyla saklanır; ikisi klibe sığmazsa orantılı kısalır. Geçişi
  olan uçta oynamaz.
- Kaynak kırpma, ayaktaki görüntünün binde biriyle dört kenardan; ayna yatay.
- `pose.rs` hepsini tek bir duruşa (`Pose`) indirir. Önizleme, çıktı ve seçim çerçevesi onu okur.

## Dosya

Sürüm 2. Yeni alanlar varsayılan değerdeyken yazılmaz. Sürüm 1 açılır ve aynı görünür; eski uygulama
sürüm 2'yi "güncelle" diyerek reddeder.

## Medya

- Birleştirici açı ve opaklık alır. Dönmemiş ve saydam olmayan çizim piksel piksel eskisi gibidir.
- Çıktı boyutu ve kare hızı projeden ayrı seçilebilir; her çıktı karesi, başladığı andaki proje
  karesini çizer. Metin çıktı boyutuna göre yeniden çizilir.
- Dalga, ses okuyucusunun 10 ms'lik tepe değerleridir. Dalga ve küçük kareler yalnızca bellekte
  tutulur, görünen yer için ve arka planda hazırlanır.
