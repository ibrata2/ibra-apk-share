import SwiftUI

/// إرسال واستلام بالسحابة برمز من 6 أرقام
struct CloudView: View {
    @EnvironmentObject var progress: ProgressModel
    @State private var picked: [URL] = []
    @State private var duration = 1
    @State private var once = true
    @State private var showPhotos = false
    @State private var showDocs = false
    @State private var showMenu = false
    @State private var code = ""
    @State private var sends: [CloudSend] = CloudSends.all()
    @State private var resultCode: CloudSend?
    @State private var found: CloudInfo?
    @State private var received: [URL] = []
    @State private var showReceived = false
    @State private var alert: String?
    @State private var now = Date()

    private let durations: [(String, TimeInterval)] = [
        ("10 دقائق", 600), ("20 دقيقة", 1200), ("ساعة", 3600), ("6 ساعات", 21600), ("يوم", 86400)
    ]
    private let timer = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    var body: some View {
        NavigationView {
            ZStack {
                Theme.bg.ignoresSafeArea()
                ScrollView {
                    VStack(spacing: 16) {
                        receiveCard
                        sendCard
                        if !activeSends.isEmpty { sendsCard }
                    }
                    .padding()
                    .frame(maxWidth: 640)
                    .frame(maxWidth: .infinity)
                }
                .alert(item: $found) { info in
                    Alert(title: Text("لگينا \(info.files.count) ملف"),
                          message: Text(foundMessage(info)),
                          primaryButton: .default(Text("تنزيل")) { download(info) },
                          secondaryButton: .cancel(Text("إلغاء")))
                }
            }
            .navigationTitle("السحابة")
            .navigationBarTitleDisplayMode(.inline)
        }
        .navigationViewStyle(.stack)
        .onReceive(timer) { now = $0 }
        .onAppear {
            // للاختبار التلقائي فقط (وسائط التشغيل)
            if code.isEmpty, let c = UserDefaults.standard.string(forKey: "autoCode"), c.count == 6 {
                code = c
                fetch()
            }
        }
        .confirmationDialog("اختيار من", isPresented: $showMenu) {
            Button("الصور والفيديو") { showPhotos = true }
            Button("الملفات") { showDocs = true }
            Button("إلغاء", role: .cancel) {}
        }
        .sheet(isPresented: $showPhotos) { PhotoPicker { picked += $0 } }
        .sheet(isPresented: $showDocs) { DocPicker { picked += $0 } }
        .sheet(item: $resultCode) { s in CodeSheet(send: s) }
        .sheet(isPresented: $showReceived) { ShareSheet(items: received) }
        .alert(item: Binding(get: { alert.map { AlertText(text: $0) } }, set: { _ in alert = nil })) { a in
            Alert(title: Text(a.text))
        }
    }

    private var activeSends: [CloudSend] { sends.filter { $0.expires > now } }

    private var receiveCard: some View {
        CardBox {
            Label("استلام برمز", systemImage: "icloud.and.arrow.down").font(.title3.bold())
            Text("اكتب الرمز (6 أرقام) اللي طلع بالجهاز الثاني").font(.subheadline).foregroundColor(Theme.muted)
            TextField("000000", text: $code)
                .keyboardType(.numberPad)
                .font(.system(size: 40, weight: .bold, design: .monospaced))
                .multilineTextAlignment(.center)
                .environment(\.layoutDirection, .leftToRight)
                .padding(12)
                .background(RoundedRectangle(cornerRadius: 14).fill(Theme.card))
                .onChange(of: code) { v in
                    let d = String(v.filter(\.isNumber).prefix(6))
                    if d != v { code = d }
                }
            Button(action: fetch) {
                Text("بحث وتنزيل").font(.title3.bold()).frame(maxWidth: .infinity).frame(height: 58)
            }
            .buttonStyle(BigButton())
        }
    }

    private var sendCard: some View {
        CardBox {
            Label("إرسال بالسحابة", systemImage: "icloud.and.arrow.up").font(.title3.bold())
            Text("ترفع الملفات ويطلعلك رمز من 6 أرقام. الجهاز الثاني (أندرويد أو آيفون) يكتب الرمز وينزلها. تنحذف تلقائياً بعد المدة.")
                .font(.subheadline).foregroundColor(Theme.muted)

            Button(action: { showMenu = true }) {
                Label(picked.isEmpty ? "اختيار ملفات" : "إضافة ملفات", systemImage: "plus.circle.fill")
                    .font(.headline).frame(maxWidth: .infinity).frame(height: 52)
            }
            .buttonStyle(BigButton(color: Theme.blue))

            if !picked.isEmpty {
                ForEach(picked, id: \.self) { u in
                    HStack {
                        let fi = fileIcon(u.lastPathComponent)
                        Image(systemName: fi.0).foregroundColor(fi.1)
                        Text(u.lastPathComponent).lineLimit(1).truncationMode(.middle)
                        Spacer()
                        Button(action: { picked.removeAll { $0 == u } }) {
                            Image(systemName: "xmark.circle.fill").foregroundColor(Theme.muted)
                        }
                    }
                    .font(.subheadline)
                }
                Text("يبقى لمدة:").font(.subheadline).foregroundColor(Theme.muted).padding(.top, 4)
                Picker("المدة", selection: $duration) {
                    ForEach(0..<durations.count, id: \.self) { i in Text(durations[i].0).tag(i) }
                }
                .pickerStyle(.segmented)
                Toggle("يُحذف بعد أول تحميل", isOn: $once).tint(Theme.green)
                Button(action: upload) {
                    Text("رفع وإنشاء الرمز").font(.title3.bold()).frame(maxWidth: .infinity).frame(height: 58)
                }
                .buttonStyle(BigButton())
            }
        }
    }

    private var sendsCard: some View {
        CardBox {
            Text("الرموز الفعالة").font(.headline)
            ForEach(activeSends) { s in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(pretty(s.code)).font(.system(size: 26, weight: .bold, design: .monospaced)).foregroundColor(Theme.green)
                            .environment(\.layoutDirection, .leftToRight)
                        Text("باقي \(remaining(s.expires))\(s.once ? "  •  مرة واحدة" : "")").font(.caption).foregroundColor(Theme.muted)
                        Text(s.names).font(.caption).foregroundColor(Theme.muted).lineLimit(1)
                    }
                    Spacer()
                    Button("حذف") { delete(s) }
                        .font(.headline).padding(.horizontal, 16).frame(height: 44)
                        .buttonStyle(BigButton(color: Theme.red))
                }
                .padding(10)
                .background(RoundedRectangle(cornerRadius: 12).fill(Theme.card))
                .onTapGesture { resultCode = s }
            }
        }
    }

    private func foundMessage(_ info: CloudInfo) -> String {
        var lines: [String] = []
        for f in info.files {
            lines.append("• " + f.name + " (" + Fmt.size(f.bytes) + ")")
        }
        var m = lines.joined(separator: "\n")
        m += "\n\nالحجم الكلي: " + Fmt.size(info.total)
        if info.once { m += "\n⚠️ راح تنحذف من السحابة بعد التنزيل" }
        return m
    }

    private func pretty(_ c: String) -> String { c.count == 6 ? "\(c.prefix(3)) \(c.suffix(3))" : c }

    private func remaining(_ d: Date) -> String {
        let s = max(0, Int(d.timeIntervalSince(now)))
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
                         : String(format: "%d:%02d", s / 60, s % 60)
    }

    private func upload() {
        let files = picked
        let exp = Date().addingTimeInterval(durations[duration].1)
        let isOnce = once
        progress.start("جارٍ الرفع…")
        progress.task = Task {
            do {
                let c = try await Cloud.upload(files: files, expires: exp, once: isOnce) { n, d, t in progress.update(n, d, t) }
                let s = CloudSend(code: c, expires: exp, once: isOnce, names: files.map { $0.lastPathComponent }.joined(separator: "، "))
                CloudSends.add(s)
                await MainActor.run {
                    progress.finish()
                    picked = []
                    sends = CloudSends.all()
                    resultCode = s
                }
            } catch {
                await MainActor.run {
                    progress.finish()
                    if !Task.isCancelled { alert = "مشكلة بالإنترنت: \(error.localizedDescription)" }
                }
            }
        }
    }

    private func fetch() {
        let c = code
        guard c.count == 6 else { alert = "الرمز لازم يكون 6 أرقام"; return }
        progress.start("جارٍ البحث عن الرمز…")
        progress.task = Task {
            do {
                let info = try await Cloud.info(c)
                await MainActor.run { progress.finish(); found = info }
            } catch {
                await MainActor.run { progress.finish(); alert = error.localizedDescription }
            }
        }
    }

    private func download(_ info: CloudInfo) {
        progress.start("جارٍ التنزيل…", total: info.total)
        progress.task = Task {
            do {
                let urls = try await Cloud.download(info) { n, d, t in progress.update(n, d, t) }
                await MainActor.run {
                    progress.finish()
                    code = ""
                    received = urls
                    showReceived = true
                }
            } catch {
                await MainActor.run {
                    progress.finish()
                    if !Task.isCancelled { alert = "مشكلة بالإنترنت: \(error.localizedDescription)" }
                }
            }
        }
    }

    private func delete(_ s: CloudSend) {
        Task {
            do {
                try await Cloud.delete(s.code)
                CloudSends.remove(s.code)
                await MainActor.run { sends = CloudSends.all() }
            } catch {
                await MainActor.run { alert = "تعذر الحذف، تأكد من الإنترنت" }
            }
        }
    }
}

struct AlertText: Identifiable {
    let text: String
    var id: String { text }
}

extension CloudInfo: Identifiable {
    var id: String { code }
}

/// عرض الرمز بخط كبير مع نسخ ومشاركة
struct CodeSheet: View {
    let send: CloudSend
    @Environment(\.dismiss) private var dismiss
    @State private var share = false

    var body: some View {
        ZStack {
            Theme.bg.ignoresSafeArea()
            VStack(spacing: 18) {
                Image(systemName: "checkmark.seal.fill").font(.system(size: 54)).foregroundColor(Theme.green)
                Text("الرمز جاهز").font(.title2.bold())
                Text("\(send.code.prefix(3)) \(send.code.suffix(3))")
                    .font(.system(size: 64, weight: .heavy, design: .monospaced))
                    .foregroundColor(Theme.green)
                    .environment(\.layoutDirection, .leftToRight)
                    .textSelection(.enabled)
                Text("صالح لغاية الساعة \(send.expires.formatted(date: .omitted, time: .shortened))")
                    .foregroundColor(Theme.muted)
                if send.once { Text("ينحذف بعد أول تحميل").font(.subheadline).foregroundColor(Theme.muted) }
                HStack(spacing: 12) {
                    Button(action: { UIPasteboard.general.string = send.code }) {
                        Label("نسخ", systemImage: "doc.on.doc").font(.headline).frame(maxWidth: .infinity).frame(height: 54)
                    }
                    .buttonStyle(BigButton(color: Theme.blue))
                    Button(action: { share = true }) {
                        Label("مشاركة", systemImage: "square.and.arrow.up").font(.headline).frame(maxWidth: .infinity).frame(height: 54)
                    }
                    .buttonStyle(BigButton(color: Theme.blue))
                }
                Button(action: { dismiss() }) {
                    Text("تم").font(.title3.bold()).frame(maxWidth: .infinity).frame(height: 56)
                }
                .buttonStyle(BigButton())
            }
            .padding(24)
            .frame(maxWidth: 520)
        }
        .sheet(isPresented: $share) {
            ShareSheet(items: ["رمز الملفات بتطبيق Ibra APK Share: \(send.code)"])
        }
    }
}
