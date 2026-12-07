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

## 0.22 Telefon numarası kaydı ve kişi eşleştirme

CloseCells ilk açılışta varsayılan HTTPS aktarıcısına bağlanır. Cihaz, uygulamada kaydedilen numarayı kendi imzalama anahtarıyla eşleştirerek aile anahtarı olmadan iletişim kurabilir. Açık cihaz ve şifreleme anahtarları karşılıklı sohbet için kullanılır. Aktarıcı, aile anahtarı kullanmayan cihazlar arasındaki gönderimi numara eşleştirmesi yapılan kişilere sınırlar.

1. `openssl rand -hex 32` ile aktarıcıya özel bir anahtar oluştur ve sunucuda `PHONE_DIRECTORY_KEY` olarak ayarla. Mevcut bir aktarıcıyı güncellerken aynı dizin anahtarını kullan. Anahtar değişirse önceki numara kayıtları bulunamaz.
2. Node sunucusunu yeni dosyalarla yeniden başlat. Var olan SQLite dosyası korunur. Cloudflare Worker için güncel `schema.sql` dosyasını aynı D1 veritabanına uygula ve `worker.mjs` ile `phone.mjs` dosyalarını dağıt.
3. İki telefonda **CloseCells numaram** bölümünden ülke kodlu kendi numaranı ve görünen adını kaydet. Bulunma seçeneği açıkken numarayı bilen kayıtlı kullanıcılar doğrudan mesaj başlatabilir.
4. **Yeni kişi** ekranında ülke koduyla numara ve yerel isim yazabilir veya **Rehberden seç** ile bir kişiyi içeri alabilirsin. Uygulama sadece seçilen veya elle kaydedilen numarayı sorgular. Bir numara henüz kayıtlı değilse yerel kişi listesinde bekler.

Telefon hattı sahipliği dışarıdan doğrulanmaz. Sunucu numarayı ilk kaydeden cihaz anahtarına bağlar ve başka bir anahtarın bu kaydı devralmasına izin vermez. Numaralar sunucuda anahtarlı özet olarak saklanır. Kişi için rehberde veya elle yazılan yerel isim yalnızca telefondadır. HTTPS sorgularının gövdeleri sunucu günlüklerine yazılmamalıdır.

## 0.24 Numara kaydını kaldırma

Kaldırmadan önce **Ayarlar → CloseCells numaram → Kaydı kaldır** işlemini tamamla. HTTPS sunucusu isteği kayıtlı cihazın imzasıyla doğrular ve numara eşleştirmesini kaldırır. İşlem tamamlandığında uygulama onay gösterir. Telefonda saklanan sohbet geçmişi bu işlemden etkilenmez.
