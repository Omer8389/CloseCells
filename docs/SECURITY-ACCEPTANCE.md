# Güvenlik kabul testleri — plan
Durum: aşağıdaki testler henüz çalıştırılmadı.
| Kimlik | Senaryo | Beklenen |
|---|---|---|
| ID-01 | İki bağımsız cihaz ilk kurulum | Benzersiz kimlik, özel anahtar dışa aktarılmaz |
| ID-02 | Süresi dolmuş veya tekrar kullanılan davet | Reddedilir |
| ID-03 | Davet QR içeriği değiştirilmiş | Doğrulama başarısız |
| ID-04 | Yönetici onayı yok | Üyelik yok |
| ID-05 | Üye yönetici rolü taklit ediyor | Reddedilir |
| ID-06 | Cihaz anahtarı değişti | Uyarı, yeniden doğrulama |
| ID-07 | İptal kaydı alınan cihaz | Yeni mesajlar ve yeni grup anahtarları engellenir |
| ID-08 | Eski üyelik kaydı yeniden gönderildi | Sıra numarası geri alınmaz |
| MSG-01 | Aracı paket yakalıyor | Mesaj içeriği okunamaz |
| MSG-02 | Şifreli paket değiştirilmiş | Mesaj reddedilir |
| MSG-03 | Tekrarlanan paket | Çift mesaj görünmez |
| MSG-04 | Sahte teslim onayı | Teslim edildi işareti oluşmaz |
| DATA-01 | Yerel depo kopyası | Anahtar olmadan içerik açılmaz |
| DATA-02 | Uygulama kapanması / elektrik kesintisi | Kuyruk ve kayıtlar korunur |
| DATA-03 | Şifreli yedek ve yanlış kurtarma anahtarı | Yanlış anahtar reddedilir |
| NET-01 | Eşler NAT arkasında | Bağlantı veya açık başarısızlık; sessiz veri kaybı yok |
| NET-02 | Tüm depolayıcı eşler çevrimdışı | Gönderim bekliyor olarak görünür |
| OS-01 | Android 8 ve iOS 11 gerçek cihazlar | Uyum, güvenli kasa ve protokol test edilir |
| OS-02 | Ekran kilidi ve arka plan | Bildirim/yeniden bağlanma platform sınırları belgelenir |
## Yayın kapısı
Her test için sürüm, cihaz, işletim sistemi, kanıt ve PASS/FAIL/NOT RUN kaydı. Güvenlik incelemesi, bağımlılık/lisans taraması, anahtar kurtarma ve güncelleme testleri geçmeden gerçek aile verisi kullanılmaz. Güvenlik testinde bulunan başarısızlıklar düzeltilmeden sürüm kararlı ilan edilmez.
