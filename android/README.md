# CloseCells 0.14 — internet bağlantısı test adayı

0.14 Test, ayrı Android paket kimliği ve yerel iletişim portu kullanır. Eski kurulumdaki sohbetleri korumak için 0.14 Test'i yanına kurun ve iki telefonu yeni uygulamada yeniden eşleştirin.

## Değişiklikler
- HTTPS aktarımı her denemede Android'in o anda seçtiği ağ üzerinden bağlantı kurar. Ağın kullanılabilirliği veya bağlantı özellikleri değişince bekleyen aktarım yeniden denenir.
- Ayar dosyası seçildiğinde bağlantı ayarları kaydedilir. Ayar ve sohbet ekranları, arka plandaki gerçek aktarım denemesinin durumunu gösterir.
- Yerel Wi-Fi aktarımı ve imzalı teslim onayı kullanılmaya devam eder.

## Cihaz kabulü
İki cihaza da 0.14 Test'i kurun, aynı Wi-Fi'da eşleştirin ve aynı özel internet ayar dosyasını seçin. Her iki telefonda da “Aktarıcı bağlı” yazısını doğrulayın. Her testi çift yönlü ve benzersiz mesajlarla gerçekleştirin; alıcıda tek kopya, gönderende doğrulanmış teslim durumu arayın.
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
