import Security
import UIKit
import UniformTypeIdentifiers
import WebKit

final class CloseCellsViewController: UIViewController, WKNavigationDelegate, UIDocumentPickerDelegate {
    typealias Reply = (Any?, String?) -> Void

    private var web: WKWebView!
    private var pendingFile: String?
    private var pickerReply: Reply?
    private var ready = false
    private let noRedirect = RejectRedirects()
    private lazy var network: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 10
        config.timeoutIntervalForResource = 20
        config.httpShouldSetCookies = false
        config.urlCache = nil
        return URLSession(configuration: config, delegate: noRedirect, delegateQueue: nil)
    }()

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(red: 0.96, green: 0.97, blue: 0.96, alpha: 1)
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.userContentController.addScriptMessageHandler(Bridge(self), contentWorld: .page, name: "closeCells")
        let web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = self
        web.isOpaque = false
        web.backgroundColor = .clear
        web.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(web)
        let safeArea = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            web.topAnchor.constraint(equalTo: safeArea.topAnchor),
            web.leadingAnchor.constraint(equalTo: safeArea.leadingAnchor),
            web.trailingAnchor.constraint(equalTo: safeArea.trailingAnchor),
            web.bottomAnchor.constraint(equalTo: safeArea.bottomAnchor)
        ])
        self.web = web
        if let home = Bundle.main.url(forResource: "index", withExtension: "html", subdirectory: "Web") {
            web.loadFileURL(home, allowingReadAccessTo: home.deletingLastPathComponent())
        } else {
            let label = UILabel(frame: .zero)
            label.text = "CloseCells arayüzü bulunamadı."
            label.textAlignment = .center
            web.removeFromSuperview()
            view = label
        }
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        let page = Bundle.main.url(forResource: "index", withExtension: "html", subdirectory: "Web")
        let local = navigationAction.request.url?.standardizedFileURL == page?.standardizedFileURL
        decisionHandler(local && navigationAction.request.url?.isFileURL == true ? .allow : .cancel)
    }

    func openExternal(_ url: URL) -> Bool {
        guard let data = try? smallFile(url) else { return false }
        pendingFile = data
        if ready { web.evaluateJavaScript("window.closeCellsOpenedFile?.()", completionHandler: nil) }
        return true
    }

    private func handle(_ message: WKScriptMessage, reply: @escaping Reply) {
        guard message.frameInfo.isMainFrame, message.webView === web,
              let body = message.body as? [String: Any], let op = body["op"] as? String else {
            reply(nil, "İstek tanınmadı.")
            return
        }
        do {
            switch op {
            case "identity.load": reply(try Identity.read(), nil)
            case "identity.save": try Identity.save(try text(body, limit: 8192)); reply(true, nil)
            case "state.load":
                let file = try stateFile()
                reply(FileManager.default.fileExists(atPath: file.path) ? try String(contentsOf: file, encoding: .utf8) : "", nil)
            case "state.save":
                try Data(try text(body, limit: 8_000_000).utf8).write(to: stateFile(), options: [.atomic, .completeFileProtection])
                reply(true, nil)
            case "pick": chooseFile(reply)
            case "share": try share(body, reply)
            case "pendingFile":
                ready = true
                let file = pendingFile
                pendingFile = nil
                reply(file ?? "", nil)
            case "sync": try relay(body, reply)
            default: reply(nil, "İstek tanınmadı.")
            }
        } catch { reply(nil, error.localizedDescription) }
    }

    private func text(_ body: [String: Any], limit: Int) throws -> String {
        guard let value = body["value"] as? String, value.utf8.count <= limit else { throw CloseCellsError.invalid }
        return value
    }

    private func stateFile() throws -> URL {
        var directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                     appropriateFor: nil, create: true).appendingPathComponent("CloseCells", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try directory.setResourceValues(values)
        return directory.appendingPathComponent("state.json")
    }

    private func chooseFile(_ reply: @escaping Reply) {
        guard pickerReply == nil else { reply(nil, "Dosya seçici açık."); return }
        pickerReply = reply
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.data], asCopy: true)
        picker.delegate = self
        present(picker, animated: true)
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        let reply = pickerReply
        pickerReply = nil
        reply?("", nil)
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        let reply = pickerReply
        pickerReply = nil
        guard let url = urls.first else { reply?("", nil); return }
        do { reply?(try smallFile(url), nil) }
        catch { reply?(nil, error.localizedDescription) }
    }

    private func smallFile(_ url: URL) throws -> String {
        guard url.isFileURL else { throw CloseCellsError.invalid }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        guard let data = try handle.read(upToCount: 4097), data.count <= 4096,
              let result = String(data: data, encoding: .utf8) else { throw CloseCellsError.invalid }
        return result
    }

    private func share(_ body: [String: Any], _ reply: @escaping Reply) throws {
        guard let value = body["value"] as? [String: String], let content = value["content"], content.utf8.count <= 4096,
              let name = value["name"], ["CloseCells-Davet.closecells", "CloseCells-Kabul.closecells", "CloseCells-Onay.closecells"].contains(name)
        else { throw CloseCellsError.invalid }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appendingPathComponent(name)
        try Data(content.utf8).write(to: file, options: [.atomic, .completeFileProtection])
        let controller = UIActivityViewController(activityItems: [file], applicationActivities: nil)
        controller.popoverPresentationController?.sourceView = view
        controller.popoverPresentationController?.sourceRect = CGRect(x: view.bounds.midX, y: view.bounds.midY, width: 1, height: 1)
        controller.completionWithItemsHandler = { _, completed, _, error in
            try? FileManager.default.removeItem(at: directory)
            reply(completed, error?.localizedDescription)
        }
        present(controller, animated: true)
    }

    private func relay(_ body: [String: Any], _ reply: @escaping Reply) throws {
        guard let fields = body["value"] as? [String: String], let raw = fields["origin"],
              var url = URLComponents(string: raw), url.scheme == "https", url.host?.isEmpty == false,
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil,
              url.path.isEmpty || url.path == "/",
              let access = fields["access"], matches(access, #"^[A-Za-z0-9_-]{24,128}$"#),
              let key = fields["key"], matches(key, #"^[A-Za-z0-9_-]{100,160}$"#),
              let signature = fields["signature"], matches(signature, #"^[A-Za-z0-9_-]{8,100}$"#),
              let payload = fields["body"], payload.utf8.count <= 32_768 else { throw CloseCellsError.invalid }
        url.path = "/v1/sync"
        guard let address = url.url else { throw CloseCellsError.invalid }
        var request = URLRequest(url: address)
        request.httpMethod = "POST"
        request.httpBody = Data(payload.utf8)
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("Bearer " + access, forHTTPHeaderField: "Authorization")
        request.setValue(key, forHTTPHeaderField: "X-CloseCells-Key")
        request.setValue(signature, forHTTPHeaderField: "X-CloseCells-Signature")
        network.dataTask(with: request) { data, response, error in
            DispatchQueue.main.async {
                if error != nil { reply(nil, "HTTPS bağlantısı kurulamadı."); return }
                guard let http = response as? HTTPURLResponse else { reply(nil, "Aktarıcı yanıtı alınamadı."); return }
                if http.statusCode == 401 { reply(nil, "Aile erişim anahtarını kontrol et."); return }
                guard http.statusCode == 200, let data = data, data.count <= 60_000,
                      let result = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                    reply(nil, "Aktarıcı yanıtı alınamadı."); return
                }
                reply(result, nil)
            }
        }.resume()
    }

    private func matches(_ value: String, _ pattern: String) -> Bool {
        value.range(of: pattern, options: .regularExpression) != nil && !value.contains("\n") && !value.contains("\r")
    }

    private final class Bridge: NSObject, WKScriptMessageHandlerWithReply {
        weak var owner: CloseCellsViewController?
        init(_ owner: CloseCellsViewController) { self.owner = owner }
        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage,
                                   replyHandler: @escaping Reply) {
            if let owner = owner { owner.handle(message, reply: replyHandler) }
            else { replyHandler(nil, "CloseCells ekranı kapalı.") }
        }
    }
}

private final class RejectRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

private enum Identity {
    private static let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "CloseCells.device", kSecAttrAccount as String: "device-identity"]

    static func read() throws -> String {
        var request = query
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return "" }
        guard status == errSecSuccess, let data = result as? Data,
              let value = String(data: data, encoding: .utf8) else { throw CloseCellsError.identity }
        return value
    }

    static func save(_ value: String) throws {
        var request = query
        request[kSecValueData as String] = Data(value.utf8)
        request[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(request as CFDictionary, nil) == errSecSuccess else { throw CloseCellsError.identity }
    }
}

private enum CloseCellsError: LocalizedError {
    case invalid, identity
    var errorDescription: String? {
        switch self {
        case .invalid: return "CloseCells isteği veya dosyası geçersiz."
        case .identity: return "Cihaz anahtarına erişilemedi."
        }
    }
}
