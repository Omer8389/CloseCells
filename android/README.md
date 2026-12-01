# CloseCells 0.06 Android test sürümü

İki telefona aynı APK’yı kurup CloseCells 0.06’yı açın. Test sürümü önceki sürümlerin yanına kurulur ve kendi kişi listesine sahiptir.

1. A telefonunda **⋮ → Davet bağlantısı → Davet paylaş** yoluyla WhatsApp veya başka bir mesaj uygulaması seçin ve davet belgesini gönderin.
2. B telefonunda dosyayı **Paylaş → CloseCells 0.06** ile açın. Bu seçenek çıkmazsa belgeyi indirip CloseCells’te **⋮ → Davet bağlantısı → Davet veya kabul dosyasını aç** ile seçin. Gönderenin adıyla gelen daveti kabul edin ve oluşan kabul belgesini A’ya geri yollayın.
3. A, kabul belgesini aynı menüden açıp B’yi listesine ekler.
4. İki cihazı aynı Wi-Fi ağına bağlayın ve CloseCells’i ekranda açık tutun. Kişiye dokunup klavyeden örneğin **Merhaba 👋** yazın ve **Gönder**’e basın. B’de mesaj ve emoji görünmeli, A’da **Teslim edildi** yazmalıdır. Aynı denemeyi ters yönde yapın.

Yerel ağın cihazlar arası trafiğe izin vermesi gerekir. Farklı ağlar ve arka plan teslimi bu paketin kapsamında değildir. Klavyenin Unicode emojileri desteklenir. Test mesajının sınırı 160 UTF-8 bayttır. Android Studio’da `android` dizininden `gradle testDebugUnitTest assembleDebug` çalıştırılabilir.
