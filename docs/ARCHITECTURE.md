# CloseCells — Mimari taslak 0.01
Durum: tasarım, uygulama veya güvenlik sertifikasyonu değil.

## Katmanlar
Android ve iOS arayüzleri; ortak protokol/iş kuralları; platform anahtar kasası ve şifreli yerel veritabanı; taşıma adaptörleri (LAN, internet P2P, gerektiğinde kullanıcı kontrollü röle). Medya, çağrı ve sosyal akış ayrı modüllerdir. Arayüz ağ durumundan bağımsızdır.
## Kimlik ve aile üyeliği
İlk cihaz yerel aile kimliği ve yönetici yetkisi oluşturur. Her cihaz kendi kriptografik kimliğini üretir; özel anahtar dışarı paylaşılmaz. Aile ve cihaz kimlikleri rastgele ve birbirinden bağımsızdır. Yönetici ve üye rolleri ayrı. Üyelik kaydı yönetici tarafından imzalanır; aile kimliği, cihaz açık anahtarı, rol, sıra numarası ve geçerlilik içerir. Davet kısa süreli, tek kullanımlı ve aileye bağlıdır; QR üzerinden kimlik parmak izi doğrulanır. Yönetici, katılacak cihazı kendi ekranında onaylar. Davet tek başına üyelik vermez. Eşler imzalı üyelik ve iptal kayıtlarını senkronize eder; eski sıra numaraları reddedilir. Çevrimdışı eş iptali öğrenene kadar eski üyelik bilgisi kullanabilir; anında küresel iptal garantisi yoktur. Yetki iptalinde gelecekteki grup anahtarları değiştirilir; önceki kopyalar uzaktan silinemez. İlk sürümde tek yönetici; güvenli yönetici kurtarması tasarlanmadan üretime geçilmez.
## Şifreleme
Kimlik anahtarları ve yerel anahtar sarmalama Android Keystore / iOS Keychain ile değerlendirilir. İncelenmiş kütüphane üzerinden kimliği doğrulanmış uçtan uca oturumlar; Signal PQXDH ve Double Ratchet adayları (sürüm, lisans, platform uyumu ve bakım durumu doğrulanacak). Kriptografik tasarım sıfırdan yazılmaz. Oturum anahtarı ve nonce yönetimi kütüphaneye bırakılır. Anahtar değişikliği görünür uyarı ve yeniden doğrulama gerektirir. Grup iletişimi başlangıçta yetkili cihazlara ayrı şifreli zarf ile gönderilir. Sosyal akışta paylaşım kapsamı cihaz bazında uygulanır. Medya için ayrı rastgele içerik anahtarı ve doğrulanmış şifreleme, anahtar yalnızca yetkili alıcıya şifreli oturum içinde iletilir.
## Depolama ve teslim
Mesaj, medya, üyelik ve teslim kayıtları şifreli yerel depoda. Gönderim kuyruğu kalıcı; rastgele mesaj kimliği, tekrar engelleme, yetkili alıcıdan doğrulanmış teslim onayı. Yedekleme isteğe bağlı, uçtan uca şifreli; anahtar kaybında kurtarma garantisi verilmez. Kullanıcının seçtiği cihazlarda şifreli çoğaltma; çevrimdışı cihazların tamamı erişilemezse teslim bekler. Kullanıcıya açık depolama kotası ve çoğaltma durumu gösterilir.
## Ağ ve çağrı
LAN ve internet üzerinden eş keşfi, NAT geçişi, bağlantı kurma ve gerekirse geçici şifreli röle; ayrı adaptörler. Merkezi kalıcı içerik deposu hedeflenmez. İnternet bağlantı keşfi ve iOS arka plan bildirimleri için altyapı gerekebilir; Apple APNs bağımlılığı ve metadata etkisi açıkça değerlendirilir. Çağrı medyasının uçtan uca korunması ayrıca doğrulanır; transport TLS tek başına E2EE sayılmaz.
## Platform kapıları
Android API 26 ve iOS 11 başlangıç hedefleri; güncel güvenlik kütüphaneleri, SDK, derleme ve dağıtım imkanları henüz doğrulanmadı. Eski işletim sistemleri güvenlik riski taşır; güvenlik özelliklerinden ödün verilerek uyumluluk sağlanmaz.
## Kaynaklar
- https://signal.org/docs/specifications/pqxdh/
- https://signal.org/docs/specifications/doubleratchet/
- https://developer.android.com/privacy-and-security/keystore
- https://developer.apple.com/documentation/security/restricting-keychain-item-accessibility
- https://developer.apple.com/documentation/usernotifications/pushing-background-updates-to-your-app
