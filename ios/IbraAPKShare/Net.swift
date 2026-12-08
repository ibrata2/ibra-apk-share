import Foundation

// MARK: - أدوات عامة

enum Fmt {
    static func size(_ b: Int64) -> String {
        let f = ByteCountFormatter()
        f.countStyle = .file
        return "\u{200E}" + f.string(fromByteCount: b) + "\u{200E}"
    }
}

enum AppDirs {
    /// مجلد الملفات المستلمة (يظهر بتطبيق الملفات: على الـ iPhone ← Ibra APK Share)
    static var received: URL {
        let d = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Received", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    static func unique(_ name: String, in dir: URL) -> URL {
        var url = dir.appendingPathComponent(name)
        if !FileManager.default.fileExists(atPath: url.path) { return url }
        let base = (name as NSString).deletingPathExtension
        let ext = (name as NSString).pathExtension
        var i = 2
        repeat {
            let n = ext.isEmpty ? "\(base) (\(i))" : "\(base) (\(i)).\(ext)"
            url = dir.appendingPathComponent(n)
            i += 1
        } while FileManager.default.fileExists(atPath: url.path)
        return url
    }
}

struct NetError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

/// رفع وتنزيل مع تقدم (يتابع عدد البايتات كل 0.2 ثانية)
enum Transfer {
    static let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 60
        c.timeoutIntervalForResource = 60 * 60 * 6
        c.waitsForConnectivity = false
        return URLSession(configuration: c)
    }()

    private static func watch(_ task: URLSessionTask, upload: Bool, onProgress: @escaping (Int64) -> Void) -> Timer {
        let t = Timer(timeInterval: 0.2, repeats: true) { _ in
            onProgress(upload ? task.countOfBytesSent : task.countOfBytesReceived)
        }
        RunLoop.main.add(t, forMode: .common)
        return t
    }

    static func data(_ req: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let (d, r) = try await session.data(for: req)
        guard let h = r as? HTTPURLResponse else { throw NetError(message: "bad response") }
        return (d, h)
    }

    /// صندوق لحفظ المهمة والمؤقت (بدل متغيرات ملتقطة)
    final class Box: @unchecked Sendable {
        var task: URLSessionTask?
        var timer: Timer?
    }

    static func upload(_ req: URLRequest, file: URL, onProgress: @escaping (Int64) -> Void) async throws -> (Data, HTTPURLResponse) {
        let box = Box()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (cont: CheckedContinuation<(Data, HTTPURLResponse), Error>) in
                let t = session.uploadTask(with: req, fromFile: file) { data, resp, err in
                    DispatchQueue.main.async { box.timer?.invalidate() }
                    if let err = err { cont.resume(throwing: err); return }
                    guard let h = resp as? HTTPURLResponse else { cont.resume(throwing: NetError(message: "bad response")); return }
                    cont.resume(returning: (data ?? Data(), h))
                }
                box.task = t
                DispatchQueue.main.async { box.timer = watch(t, upload: true, onProgress: onProgress) }
                t.resume()
            }
        } onCancel: {
            box.task?.cancel()
        }
    }

    /// ينزل الملف وينقله إلى dest
    static func download(_ req: URLRequest, to dest: URL, onProgress: @escaping (Int64) -> Void) async throws -> HTTPURLResponse {
        let box = Box()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (cont: CheckedContinuation<HTTPURLResponse, Error>) in
                let t = session.downloadTask(with: req) { tmp, resp, err in
                    DispatchQueue.main.async { box.timer?.invalidate() }
                    if let err = err { cont.resume(throwing: err); return }
                    guard let h = resp as? HTTPURLResponse, let tmp = tmp else {
                        cont.resume(throwing: NetError(message: "bad response")); return
                    }
                    if h.statusCode >= 400 { cont.resume(throwing: NetError(message: "HTTP \(h.statusCode)")); return }
                    do {
                        try? FileManager.default.removeItem(at: dest)
                        try FileManager.default.moveItem(at: tmp, to: dest)
                        cont.resume(returning: h)
                    } catch {
                        cont.resume(throwing: error)
                    }
                }
                box.task = t
                DispatchQueue.main.async { box.timer = watch(t, upload: false, onProgress: onProgress) }
                t.resume()
            }
        } onCancel: {
            box.task?.cancel()
        }
    }
}

// MARK: - الاتصال بجهاز الأندرويد عبر الواي فاي

struct DeviceVolume: Decodable, Identifiable {
    let title: String
    let path: String
    let kind: String
    let free: Int64
    let total: Int64
    var id: String { path }
}

struct DeviceInfo: Decodable {
    let name: String
    let receive: String
    let volumes: [DeviceVolume]
}

struct DeviceItem: Decodable, Identifiable {
    let name: String
    let path: String
    let dir: Bool
    let size: Int64
    let modified: Int64
    var id: String { path }
}

struct DeviceListing: Decodable {
    let path: String
    let volume: String
    let volumePath: String
    let items: [DeviceItem]
}

struct DeviceClient {
    var host: String   // 192.168.1.5:8080
    var pin: String

    var base: String { host.hasPrefix("http") ? host : "http://" + host }

    /// يقرأ العنوان والرمز من رابط QR مثل http://192.168.1.5:8080/#pin=1234
    static func parse(qr: String) -> (String, String)? {
        guard let u = URL(string: qr), let h = u.host else { return nil }
        let port = u.port.map { ":\($0)" } ?? ""
        var pin = ""
        if let f = u.fragment, let r = f.range(of: "pin=") { pin = String(f[r.upperBound...].prefix(4)) }
        return (h + port, pin)
    }

    func url(_ path: String, _ q: [String: String] = [:]) -> URL {
        var c = URLComponents(string: base + path)!
        var items = [URLQueryItem(name: "pin", value: pin)]
        for (k, v) in q { items.append(URLQueryItem(name: k, value: v)) }
        c.queryItems = items
        // + داخل الأسماء لازم يتشفّر
        c.percentEncodedQuery = c.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        return c.url!
    }

    private func get<T: Decodable>(_ path: String, _ q: [String: String] = [:]) async throws -> T {
        var r = URLRequest(url: url(path, q))
        r.timeoutInterval = 12
        let (d, h) = try await Transfer.data(r)
        if h.statusCode == 401 { throw NetError(message: "الرمز غلط") }
        if h.statusCode >= 400 { throw NetError(message: "HTTP \(h.statusCode)") }
        return try JSONDecoder().decode(T.self, from: d)
    }

    func info() async throws -> DeviceInfo { try await get("/api/info") }
    func list(_ path: String) async throws -> DeviceListing { try await get("/api/list", ["path": path]) }

    func download(_ item: DeviceItem, onProgress: @escaping (Int64) -> Void) async throws -> URL {
        let dest = AppDirs.unique(item.name, in: AppDirs.received)
        _ = try await Transfer.download(URLRequest(url: url("/api/dl", ["path": item.path])), to: dest, onProgress: onProgress)
        return dest
    }

    func upload(file: URL, name: String, toDir dir: String?, onProgress: @escaping (Int64) -> Void) async throws {
        var q = ["name": name]
        if let d = dir { q["dir"] = d }
        var r = URLRequest(url: url("/api/up", q))
        r.httpMethod = "PUT"
        r.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        let (_, h) = try await Transfer.upload(r, file: file, onProgress: onProgress)
        if h.statusCode == 401 { throw NetError(message: "الرمز غلط") }
        if h.statusCode >= 400 { throw NetError(message: "HTTP \(h.statusCode)") }
    }
}

// MARK: - السحابة المؤقتة (نفس طريقة تطبيق الأندرويد)

struct CloudItem: Identifiable {
    let name: String
    let bytes: Int64
    var id: String { name }
}

struct CloudInfo {
    let code: String
    let expires: Date?
    let once: Bool
    let from: String
    let files: [CloudItem]
    var total: Int64 { files.reduce(0) { $0 + $1.bytes } }
}

enum CloudError: LocalizedError {
    case notFound, expired, incomplete
    var errorDescription: String? {
        switch self {
        case .notFound: return "ما لگينا ملفات بهذا الرمز (ممكن انحذفت أو الرمز غلط)"
        case .expired: return "انتهت مدة هذا الرمز وانحذفت الملفات"
        case .incomplete: return "الملفات بعدها دا ترتفع، حاول بعد شوية"
        }
    }
}

enum Cloud {
    static let host = "https://filebin.net/"
    static let meta = "ibra-meta.json"
    static let ua = "IbraApkShare/1.2 curl/8.5.0"

    static func bin(_ code: String) -> String { "ibrashare" + code }

    static func enc(_ s: String) -> String {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "/?#+&")
        return s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
    }

    static func req(_ path: String, method: String = "GET") -> URLRequest {
        var r = URLRequest(url: URL(string: host + path)!)
        r.httpMethod = method
        r.setValue(ua, forHTTPHeaderField: "User-Agent")
        // بدونه filebin يرجع صفحة تحذير HTML بدل الملف
        r.httpShouldHandleCookies = false
        r.setValue("verified=2024-05-24", forHTTPHeaderField: "Cookie")
        return r
    }

    /// قائمة ملفات المجلد أو nil
    static func listing(_ code: String) async throws -> [[String: Any]]? {
        var r = req(bin(code))
        r.setValue("application/json", forHTTPHeaderField: "Accept")
        let (d, h) = try await Transfer.data(r)
        if h.statusCode == 404 { return nil }
        if h.statusCode >= 400 { throw NetError(message: "HTTP \(h.statusCode)") }
        let j = try JSONSerialization.jsonObject(with: d) as? [String: Any]
        let files = j?["files"] as? [[String: Any]] ?? []
        return files.isEmpty ? nil : files
    }

    static func newCode() async throws -> String {
        for _ in 0..<12 {
            let c = String(Int.random(in: 100000...999999))
            if try await listing(c) == nil { return c }
        }
        throw NetError(message: "no free code")
    }

    static func upload(files: [URL], expires: Date, once: Bool, onProgress: @escaping (String, Int64, Int64) -> Void) async throws -> String {
        let code = try await newCode()
        let total = files.reduce(Int64(0)) { s, u in
            s + ((try? FileManager.default.attributesOfItem(atPath: u.path)[.size] as? Int64) ?? 0)
        }
        var done: Int64 = 0
        do {
            for f in files {
                let name = f.lastPathComponent
                var r = req(bin(code) + "/" + enc(name), method: "POST")
                r.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
                let before = done
                let (_, h) = try await Transfer.upload(r, file: f) { sent in onProgress(name, before + sent, total) }
                if h.statusCode >= 300 { throw NetError(message: "upload HTTP \(h.statusCode)") }
                done += (try? FileManager.default.attributesOfItem(atPath: f.path)[.size] as? Int64) ?? 0
                onProgress(name, done, total)
            }
            let m: [String: Any] = ["v": 1, "expires": Int64(expires.timeIntervalSince1970 * 1000), "once": once,
                                    "from": "iPhone", "names": files.map { $0.lastPathComponent }]
            let md = try JSONSerialization.data(withJSONObject: m)
            let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("meta-\(code).json")
            try md.write(to: tmp)
            var r = req(bin(code) + "/" + meta, method: "POST")
            r.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
            _ = try await Transfer.upload(r, file: tmp) { _ in }
            try? FileManager.default.removeItem(at: tmp)
        } catch {
            try? await delete(code)
            throw error
        }
        return code
    }

    static func info(_ code: String) async throws -> CloudInfo {
        guard let files = try await listing(code) else { throw CloudError.notFound }
        var items: [CloudItem] = []
        var hasMeta = false
        for f in files {
            let n = f["filename"] as? String ?? ""
            if n == meta { hasMeta = true; continue }
            let b = (f["bytes"] as? NSNumber)?.int64Value ?? 0
            items.append(CloudItem(name: n, bytes: b))
        }
        if !hasMeta { throw CloudError.incomplete }
        let (d, h) = try await Transfer.data(req(bin(code) + "/" + meta))
        guard h.statusCode < 400, let m = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else { throw CloudError.incomplete }
        let ms = (m["expires"] as? NSNumber)?.doubleValue ?? 0
        let exp = ms > 0 ? Date(timeIntervalSince1970: ms / 1000) : nil
        if let e = exp, e < Date() {
            try? await delete(code)
            throw CloudError.expired
        }
        return CloudInfo(code: code, expires: exp, once: m["once"] as? Bool ?? false,
                         from: m["from"] as? String ?? "", files: items)
    }

    static func download(_ info: CloudInfo, onProgress: @escaping (String, Int64, Int64) -> Void) async throws -> [URL] {
        var saved: [URL] = []
        var done: Int64 = 0
        for it in info.files {
            let dest = AppDirs.unique(it.name, in: AppDirs.received)
            let before = done
            _ = try await Transfer.download(req(bin(info.code) + "/" + enc(it.name)), to: dest) { got in
                onProgress(it.name, before + got, info.total)
            }
            done += it.bytes
            saved.append(dest)
        }
        if info.once { try? await delete(info.code) }
        return saved
    }

    static func delete(_ code: String) async throws {
        let (_, h) = try await Transfer.data(req(bin(code), method: "DELETE"))
        if h.statusCode >= 400 && h.statusCode != 404 { throw NetError(message: "HTTP \(h.statusCode)") }
    }
}

// MARK: - الرموز المرسلة من هذا الآيفون

struct CloudSend: Codable, Identifiable {
    let code: String
    let expires: Date
    let once: Bool
    let names: String
    var id: String { code }
}

enum CloudSends {
    private static let key = "cloud_sends"

    static func all() -> [CloudSend] {
        guard let d = UserDefaults.standard.data(forKey: key),
              let l = try? JSONDecoder().decode([CloudSend].self, from: d) else { return [] }
        return l
    }

    static func save(_ l: [CloudSend]) {
        if let d = try? JSONEncoder().encode(l) { UserDefaults.standard.set(d, forKey: key) }
    }

    static func add(_ s: CloudSend) { save([s] + all()) }
    static func remove(_ code: String) { save(all().filter { $0.code != code }) }

    /// يحذف المنتهية من السحابة
    static func cleanup() async {
        for s in all() where s.expires < Date() {
            do {
                try await Cloud.delete(s.code)
                remove(s.code)
            } catch {}
        }
    }
}
