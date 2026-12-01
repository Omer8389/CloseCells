# CloseCells 0.03 Android test sürümü

Android Studio’da `android` klasörünü açın. Android SDK 35, JDK 17 ve Gradle 8.9 ile `gradle testDebugUnitTest assembleDebug` çalıştırın.

## İki telefonla deneme

1. Aynı test APK’sını iki Android telefona kurun. A telefonunda **⋮ → Davet bağlantısı → Davet oluştur veya paylaş** yolunu izleyin. Görünen adı girip bağlantıyı B’ye gönderin.
2. B telefonunda bağlantıyı CloseCells’te açın. Mesaj uygulaması bağlantıyı tıklanabilir göstermiyorsa tamamını kopyalayıp **⋮ → Davet bağlantısı → Gelen bağlantıyı yapıştır** ekranına aktarın. **Daveti kabul et** seçeneğini seçin, görünen adınızı girin ve oluşan kabul bağlantısını A’ya geri gönderin.
3. A telefonunda kabul bağlantısını aynı biçimde açın ve **Kişiyi ekle** seçeneğine dokunun. Her iki telefonda da karşı tarafın adı kişi listesinde görünmelidir.
4. A telefonunda aynı kabul bağlantısını tekrar açın. İkinci kişi kaydı oluşmamalıdır. İki uygulamayı yeniden açıp kayıtların kaldığını kontrol edin.

Bu sürüm bağlantıları paylaşım uygulaması üzerinden taşır ve cihaz kimliklerini yerel kişi listesine kaydeder. Bağlantının kimden geldiğini paylaşım kanalından doğrulayın. CloseCells içinden mesaj gönderme ve sürüm indirme QR kodu henüz yoktur. 0.03 test APK’sı önceki prototiple yan yana kurulabilen ayrı paket kimliği kullanır.
