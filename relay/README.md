# CloseCells internet aktarıcısı

Aktarıcı, mevcut şifreli CloseCells paketlerini ve imzalı teslim onaylarını taşır. Cihazlar HTTPS üzerinden aile erişim anahtarını sunar ve isteklerini kendi P-256 anahtarlarıyla imzalar. Bir cihaz yalnızca kendi cihaz kimliğine adreslenen kutuyu okur. Paketler, cihaz işlediğini bildirince veya 24 saat dolduğunda temizliğe alınır. Mesaj gönderen telefondaki kuyruk, alıcının imzalı teslim onayına kadar devam eder.

## Kendi sunucunda çalıştır

Node.js 24 ve bir HTTPS ters vekil gerekir.

1. Aileye özel rastgele bir erişim anahtarı oluştur. Örneğin `openssl rand -hex 24`. Anahtarı sunucuda `RELAY_ACCESS_KEY` ortam değişkeni olarak ayarla.
2. `node relay/serve.mjs` ile servisi başlat. Servis yalnızca 127.0.0.1:8787'yi dinler. İsteğe bağlı `RELAY_DB` ortam değişkeni ile kalıcı SQLite dosyasını belirle.
3. Geçerli HTTPS sertifikalı adresini ters vekilde bu porta bağla. `GET /health` çalışmalı. Ters vekil Authorization başlığını geçirmeli, fakat erişim anahtarını veya istek gövdesini günlüklere yazmamalı.
4. Android’de **⋮ → Ayarlar → İnternet aktarımı** bölümüne iki telefonda aynı HTTPS adresini ve aynı aile anahtarını gir.

Worker barındırması için `worker.mjs` kullanılır. D1 bağlaması `DB` adında olmalı ve `schema.sql` şeması dağıtımdan önce uygulanmalıdır. `RELAY_ACCESS_KEY` yalnızca sunucuya gizli değer olarak verilir.

Yerel protokol testlerini çalıştırmak için `node --test relay/relay.test.mjs`.

Davet eşleştirmesi için uygulamanın **Davet ve eşleştirme** menüsü kullanılabilir.

## 0.20 Telefon numarası ve Telegram

**CloseCells 0.21**, ilk açılışta varsayılan HTTPS aktarıcısının bağlantısını kontrol eder. Numara doğrulandıktan sonra cihaz isteklerini kendi anahtarıyla imzalayarak aile anahtarı girmeden mesajlaşabilir. Aktarıcı bu cihazların gönderimlerini numara eşleştirmesi yapılmış kişilerle sınırlar. Aile anahtarıyla kurulan özel aktarıcılar ve davet akışı kullanılabilir.

1. [Telegram Gateway](https://gateway.telegram.org/) hesabından bir erişim anahtarı oluştur. Anahtarı sunucuda `TELEGRAM_GATEWAY_TOKEN` olarak ayarla. Telegram hesabını açarken kullanılan oturum kodunun yerine Gateway erişim anahtarını kullan. Gerçek kullanıcılara kod göndermek için [Telegram Gateway fiyatlandırmasını](https://core.telegram.org/gateway) kontrol et.
2. `openssl rand -hex 32` ile aktarıcıya özel bir gizli anahtar oluştur. Bunu `PHONE_DIRECTORY_KEY` olarak ayarla. Kalıcı veritabanıyla birlikte güvenli biçimde sakla. Anahtar değiştiğinde önceki numara kayıtları aranamaz.
3. Node sunucusunu yeni dosyalarla yeniden başlat. Var olan SQLite dosyası korunur ve eksik tablolar başlangıçta oluşturulur. Cloudflare Worker dağıtımında güncel `schema.sql` dosyasını aynı D1 veritabanına uygula, `worker.mjs` ile içe aktardığı `phone.mjs` dosyasını dağıt ve iki ortam değişkenini Worker secret olarak tanımla.
4. İki telefonda **Ayarlar → Numaram ve Telegram** bölümünden ülke kodlu kendi numaranı doğrula. Numaranın Telegram hesabına kayıtlı olması gerekir. Kod isteme düğmesi, Telegram’da bir doğrulama mesajı alınmasına onay verir.
5. Mesaj alacak telefon **Numaramı bilen doğrulanmış kişiler beni bulup mesaj gönderebilsin** seçeneğini açar. Gönderen **Rehberde CloseCells kullananları bul** ekranından bir kez rehber izni verir. Uygulama ülke koduyla eşleştirilen kişileri yerel isimleriyle gösterir. Elle numara ekleme de kullanılabilir. İlk mesaj için ayrıca davet onayı gerekmez. Mesajlar önce P2P üzerinden denenir ve gerektiğinde HTTPS aktarıcısını kullanır.

Otomatik numara araması doğrulanmış cihazlarla sınırlıdır. Rehber sorguları, numaraları 60’lık gruplar hâlinde HTTPS üzerinden gönderir. Aranan numaranın anahtarlı özeti, cihazın açık anahtarları, görünen adı ve keşfedilebilirlik ayarı veritabanına yazılır. Kişi için yazılan yerel isim karşı telefona veya aktarıcıya gönderilmez. Aktarıcı numarayı kod gönderme isteğinde Telegram’a iletir. Kodlar ve numara isteklerinin gövdeleri sunucu günlüklerine yazılmamalıdır. Akışın sunucu testleri Telegram yanıtlarını taklit eder ve gerçek kod göndermez.
