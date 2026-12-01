# CloseCells 0.05 Android test sürümü

İki telefona aynı APK’yı kurun. Bu test paketi 0.04’ün yanına kurulur.

1. Telefon A’da **⋮ → Davet bağlantısı → Telefon numarasına SMS daveti** yolunu açın. Telefon B’nin numarasını girin ve SMS uygulamasında gönderin.
2. B, daveti CloseCells’te açıp kabul bağlantısını A’ya geri yollar. A kabul bağlantısını açıp kişiyi listesine ekler. Mesaj uygulaması bağlantıyı açmıyorsa CloseCells’te **Gelen bağlantıyı yapıştır** seçeneğini kullanın.
3. A, listedeki kişiye dokunup kısa bir mesaj yazar ve **Mesajı hazırla** seçeneğiyle şifreli bağlantıyı paylaşır. B, bağlantıyı 0.05’te açıp mesajı okur ve aynı yolla yanıtlar.
4. Bağlantıyı tekrar açınca aynı mesaj yeniden eklenmemelidir. Kişiye basılı tutup **Kişiyi sil** seçeneğini deneyin. İşlem o telefondaki kişi kaydını ve sohbetini siler.

Numara, SMS uygulamasındaki alıcıyı doldurur. Eşleşme davet ve kabul akışıyla tamamlanır. İlk mesaj denemesinde başka bir uygulama şifreli bağlantıyı taşır. CloseCells sohbet kaydı cihazda yerel olarak tutulur. Android Studio’da `android` dizininden `gradle testDebugUnitTest assembleDebug` çalıştırılabilir.
