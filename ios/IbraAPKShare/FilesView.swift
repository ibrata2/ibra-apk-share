import SwiftUI

/// الملفات المستلمة على الآيفون
struct FilesView: View {
    @State private var files: [URL] = []
    @State private var preview: URL?
    @State private var share: URL?

    var body: some View {
        NavigationView {
            ZStack {
                Theme.bg.ignoresSafeArea()
                if files.isEmpty {
                    VStack(spacing: 12) {
                        Image(systemName: "tray").font(.system(size: 54)).foregroundColor(Theme.muted)
                        Text("ما اكو ملفات مستلمة بعد").font(.headline)
                        Text("الملفات اللي تنزلها من الأندرويد أو السحابة تظهر هنا، وتلقاها بتطبيق «الملفات» ← على الـ iPhone ← Ibra APK Share")
                            .font(.subheadline).foregroundColor(Theme.muted).multilineTextAlignment(.center).padding(.horizontal, 30)
                    }
                } else {
                    List {
                        ForEach(files, id: \.self) { u in
                            HStack(spacing: 14) {
                                let fi = fileIcon(u.lastPathComponent)
                                Image(systemName: fi.0).font(.title2).foregroundColor(fi.1).frame(width: 36)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(u.lastPathComponent).font(.headline).lineLimit(2)
                                    Text(Fmt.size(size(u))).font(.caption).foregroundColor(Theme.muted)
                                }
                                Spacer()
                                Button(action: { share = u }) {
                                    Image(systemName: "square.and.arrow.up").font(.title3)
                                }
                                .buttonStyle(.borderless)
                            }
                            .padding(.vertical, 6)
                            .contentShape(Rectangle())
                            .onTapGesture { preview = u }
                            .listRowBackground(Theme.card)
                        }
                        .onDelete { idx in
                            for i in idx { try? FileManager.default.removeItem(at: files[i]) }
                            load()
                        }
                    }
                    .listStyle(.plain)
                    .refreshable { load() }
                }
            }
            .navigationTitle("ملفاتي")
            .navigationBarTitleDisplayMode(.inline)
        }
        .navigationViewStyle(.stack)
        .onAppear(perform: load)
        .sheet(item: $preview) { u in QuickLookView(url: u).ignoresSafeArea() }
        .sheet(item: $share) { u in ShareSheet(items: [u]) }
    }

    private func size(_ u: URL) -> Int64 {
        (try? FileManager.default.attributesOfItem(atPath: u.path)[.size] as? Int64) ?? 0
    }

    private func load() {
        let d = AppDirs.received
        let l = (try? FileManager.default.contentsOfDirectory(at: d, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        files = l.filter { !$0.lastPathComponent.hasPrefix(".") }.sorted {
            let a = (try? $0.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            let b = (try? $1.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            return a > b
        }
    }
}

struct AboutView: View {
    private var version: String {
        (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "1.2.0"
    }

    var body: some View {
        NavigationView {
            ZStack {
                Theme.bg.ignoresSafeArea()
                ScrollView {
                    VStack(spacing: 14) {
                        Image("Logo").resizable().frame(width: 120, height: 120)
                        Text("Ibra APK Share").font(.title.bold())
                        Text("الإصدار \(version)").foregroundColor(Theme.muted)
                        Text("برمجة وتطوير ابراهيم الخزرجي").font(.title3.bold()).foregroundColor(Theme.green).padding(.top, 6)
                        Text("انقل الصور والفيديو والملفات بين الآيفون والأندرويد وشاشة السيارة، عبر الواي فاي بدون إنترنت أو عبر السحابة برمز.")
                            .multilineTextAlignment(.center).foregroundColor(Theme.muted).padding(.horizontal)
                        link("🌐 موقع تطبيقاتي", "https://ibraprogram.netlify.app/", Theme.green)
                        link("✈️ تيليكرام ibraprogram", "https://t.me/ibraprogram", Theme.blue)
                        link("🎵 تيك توك ibraprogram", "https://www.tiktok.com/@ibraprogram", Theme.card)
                    }
                    .padding(24)
                    .frame(maxWidth: 520)
                    .frame(maxWidth: .infinity)
                }
            }
            .navigationTitle("حول")
            .navigationBarTitleDisplayMode(.inline)
        }
        .navigationViewStyle(.stack)
    }

    private func link(_ t: String, _ u: String, _ c: Color) -> some View {
        Link(destination: URL(string: u)!) {
            Text(t).font(.headline).frame(maxWidth: .infinity).frame(height: 54)
                .foregroundColor(.white)
                .background(RoundedRectangle(cornerRadius: 14).fill(c))
        }
    }
}
