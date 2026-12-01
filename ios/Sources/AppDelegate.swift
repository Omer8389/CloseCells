import UIKit
import Security

private enum StoreError: Error { case unavailable }
private struct Profile: Codable {
    var schema = 1
    var deviceId: String
    var displayName: String
    var familyId: String?
    var familyName: String?
}
private final class Vault {
    private let tag = Data("org.closecells.identity.v1".utf8)
    private var record: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "org.closecells.local.v1",
         kSecAttrAccount as String: "profile"]
    }
    private func identity(create: Bool) throws {
        let query: [String: Any] = [kSecClass as String: kSecClassKey,
          kSecAttrApplicationTag as String: tag, kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
          kSecAttrKeyClass as String: kSecAttrKeyClassPrivate, kSecReturnRef as String: true]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecSuccess { return }
        guard status == errSecItemNotFound, create else { throw StoreError.unavailable }
        let attributes: [String: Any] = [kSecAttrKeyType as String: kSecAttrKeyTypeECSECPrimeRandom,
          kSecAttrKeySizeInBits as String: 256,
          kSecPrivateKeyAttrs as String: [kSecAttrIsPermanent as String: true, kSecAttrApplicationTag as String: tag,
             kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]]
        guard SecKeyCreateRandomKey(attributes as CFDictionary, nil) != nil else { throw StoreError.unavailable }
    }
    func load() throws -> Profile? {
        var q = record; q[kSecReturnData as String] = true
        var value: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &value)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = value as? Data else { throw StoreError.unavailable }
        try identity(create: false)
        return try JSONDecoder().decode(Profile.self, from: data)
    }
    func save(_ profile: Profile, fresh: Bool) throws {
        try identity(create: fresh)
        let data = try JSONEncoder().encode(profile)
        let status: OSStatus
        if fresh {
            var q = record; q[kSecValueData as String] = data
            q[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            status = SecItemAdd(q as CFDictionary, nil)
        } else {
            status = SecItemUpdate(record as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        }
        guard status == errSecSuccess else { throw StoreError.unavailable }
    }
}
@UIApplicationMain
final class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let w = UIWindow(frame: UIScreen.main.bounds)
        w.rootViewController = Home(); w.makeKeyAndVisible(); window = w
        return true
    }
}
private final class Home: UIViewController {
    private let vault = Vault()
    private var profile: Profile?
    private var stack = UIStackView()
    private var field = UITextField()
    override func viewDidLoad() {
        super.viewDidLoad()
        do { profile = try vault.load(); render() } catch { blocked() }
    }
    private func layout() {
        view.subviews.forEach { $0.removeFromSuperview() }; view.backgroundColor = .white
        let scroll = UIScrollView(); scroll.translatesAutoresizingMaskIntoConstraints = false; view.addSubview(scroll)
        stack = UIStackView(); stack.axis = .vertical; stack.spacing = 16; stack.translatesAutoresizingMaskIntoConstraints = false; scroll.addSubview(stack)
        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([scroll.topAnchor.constraint(equalTo: guide.topAnchor),scroll.bottomAnchor.constraint(equalTo: guide.bottomAnchor),scroll.leadingAnchor.constraint(equalTo: guide.leadingAnchor),scroll.trailingAnchor.constraint(equalTo: guide.trailingAnchor),
          stack.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor,constant:24),stack.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor,constant:-24),
          stack.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor,constant:24),stack.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor,constant:-24),
          stack.widthAnchor.constraint(equalTo: scroll.frameLayoutGuide.widthAnchor,constant:-48)])
        label("CloseCells",32); label("0.01 • Yerel geliştirme prototipi",14)
    }
    private func label(_ text: String,_ size: CGFloat) {
        let l=UILabel(); l.text=text; l.font=UIFont.systemFont(ofSize:size); l.numberOfLines=0; stack.addArrangedSubview(l)
    }
    private func input(_ hint: String) {
        field=UITextField(); field.placeholder=hint; field.borderStyle = .roundedRect; stack.addArrangedSubview(field)
    }
    private func button(_ title: String,_ action: Selector) {
        let b=UIButton(type:.system); b.setTitle(title,for:.normal); b.addTarget(self,action:action,for:.touchUpInside); stack.addArrangedSubview(b)
    }
    private func blocked() { layout(); label("Yerel güvenli kayıt açılamadı. Mevcut veriler silinmedi.",18) }
    private func render() {
        layout()
        guard let p=profile else { label("Profil oluştur",22); input("Görünen ad (test adı)"); button("Profili kaydet",#selector(saveProfile)); return }
        label("Merhaba, "+p.displayName,22); label("Cihaz kimliği: "+p.deviceId,13)
        if let name=p.familyName { label("Yerel aile taslağı: "+name,18); label("Henüz doğrulanmış aile üyeliği veya ağ bağlantısı yok.",15) }
        else { input("Aile adı (test)"); button("Aile oluştur — yerel taslak",#selector(saveFamily)) }
        button("Aileye katıl",#selector(join)); label("Mesajlaşma ve çağrı: sonraki sürümler",14)
    }
    private func name() -> String? {
        let s=(field.text ?? "").trimmingCharacters(in:.whitespacesAndNewlines)
        guard !s.isEmpty, s.utf16.count <= 60 else { alert("1–60 karakter girin."); return nil }; return s
    }
    @objc private func saveProfile() {
        guard profile == nil, let n=name() else { return }
        let p=Profile(deviceId:UUID().uuidString.lowercased(),displayName:n)
        do { try vault.save(p,fresh:true); profile=p; render() } catch { blocked() }
    }
    @objc private func saveFamily() {
        guard var p=profile, p.familyId == nil, let n=name() else { return }
        p.familyId=UUID().uuidString.lowercased(); p.familyName=n
        do { try vault.save(p,fresh:false); profile=p; render() } catch { blocked() }
    }
    @objc private func join() { alert("QR doğrulaması ve yönetici onayı henüz etkin değil. Bu sürüm üyelik oluşturmaz.") }
    private func alert(_ text: String) {
        let a=UIAlertController(title:"CloseCells",message:text,preferredStyle:.alert)
        a.addAction(UIAlertAction(title:"Tamam",style:.default)); present(a,animated:true)
    }
}
