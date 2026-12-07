# CloseCells 0.38 Test

## İzinler ve aramalar

- İlk açılışta **İzinleri iste** ile bildirim, mikrofon ve kamera için sistem ekranlarını tamamla. Xiaomi, Redmi ve POCO’da **Ayarı aç** ile otomatik başlatma listesine git ve CloseCells’i etkinleştir.
- Arama için bir CloseCells kişisiyle açık P2P bağlantısı veya çalışan karma bağlantı gerekir. Sohbet başlığındaki telefon ve kamera düğmeleri sesli ve görüntülü arama başlatır. Kilit ekranında tam ekran gelen arama açılır ve **Cevapla** ile **Reddet** düğmeleri görünür. Android 14 ve üstünde gerekiyorsa tam ekran erişimi **Ayarlar → Kilit ekranı aramaları** bölümünden açılır.
- Görüntülü aramada karşı taraf tam ekranda, kendi önizlemen sağ üstte görünür. Görüntünün üzerindeki **Kamera** düğmesi ön ve arka kamera arasında geçiş yapar. Arka kameradayken önizlemenin altındaki **−** ve **+** düğmeleri iki tarafta görünen görüntüyü 1× ile 4× arasında yakınlaştırır. **Hoparlör**, **Mikrofon** ve **Bitir** düğmeleri görüntünün alt bölümünde yer alır.
- İki ağ doğrudan WebRTC medya yolu kuramazsa **Ayarlar → Arama bağlantısı** altında bir TURN sunucusu tanımlanabilir. Bağlantı kurulunca sayaç başlar. Arama ekranı medyanın seçilen P2P veya TURN yolunu ve HTTPS arama kurulumunu gösterir.
- Güncelleme APK’sı 0.37 ile aynı paket kimliğini ve imzayı kullanır.


## Sadece P2P yolu

1. Anasayfada soldaki **Sadece P2P yolu → Davet gönder** ile imzalı davet paketini hazırla. Açılan Android paylaşım menüsünde WhatsApp veya dosya kabul eden başka bir uygulama seç.
2. Karşı taraf paketi CloseCells ile açar, gösterilen cihaz kodunu doğrular ve **Yanıtı hazırla** ile yanıt paketini paylaşır. Dosya doğrudan açılmazsa **Sadece P2P yolu → Davet veya yanıt aç** seçeneği kullanılır.
3. İlk telefon yanıt paketini açar, cihaz kodunu doğrular ve **Bağlan** düğmesine dokunur. Davet ve yanıtın geçerlilik süresi 12 dakikadır.
4. Veri kanalı açıldığında iki telefonda da **Sadece P2P yolu** yeşile döner ve HTTPS aktarımı kapanır. Açık kanal mesajları, dosyaları ve arama sinyallerini taşır. Bağlantı koparsa yeşil söner ve yeni davet gerekebilir.
5. Sağdaki **HTTPS yolu**, 0.27’deki karma çalışmaya geri döner. HTTPS aktarıcısı üzerinden senkronizasyon başarılı olduğunda yeşil görünür.

0.36'da P2P davetinin başlatılması ve WebRTC ayarları 0.33 kaynak koduna dayanır. Bu yolu denemek için iki telefonda da aynı test sürümünü kullan. Önce **Sadece P2P yolu → Davet gönder** ile Android paylaşım ekranının açıldığını kontrol et. Mobil veri testi için Wi-Fi'yi kapatıp yeni davet oluştur. Davet veya yanıtın hazırlanması 20 saniyeye kadar sürebilir. Davet ve yanıt hazır olur olmaz paylaş ve aç. Daveti başlatan telefon yanıtı açtıktan sonra doğrudan bağlantı için 45 saniyeye kadar bekler.

Ağ değiştiğinde kurulu P2P oturumu WebRTC'nin bağlantı denetimine bırakılır. Eski ağda başlamış bekleyen davet kapanır, yeni ağa ait davetler korunur. Doğrudan davetler uygun genel TCP adreslerini de taşır. **Sadece P2P yolu** menüsünde son denemedeki UDP IPv4, UDP IPv6, yerel UDP ve TCP adreslerinin adetleri görünür.

Operatörlerin CGNAT veya güvenlik duvarı kuralları doğrudan bağlantıyı engelleyebilir. Böyle bir durumda **Sadece P2P yolu** ekranı bağlantı durumunu ve olası ağ kısıtını gösterir ve **HTTPS yolu** elle seçilebilir.

## Sohbet geçmişi ve paylaşım

Mesajlar telefonun yerel saatine göre gün başlıkları altında gösterilir. Sohbet açıldığında en yeni mesaj, yazma alanının hemen üzerinde görünür. Eski mesajlara gitmek için yukarı kaydır. Fotoğraf ve videolarda önizleme, belgelerde dosya adı, kişilerde ad ve numara, konumda koordinat ve harita düğmesi görünür.

Gelen veya giden mesaja uzun basıp **Başka uygulamada paylaş** seçeneğini kullan. Metinler, bağlantılar ve telefonda bulunan ek dosyalar Android paylaşım menüsünden gönderilebilir. Bir oyun kartı paylaşılırsa kartın başlığı metin olarak gönderilir.

## Karşılıklı oyunlar

1. Bir kişi sohbetinde **Ekler → Oyun** yoluyla Satranç, Dama, Amiral Battı 2 veya Moli Reversi'yi seç. Oyunun açılan ekranından **Davet gönder** düğmesine dokun.
2. Alıcı daveti sohbetinde veya ana sayfasında görür. **Kabul et** doğrudan oyunu açar. **Kabul et** veya **Reddet** sonrası ana sayfadaki kart kapanır. Sohbette davetin sonucu görünür.
3. İki oyuncudan biri oyun ekranındaki **Oyunu sonlandır** düğmesine basarak oyunu her iki tarafta bitirebilir. Sonlandırma diğer telefona mevcut bağlantı üzerinden ulaşır.
4. Her oyunda **Nasıl oynanır?** ile kurallar okunabilir. Oyun daha sonra davet mesajından veya **Oyun → Kayıtlı oyunlar** listesinden açılabilir.

Oyun sohbeti tahtanın altında kalan yüksekliği kullanır. Mesajlar gönderimden 60 saniye sonra ekrandan ve uygulamanın oyun sohbeti kaydından kaldırılır. Süresi dolmuş mesajlar bağlantı yeniden geldiğinde gönderilmez. Önceki sürümden kalan tarihsiz oyun sohbeti satırları bu sürümde temizlenir.

Dama, düz çizgilerde oynanan Türk damasıdır ve en çok taşı alan hamle zorunludur. Amiral Battı 2'de iki oyuncu da beş gemi dizer. Filo koordinatları kendi telefonunda tutulur. Her oyuncu sırası geldiğinde bir atış yapar. Moli Reversi, klasik sekiz yönlü taş çevirme kurallarıyla oynanır. Satrançta üçüncü aynı konum veya piyon hareketi ve taş alımı olmadan 50 hamle sonunda beraberlik otomatik işlenir.

Oyun sohbeti gönderim başına 80 UTF-8 baytla sınırlıdır. Oyun daveti, hamle ve sohbet, CloseCells'in imzalı ve şifreli mesaj kuyruğundan geçer. İki gerçek telefonla davet paylaşımı ve oyun kabul testi ayrıca yapılmalıdır.

---

# CloseCells 0.17 — internet üzerinden P2P test adayı

0.17 Test ayrı Android paket kimliği kullanır. İki telefona da 0.17 Test'i kurun. Önceki sohbet geçmişi kendi uygulamasında kalır.

## Uzaktan davet

1. **Davet ve eşleştirme → Davet paylaş** ile dosyayı aile üyenize gönderin.
2. Alıcı dosyayı açıp cihaz kodunuzu doğrular ve **Uzaktan kabul** ile kabul dosyasını size yollar.
3. Kabul dosyasını açın, alıcının kodunu doğrulayın ve **Onayla ve paylaş** ile onay dosyasını gönderin. Alıcı onayı açtığında eşleştirme tamamlanır.

**Davet ve eşleştirme → Cihaz doğrulama kodum** ekranından kodunuzu görebilirsiniz. Dosyaları aynı menüdeki dosya seçiciden de açabilirsiniz.

## İnternet aktarımı

Bir telefonda HTTPS adresini ve aile anahtarını kaydedin. **Ayarlar → İnternet aktarımı → Kayıtlı ayarları paylaş** ile dosyayı güvendiğiniz aile üyenize gönderin. Alıcı **Ayar dosyasını aç** ile dosyayı seçer, gösterilen HTTPS adresini inceler ve **Kullan** ile onaylar. Bu dosya aile erişim anahtarını içerir.

## Mesajın izlediği yol

CloseCells önce WebRTC veri kanalıyla doğrudan internet bağlantısı dener. İlk bağlantı bilgileri hemen paylaşılır ve bulunan internet adresleri sonradan eklenir (Trickle ICE). İki açık STUN adresi keşfe yardımcı olur. Var olan HTTPS aktarıcısı, iki eşleşmiş cihazın imzalı ve alıcı anahtarıyla şifrelenmiş bağlantı bilgilerini taşır. Bağlantı denemesi 24 saniyede tamamlanamazsa mesaj HTTPS kuyruğuna geçer. Doğrudan gönderimden sonra imzalı teslim onayı için 6 saniye beklenir.

Yerel UDP yayını, yerel ağdaki cihazları keşfetme ve aynı Wi-Fi üzerinden ilk eşleştirme bu sürümde kaldırıldı. İnternet erişimi için Wi-Fi veya mobil veri kullanılabilir. Gönderilen mesajda imzalı teslim onayının geldiği yol **P2P** veya **HTTPS** olarak görünür.

## Cihaz kabulü
İki farklı ağdaki cihazı uzaktan eşleştirin. Her iki telefonda da “Aktarıcı bağlı” yazısını doğrulayın. Her testi çift yönlü ve benzersiz mesajlarla gerçekleştirin. Alıcıda tek kopya, gönderende doğrulanmış teslim durumu arayın.
1. Farklı internetli Wi-Fi ağlarında P2P teslim onayı.
2. Doğrudan trafiğe izin vermeyen iki ağda HTTPS teslim onayı.
3. Wi-Fi ↔ mobil internet.
4. Mobil ↔ mobil.
5. Farklı operatörler.
6. Gönderim sırasında Wi-Fi/mobil veri geçişi.
7. Ekran kapalıyken önceki senaryolar.
8. Ağ kesintisi sonrası kuyruktaki mesajların tekrarsız teslimi.

Hata durumunda bağlantı türü, test zamanı, uygulamanın hata metni, teslim durumu ve Android sürümünü kaydedin. Aile anahtarını, özel mesajları ve cihaz anahtarlarını GitHub'a veya loglara yazmayın.

## Sınırlar
Gerçek telefonlarda farklı operatörlerle ve kilit ekranıyla kabul testi gerekir. HTTPS ile teslimde, sohbet kutusunun altındaki P2P durumu bağlantı aşamasını gösterir.
