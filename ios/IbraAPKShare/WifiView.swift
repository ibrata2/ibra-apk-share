import SwiftUI

/// الاتصال بجهاز أندرويد (أو شاشة السيارة) على نفس الواي فاي
struct WifiView: View {
    @EnvironmentObject var progress: ProgressModel
    @AppStorage("wifi_host") private var host = ""
    @AppStorage("wifi_pin") private var pin = ""
    @State private var client: DeviceClient?
    @State private var info: DeviceInfo?
    @State private var connecting = false
    @State private var error: String?
    @State private var scanning = false

    var body: some View {
        NavigationView {
            ZStack {
                Theme.bg.ignoresSafeArea()
                if let c = client, let i = info {
                    DeviceHome(client: c, info: i) {
                        client = nil
                        info = nil
                    }
                } else {
                    connectForm
                }
            }
            .navigationTitle("واي فاي")
            .navigationBarTitleDisplayMode(.inline)
        }
        .navigationViewStyle(.stack)
        .sheet(isPresented: $scanning) {
            ZStack(alignment: .bottom) {
                QRScanner { code in
                    scanning = false
                    if let r = DeviceClient.parse(qr: code) {
                        host = r.0
                        if !r.1.isEmpty { pin = r.1 }
                        connect()
                    } else {
                        error = "هذا الـ QR مو من Ibra APK Share"
                    }
                }
                .ignoresSafeArea()
                Text("وجّه الكاميرا على رمز QR الظاهر بتبويب «نقل الملفات»")
                    .padding().background(.black.opacity(0.6)).cornerRadius(12).padding(.bottom, 40)
            }
        }
        .onAppear {
            // للاختبار التلقائي فقط (وسائط التشغيل)
            if client == nil, let h = UserDefaults.standard.string(forKey: "autoHost") {
                host = h
                pin = UserDefaults.standard.string(forKey: "autoPin") ?? pin
                connect()
            }
        }
        .onOpenURL { url in
            if let r = DeviceClient.parse(qr: url.absoluteString) {
                host = r.0
                pin = r.1
                connect()
            }
        }
    }

    private var connectForm: some View {
        ScrollView {
            VStack(spacing: 16) {
                CardBox {
                    Label("الاتصال بجهاز أندرويد", systemImage: "wifi").font(.title3.bold())
                    Text("بالأندرويد أو شاشة السيارة: افتح تطبيق Ibra APK Share ← «نقل الملفات» ← «تشغيل الاستقبال»، وبعدها اكتب العنوان والرمز الظاهرين هنا. لازم الجهازين على نفس الواي فاي أو الهوتسبوت.")
                        .font(.subheadline).foregroundColor(Theme.muted)

                    Text("العنوان").font(.subheadline).foregroundColor(Theme.muted).padding(.top, 6)
                    TextField("192.168.43.1:8080", text: $host)
                        .keyboardType(.numbersAndPunctuation)
                        .textInputAutocapitalization(.never)
                        .disableAutocorrection(true)
                        .font(.system(size: 26, weight: .bold, design: .monospaced))
                        .multilineTextAlignment(.center)
                        .environment(\.layoutDirection, .leftToRight)
                        .padding(14)
                        .background(RoundedRectangle(cornerRadius: 14).fill(Theme.card))

                    Text("الرمز").font(.subheadline).foregroundColor(Theme.muted)
                    TextField("0000", text: $pin)
                        .keyboardType(.numberPad)
                        .font(.system(size: 36, weight: .bold, design: .monospaced))
                        .multilineTextAlignment(.center)
                        .environment(\.layoutDirection, .leftToRight)
                        .padding(12)
                        .background(RoundedRectangle(cornerRadius: 14).fill(Theme.card))

                    if let e = error {
                        Text(e).foregroundColor(Theme.red).font(.subheadline)
                    }

                    Button(action: connect) {
                        HStack {
                            if connecting { ProgressView().tint(.white) }
                            Text(connecting ? "جارٍ الاتصال…" : "اتصال").font(.title3.bold())
                        }
                        .frame(maxWidth: .infinity).frame(height: 60)
                    }
                    .buttonStyle(BigButton())
                    .disabled(connecting)

                    Button(action: { scanning = true }) {
                        Label("مسح QR بالكاميرا", systemImage: "qrcode.viewfinder")
                            .font(.headline).frame(maxWidth: .infinity).frame(height: 54)
                    }
                    .buttonStyle(BigButton(color: Theme.blue))
                }
                CardBox {
                    Label("بدون تطبيق؟", systemImage: "safari").font(.headline)
                    Text("تقدر تكتب العنوان بمتصفح Safari مباشرة (مثل http://192.168.43.1:8080) وترسل وتستلم من الصفحة.")
                        .font(.subheadline).foregroundColor(Theme.muted)
                }
            }
            .padding()
            .frame(maxWidth: 640)
            .frame(maxWidth: .infinity)
        }
    }

    private func connect() {
        let h = host.trimmingCharacters(in: .whitespaces)
            .replacingOccurrences(of: "http://", with: "")
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard !h.isEmpty else { error = "اكتب العنوان"; return }
        let fixedHost = h.contains(":") ? h : h + ":8080"
        host = fixedHost
        let c = DeviceClient(host: fixedHost, pin: pin.trimmingCharacters(in: .whitespaces))
        connecting = true
        error = nil
        Task {
            do {
                let i = try await c.info()
                await MainActor.run {
                    info = i
                    client = c
                    connecting = false
                }
            } catch {
                await MainActor.run {
                    connecting = false
                    self.error = (error as? NetError)?.message
                        ?? "ما گدرنا نتصل. تأكد إن الاستقبال شغال بالجهاز الثاني وإن الجهازين على نفس الشبكة.\n(إذا طلب الآيفون إذن «الشبكة المحلية» وافق عليه)"
                }
            }
        }
    }
}

/// الصفحة الرئيسية بعد الاتصال
struct DeviceHome: View {
    let client: DeviceClient
    let info: DeviceInfo
    var disconnect: () -> Void

    var body: some View {
        List {
            Section {
                HStack(spacing: 12) {
                    Image(systemName: "checkmark.circle.fill").foregroundColor(Theme.green).font(.title)
                    VStack(alignment: .leading) {
                        Text("متصل بـ \(info.name)").font(.headline)
                        Text(client.host).font(.caption).foregroundColor(Theme.muted)
                    }
                    Spacer()
                    Button("قطع", action: disconnect).foregroundColor(Theme.red)
                }
            }
            .listRowBackground(Theme.surface)

            Section(header: Text("ملفات الجهاز")) {
                ForEach(info.volumes) { v in
                    NavigationLink(destination: DeviceFolder(client: client, path: v.path, title: v.title)) {
                        HStack(spacing: 14) {
                            Image(systemName: v.kind == "usb" ? "externaldrive.fill" : v.kind == "sd" ? "sdcard.fill" : "iphone")
                                .font(.title2).foregroundColor(Theme.blueLight).frame(width: 36)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(v.title).font(.headline)
                                if v.total > 0 {
                                    Text("متاح \(Fmt.size(v.free)) من \(Fmt.size(v.total))").font(.caption).foregroundColor(Theme.muted)
                                }
                            }
                        }
                        .padding(.vertical, 8)
                    }
                }
                NavigationLink(destination: DeviceFolder(client: client, path: info.receive, title: "المستلمة")) {
                    HStack(spacing: 14) {
                        Image(systemName: "tray.and.arrow.down.fill").font(.title2).foregroundColor(Theme.green).frame(width: 36)
                        VStack(alignment: .leading, spacing: 3) {
                            Text("الملفات المستلمة").font(.headline)
                            Text("هنا تنحفظ الملفات اللي ترسلها من الآيفون").font(.caption).foregroundColor(Theme.muted)
                        }
                    }
                    .padding(.vertical, 8)
                }
            }
            .listRowBackground(Theme.card)
        }
        .listStyle(.insetGrouped)
    }
}

/// محتوى مجلد على جهاز الأندرويد: تنزيل ورفع
struct DeviceFolder: View {
    @EnvironmentObject var progress: ProgressModel
    let client: DeviceClient
    let path: String
    let title: String

    @State private var listing: DeviceListing?
    @State private var error: String?
    @State private var showPhotos = false
    @State private var showDocs = false
    @State private var showUploadMenu = false
    @State private var shareURL: URL?
    @State private var toast: String?

    var body: some View {
        ZStack(alignment: .bottom) {
            Theme.bg.ignoresSafeArea()
            Group {
                if let l = listing {
                    if l.items.isEmpty {
                        VStack { Spacer(); Text("المجلد فارغ").foregroundColor(Theme.muted); Spacer() }
                    } else {
                        List {
                            ForEach(l.items) { it in
                                if it.dir {
                                    NavigationLink(destination: DeviceFolder(client: client, path: it.path, title: it.name)) { row(it) }
                                        .listRowBackground(Theme.card)
                                } else {
                                    Button(action: { download(it) }) { row(it) }
                                        .listRowBackground(Theme.card)
                                }
                            }
                        }
                        .listStyle(.plain)
                        .refreshable { await load() }
                    }
                } else if let e = error {
                    VStack(spacing: 12) {
                        Spacer()
                        Text(e).foregroundColor(Theme.red)
                        Button("إعادة المحاولة") { Task { await load() } }
                        Spacer()
                    }
                } else {
                    VStack { Spacer(); ProgressView(); Spacer() }
                }
            }
            .padding(.bottom, 80)

            Button(action: { showUploadMenu = true }) {
                Label("إرسال للجهاز هنا", systemImage: "arrow.up.circle.fill")
                    .font(.title3.bold()).frame(maxWidth: .infinity).frame(height: 60)
            }
            .buttonStyle(BigButton())
            .padding()

            if let t = toast {
                Text(t).padding(12).background(Capsule().fill(Theme.surface)).padding(.bottom, 90)
                    .transition(.opacity)
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .confirmationDialog("إرسال من", isPresented: $showUploadMenu) {
            Button("الصور والفيديو") { showPhotos = true }
            Button("الملفات") { showDocs = true }
            Button("إلغاء", role: .cancel) {}
        }
        .sheet(isPresented: $showPhotos) { PhotoPicker { upload($0) } }
        .sheet(isPresented: $showDocs) { DocPicker { upload($0) } }
        .sheet(item: $shareURL) { u in ShareSheet(items: [u]) }
    }

    private func row(_ it: DeviceItem) -> some View {
        let (ic, color) = fileIcon(it.name, dir: it.dir)
        return HStack(spacing: 14) {
            Image(systemName: ic).font(.title2).foregroundColor(color).frame(width: 36)
            VStack(alignment: .leading, spacing: 3) {
                Text(it.name).font(.headline).foregroundColor(.white).lineLimit(2)
                Text(it.dir ? "مجلد" : Fmt.size(it.size)).font(.caption).foregroundColor(Theme.muted)
            }
            Spacer()
            if !it.dir { Image(systemName: "arrow.down.circle").font(.title2).foregroundColor(Theme.green) }
        }
        .padding(.vertical, 8)
    }

    private func load() async {
        do {
            let l = try await client.list(path)
            await MainActor.run { listing = l; error = nil }
        } catch {
            await MainActor.run { self.error = (error as? NetError)?.message ?? "انقطع الاتصال بالجهاز" }
        }
    }

    private func show(_ t: String) {
        withAnimation { toast = t }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) { withAnimation { toast = nil } }
    }

    private func download(_ it: DeviceItem) {
        progress.start("جارٍ التنزيل…", total: it.size)
        progress.task = Task {
            do {
                let u = try await client.download(it) { got in progress.update(it.name, got, it.size) }
                await MainActor.run {
                    progress.finish()
                    show("انحفظ في «ملفاتي» ✅")
                    shareURL = u
                }
            } catch {
                await MainActor.run {
                    progress.finish()
                    if !Task.isCancelled { show("فشل التنزيل") }
                }
            }
        }
    }

    private func upload(_ files: [URL]) {
        guard !files.isEmpty else { return }
        let sizes = files.map { (try? FileManager.default.attributesOfItem(atPath: $0.path)[.size] as? Int64) ?? 0 }
        let total = sizes.reduce(0, +)
        progress.start("جارٍ الإرسال…", total: total)
        progress.task = Task {
            var done: Int64 = 0
            var failed = 0
            for (i, f) in files.enumerated() {
                if Task.isCancelled { break }
                let before = done
                do {
                    try await client.upload(file: f, name: f.lastPathComponent, toDir: path) { sent in
                        progress.update(f.lastPathComponent, before + sent, total)
                    }
                } catch {
                    failed += 1
                }
                done += sizes[i]
            }
            let failedCount = failed
            await MainActor.run {
                progress.finish()
                show(failedCount == 0 ? "تم الإرسال ✅" : "فشل \(failedCount) ملف")
            }
            await load()
        }
    }
}

extension URL: Identifiable {
    public var id: String { absoluteString }
}
