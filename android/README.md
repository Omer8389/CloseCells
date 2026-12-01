# CloseCells 0.13 — internet bağlantısı test adayı

Paket kimliği 0.12 ile aynı: com.closecells.app.relaysetuptest; sürüm kodu 13. Aynı imzayla derlenirse güncellenebilir. İmza uyuşmazsa mevcut uygulamayı kaldırmayın.

## Değişiklikler
- HTTPS aktarımı yerel UDP soketi ve Wi-Fi kilitlerinden bağımsız başlatılır.
- Varsayılan ağ değişince gönderim ve HTTPS senkronizasyonu yeniden tetiklenir; devam eden HTTPS işlemi bitince bekleyen tetikleme çalışır.
- Kapalı yerel soket yeniden açılabilir; CPU kilidi yerel ağdan ayrıdır. Android pil/Doze kısıtları geçerlidir.
- Gelen mesaj önünde ↓, giden mesaj önünde ↑↑ gösterilir. Oklar teslim onayı değildir; mevcut imzalı teslim onayı korunur.

## Cihaz kabulü
Her iki cihazda aynı imzalı aday kurulduktan sonra mevcut özel internet ayar dosyasını doğrulayın. Her testi çift yönlü ve benzersiz mesajlarla gerçekleştirin; alıcıda tek kopya, gönderende doğrulanmış teslim durumu arayın.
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
Bu bir kaynak kod adayıdır. Derleme, aynı imzalı APK, canlı röle erişimi ve gerçek telefon kabulü henüz doğrulanmadı. Mobil internet sorununun kesin nedeni belirlenmedi. iOS arka plan davranışı ayrıca doğrulanacaktır.
