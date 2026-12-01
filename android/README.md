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
