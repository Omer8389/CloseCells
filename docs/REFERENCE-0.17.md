# CloseCells 0.17 sürüm kaydı

Ömer, 2 Aralık 2026 Türkiye saatiyle paylaştığı iki telefon testinden sonra 0.17'yi ilk kararlı sürüm olarak onayladı. Ekran görüntüsünde bir HTTPS teslim onayı, beş P2P teslim onayı ve açık P2P bağlantısı görülüyor.

| Kayıt | Değer |
|---|---|
| Kaynak dalı | `stable/0.17` |
| Kaynak revizyonu | `99de2b132715baac2b48e3fbc991376b176c7f0b` |
| Telefonda denenen APK | `CloseCells-0.17-test.apk` |
| Android paket kimliği | `com.closecells.app.p2pdiagnostictest` |
| APK SHA-256 | `b6eb841c55ed6d9ec8fb74151becce6f9cb9d48837d10d897be6434af0db1352` |
| APK imza sertifikası SHA-256 | `a1e9948fa6c12d97d6109e0e0a0dfaa349cb17bed2b1ed1c655f2364d25b9244` |

## Protokol davranışı

- Doğrudan internet P2P mesajlaşması önceliklidir. İlk WebRTC teklifini ve sonradan bulunan adayları eşleştirilmiş cihazlar, imzalı ve şifreli paketler içinde HTTPS aktarıcısı üzerinden birbirine iletir.
- Doğrudan bağlantı 24 saniyede kurulamazsa veya doğrudan gönderimden sonra 6 saniye içinde imzalı teslim onayı gelmezse mesaj HTTPS aktarımına geçer. Mesaj kimliği ve imzalı teslim onayı iki taşıma yolunda da kullanılır.
- Uzaktan davet ve eşleştirme doğrulanmış cihaz kimliklerini kaydeder. HTTPS ayar dosyası mevcut aktarım giriş noktasıdır.

## Doğrulama

0.17 için Android birim testleri ve geç gelen ICE adayıyla iki taraflı WebRTC veri kanalı testi geçti. Cihaz testi yukarıdaki teslim yollarını kapsıyor. Farklı operatörler, ülkeler ve uzun süre kilitli ekran senaryoları ayrı kabul testleridir. [0.17 GitHub Actions doğrulaması](https://github.com/Omer8389/CloseCells/actions/runs/46741026061)

Yeni özellikler `develop` tabanından geliştirilir. Otomatik kontroller sabit referansı, Android testlerini, gecikmeli ICE adaylarıyla WebRTC aktarımını ve HTTPS aktarıcı protokolünü sınar. Telefonda doğrulanmış APK'nın imzası yukarıdaki sertifika ile eşleştirilebilir. Mevcut kurulum üzerine Android güncellemesi için aynı paket kimliği ve uyumlu imza gerekir.
