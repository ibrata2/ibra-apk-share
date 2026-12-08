import SwiftUI

@main
struct IbraAPKShareApp: App {
    @StateObject private var progress = ProgressModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(progress)
                .environment(\.layoutDirection, .rightToLeft)
                .preferredColorScheme(.dark)
                .tint(Theme.green)
        }
        .onChange(of: phase) { p in
            if p == .active { Task { await CloudSends.cleanup() } }
        }
    }
}

enum Theme {
    static let bg = Color(red: 0.02, green: 0.043, blue: 0.122)
    static let surface = Color(red: 0.039, green: 0.086, blue: 0.212)
    static let card = Color(red: 0.055, green: 0.118, blue: 0.278)
    static let stroke = Color(red: 0.118, green: 0.227, blue: 0.471)
    static let blue = Color(red: 0.118, green: 0.533, blue: 1.0)
    static let blueLight = Color(red: 0.36, green: 0.70, blue: 1.0)
    static let green = Color(red: 0.298, green: 0.859, blue: 0.235)
    static let muted = Color(red: 0.557, green: 0.639, blue: 0.812)
    static let red = Color(red: 0.9, green: 0.28, blue: 0.3)
}

/// نافذة التقدم المشتركة للرفع والتنزيل
final class ProgressModel: ObservableObject {
    @Published var visible = false
    @Published var title = ""
    @Published var file = ""
    @Published var done: Int64 = 0
    @Published var total: Int64 = 0
    var task: Task<Void, Never>?

    var fraction: Double { total > 0 ? min(1, Double(done) / Double(total)) : 0 }

    func start(_ title: String, total: Int64 = 0) {
        self.title = title
        file = ""
        done = 0
        self.total = total
        visible = true
        UIApplication.shared.isIdleTimerDisabled = true
    }

    func update(_ file: String, _ done: Int64, _ total: Int64) {
        DispatchQueue.main.async {
            self.file = file
            self.done = done
            if total > 0 { self.total = total }
        }
    }

    func finish() {
        visible = false
        task = nil
        UIApplication.shared.isIdleTimerDisabled = false
    }

    func cancel() {
        task?.cancel()
        finish()
    }
}

struct ContentView: View {
    @EnvironmentObject var progress: ProgressModel
    @State private var tab = UserDefaults.standard.integer(forKey: "startTab")

    init() {
        let a = UITabBarAppearance()
        a.configureWithOpaqueBackground()
        a.backgroundColor = UIColor(Theme.surface)
        UITabBar.appearance().standardAppearance = a
        UITabBar.appearance().scrollEdgeAppearance = a
        let n = UINavigationBarAppearance()
        n.configureWithOpaqueBackground()
        n.backgroundColor = UIColor(Theme.bg)
        n.titleTextAttributes = [.foregroundColor: UIColor.white]
        n.largeTitleTextAttributes = [.foregroundColor: UIColor.white]
        UINavigationBar.appearance().standardAppearance = n
        UINavigationBar.appearance().scrollEdgeAppearance = n
        UITableView.appearance().backgroundColor = .clear
    }

    var body: some View {
        ZStack {
            TabView(selection: $tab) {
                WifiView().tabItem { Label("واي فاي", systemImage: "wifi") }.tag(0)
                CloudView().tabItem { Label("السحابة", systemImage: "icloud.and.arrow.up") }.tag(1)
                FilesView().tabItem { Label("ملفاتي", systemImage: "folder") }.tag(2)
                AboutView().tabItem { Label("حول", systemImage: "info.circle") }.tag(3)
            }
            if progress.visible { ProgressOverlay() }
        }
        .onOpenURL { url in
            // فتح رابط QR مباشرة: ibrashare://… أو http://ip:port/#pin=
            if DeviceClient.parse(qr: url.absoluteString) != nil { tab = 0 }
        }
    }
}

struct ProgressOverlay: View {
    @EnvironmentObject var p: ProgressModel

    var body: some View {
        ZStack {
            Color.black.opacity(0.75).ignoresSafeArea()
            VStack(alignment: .leading, spacing: 12) {
                Text(p.title).font(.title3.bold())
                Text(p.file).font(.subheadline).foregroundColor(Theme.blueLight).lineLimit(1).truncationMode(.middle)
                ProgressView(value: p.fraction).tint(Theme.green).scaleEffect(x: 1, y: 2.4)
                    .padding(.vertical, 6)
                Text(p.total > 0 ? "\(Int(p.fraction * 100))٪  •  \(Fmt.size(p.done)) من \(Fmt.size(p.total))" : Fmt.size(p.done))
                    .font(.headline)
                Button(action: { p.cancel() }) {
                    Text("إلغاء").font(.headline).frame(maxWidth: .infinity).frame(height: 54)
                }
                .buttonStyle(BigButton(color: Theme.red))
            }
            .padding(22)
            .background(RoundedRectangle(cornerRadius: 20).fill(Theme.surface))
            .overlay(RoundedRectangle(cornerRadius: 20).stroke(Theme.stroke))
            .padding(24)
            .frame(maxWidth: 520)
        }
    }
}

struct BigButton: ButtonStyle {
    var color: Color = Theme.green
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundColor(.white)
            .background(RoundedRectangle(cornerRadius: 14).fill(color.opacity(configuration.isPressed ? 0.7 : 1)))
    }
}

struct CardBox<Content: View>: View {
    let content: Content
    init(@ViewBuilder _ c: () -> Content) { content = c() }
    var body: some View {
        VStack(alignment: .leading, spacing: 10) { content }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 18).fill(Theme.surface))
            .overlay(RoundedRectangle(cornerRadius: 18).stroke(Theme.stroke))
    }
}

func fileIcon(_ name: String, dir: Bool = false) -> (String, Color) {
    if dir { return ("folder.fill", Color(red: 1, green: 0.78, blue: 0.27)) }
    switch (name as NSString).pathExtension.lowercased() {
    case "jpg", "jpeg", "png", "gif", "heic", "webp", "bmp": return ("photo.fill", Theme.blueLight)
    case "mp4", "mov", "mkv", "avi", "3gp", "m4v", "webm", "ts": return ("film.fill", Color(red: 1, green: 0.42, blue: 0.42))
    case "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus": return ("music.note", Color(red: 0.78, green: 0.49, blue: 1))
    case "apk", "apks", "xapk": return ("shippingbox.fill", Theme.green)
    case "zip", "rar", "7z": return ("doc.zipper", Color(red: 1, green: 0.71, blue: 0.28))
    default: return ("doc.fill", Theme.muted)
    }
}
