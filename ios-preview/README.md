# CloseCells iPhone 0.1 önizleme

Android 0.60, Android 8 ve üzeri için mevcut sürümdür. Bu iPhone projesinin hedefi iPhone 13 ve sonraki modellerde iOS 15 ve üzeridir.

İstemci, Android ile aynı şifreli bire bir yazılı mesaj biçimini, HTTPS aktarıcısını, davet dosyalarını ve imzalı teslim onaylarını kullanır. Görünen ad, kişiler ve sohbet geçmişi cihaza kaydedilir. Cihaz kimliği iPhone Anahtar Zinciri’nde saklanır.

## iPhone üzerinde deneme

1. `ios-preview` klasöründe `npm ci` ve `npm run build` çalıştır. Mac’te `ios/CloseCells.xcodeproj` dosyasını Xcode’da aç. **Signing & Capabilities** bölümünde geliştirici takımını seç. Gerekirse takımına ait benzersiz bir paket kimliği belirle.
2. Hedef olarak iPhone 13 veya daha yeni bir cihaz seçip çalıştır. İlk açılışta görünen adını, Android 0.60’ın kullandığı HTTPS adresini ve aile erişim anahtarını kaydet. Android’den paylaşılan CloseCells internet ayar dosyasını **Dosya aç** ile de içeri alabilirsin.
3. Bir cihazda **Davet paylaş** ile davet oluştur. İkinci cihazda dosyayı açıp cihaz doğrulama kodunu kontrol et. Kabul dosyasını ilk cihaza, onay dosyasını ikinci cihaza geri gönder.
4. Android’de karma HTTPS modu açıkken iPhone ile iki yönde birer mesaj gönder. Aynı denemeyi iki iPhone arasında tekrarla. Mesajın altında **Teslim edildi** göründüğünü kontrol et.

## Doğrulama durumu

Android 0.60’ın Java protokolü ile iPhone istemcisinin JavaScript protokolü, yerel HTTPS aktarıcı mantığı üzerinde eşleştirme, şifreli metin ve teslim onaylarını iki yönde doğruladı. Aynı aktarıcı ile iki iPhone istemcisi arasındaki test de geçti. Paketlenmiş arayüz, simulasyon köprüsüyle Chromium’da denendi. Swift sözdizimi ve Xcode proje dosyası Linux’ta kontrol edildi.

Xcode derlemesi, Apple imzası, TestFlight dağıtımı ve gerçek iPhone testi bekliyor. iPhone önizlemesi, uygulama ekranda açıkken bire bir yazılı mesajlaşmayı kapsıyor. Grup sohbeti, medya aktarımı, doğrudan P2P, sesli ve görüntülü arama ve kilit ekranı bildirimleri iPhone’da henüz uygulanmadı.

## Kaynağı yeniden paketleme

GitHub Actions, Node.js 24 ile web varlıklarını oluşturup Xcode ile imzasız iPhone derlemesi alır. Yerel derleme için bu klasörde `npm ci` ve `npm run build` komutlarını çalıştır.

`npm test` protokol testini çalıştırır. Aktarıcı ve Android uyumluluk testleri için `CLOSECELLS_RELAY` dosya yolunu 0.60 kaynağındaki `relay` klasörüne, `CLOSECELLS_ANDROID_CLASSES` dosya yolunu derlenmiş Android Java sınıflarına ayarla. Java araçları `PATH` veya `JAVA_HOME` üzerinden bulunur.
