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

İlk davet eşleştirmesi mevcut yerel Wi‑Fi yöntemini kullanır. Eşleştirmeden sonra Wi‑Fi’ı kapatıp iki farklı mobil bağlantıyla sınayın.
