# CloseCells 0.15 — uzaktan eşleştirme test adayı

0.15 Test, ayrı Android paket kimliği ve yerel iletişim portu kullanır. İki telefona da 0.15 Test'i kurun. 0.14 sohbet geçmişi kendi uygulamasında kalır.

## Uzaktan davet

1. **Davet ve eşleştirme → Davet paylaş** ile dosyayı aile üyenize gönderin.
2. Alıcı dosyayı açıp cihaz kodunuzu doğrular ve **Uzaktan kabul** ile kabul dosyasını size yollar.
3. Kabul dosyasını açın, alıcının kodunu doğrulayın ve **Onayla ve paylaş** ile onay dosyasını gönderin. Alıcı onayı açtığında eşleştirme tamamlanır.

**Davet ve eşleştirme → Cihaz doğrulama kodum** ekranından kodunuzu görebilirsiniz. Dosyaları aynı menüdeki dosya seçiciden de açabilirsiniz. Aynı yerel ağda **Aynı Wi-Fi** seçeneği kullanılabilir.

## İnternet aktarımı

Bir telefonda HTTPS adresini ve aile anahtarını kaydedin. **Ayarlar → İnternet aktarımı → Kayıtlı ayarları paylaş** ile dosyayı güvendiğiniz aile üyenize gönderin. Alıcı **Ayar dosyasını aç** ile dosyayı seçer, gösterilen HTTPS adresini inceler ve **Kullan** ile onaylar. Bu dosya aile erişim anahtarını içerir.

## Cihaz kabulü
İki farklı ağdaki cihazı uzaktan eşleştirin. Her iki telefonda da “Aktarıcı bağlı” yazısını doğrulayın. Her testi çift yönlü ve benzersiz mesajlarla gerçekleştirin. Alıcıda tek kopya, gönderende doğrulanmış teslim durumu arayın.
1. Aynı Wi-Fi.
2. Farklı internetli Wi-Fi ağları.
3. Wi-Fi ↔ mobil internet.
4. Mobil ↔ mobil.
5. Farklı operatörler.
6. Gönderim sırasında Wi-Fi/mobil veri geçişi.
7. Ekran kapalıyken önceki senaryolar.
8. Ağ kesintisi sonrası kuyruktaki mesajların tekrarsız teslimi.

Hata durumunda bağlantı türü, test zamanı, uygulamanın hata metni, teslim durumu ve Android sürümünü kaydedin. Aile anahtarını, özel mesajları ve cihaz anahtarlarını GitHub'a veya loglara yazmayın.

## Sınırlar
Gerçek telefonlarda farklı operatörlerle ve kilit ekranıyla kabul testi gerekir.
