import SwiftUI

@main
struct TelecomTVApp: App {
    var body: some Scene { WindowGroup { ContentView() } }
}

struct Source: Identifiable, Hashable {
    var id: String { url.absoluteString }
    let label: String
    let url: URL
}

struct Channel: Identifiable, Hashable {
    var id: String { name }
    let name: String
    let group: String
    let logo: String?
    var sources: [Source]
    var url: URL { sources.first!.url }
}

struct ReplayItem: Identifiable, Hashable {
    var id: String { url.absoluteString }
    let channel: String
    let title: String
    let url: URL
}

@MainActor
final class ChannelStore: ObservableObject {
    @Published var channels: [Channel] = []
    @Published var replay: [ReplayItem] = []
    @Published var error: String?
    @Published var loading = true

    var groups: [(String, [Channel])] {
        var order: [String] = []; var map: [String: [Channel]] = [:]
        for c in channels {
            if map[c.group] == nil { order.append(c.group) }
            map[c.group, default: []].append(c)
        }
        return order.map { ($0, map[$0]!) }
    }

    func replay(for channel: Channel) -> [ReplayItem] {
        let key = Self.normalize(channel.name)
        return replay.filter { Self.normalize($0.channel) == key }
    }
    static func normalize(_ s: String) -> String {
        s.replacingOccurrences(of: "-HD", with: "")
         .replacingOccurrences(of: "HD", with: "")
         .replacingOccurrences(of: "-", with: "")
         .replacingOccurrences(of: " ", with: "")
         .uppercased()
    }
    func currentProgram(for channel: Channel) -> String? {
        // 回看表标题含 "MM-dd HH:mm-HH:mm 节目"，取最近已开始一条作节目信息
        replay(for: channel).last?.title
    }

    func load() async {
        loading = true
        async let aptv = fetch("http://192.168.6.2:8080/aptv.m3u")
        async let multi = fetch("http://192.168.6.2:8080/iptv.m3u")
        async let tvod = fetch("http://192.168.6.2:8082/tvod/list")
        let (a, m, t) = await (aptv, multi, tvod)
        var chans = Self.parseChannels(a ?? "")
        // 多源：iptv.m3u 同名频道 HD/SD/4K 变体并入
        let variants = Self.parseChannels(m ?? "")
        for i in chans.indices {
            for v in variants where v.name == chans[i].name {
                for s in v.sources where !chans[i].sources.contains(where: { $0.url == s.url }) {
                    chans[i].sources.append(Source(label: v.group.isEmpty ? "备源" : v.group, url: s.url))
                }
            }
            // 派生线路：GOP快切8084 / 直连4022（原始流，VLC解MP2）
            if let first = chans[i].sources.first,
               first.url.absoluteString.contains(":8081/") {
                let gop = first.url.absoluteString.replacingOccurrences(of: ":8081/", with: ":8084/")
                let direct = first.url.absoluteString.replacingOccurrences(of: ":8081/", with: ":4022/")
                if let u = URL(string: gop) { chans[i].sources.append(Source(label: "GOP快切", url: u)) }
                if let u = URL(string: direct) { chans[i].sources.append(Source(label: "直连原始", url: u)) }
            }
        }
        channels = chans
        replay = Self.parseReplay(t ?? "")
        loading = false
        if channels.isEmpty { error = "订阅加载失败，检查 PVE 8080 是否在线" }
    }

    func fetch(_ s: String) async -> String? {
        guard let u = URL(string: s) else { return nil }
        var req = URLRequest(url: u); req.timeoutInterval = 10
        guard let (d, _) = try? await URLSession.shared.data(for: req) else { return nil }
        return String(decoding: d, as: UTF8.self)
    }

    static func parseChannels(_ text: String) -> [Channel] {
        var result: [Channel] = []
        var name = "", group = "", logo: String?
        for raw in text.split(separator: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("#EXTINF") {
                group = attr(line, "group-title") ?? ""
                logo = attr(line, "tvg-logo")
                name = line.split(separator: ",", maxSplits: 1).last.map(String.init) ?? ""
            } else if line.hasPrefix("http"), let url = URL(string: line), !name.isEmpty {
                let label = group.isEmpty ? "默认" : group
                if let i = result.firstIndex(where: { $0.name == name && $0.group == group }) {
                    result[i].sources.append(Source(label: label, url: url))
                } else {
                    result.append(Channel(name: name, group: group.isEmpty ? "其他" : group,
                                          logo: logo, sources: [Source(label: "默认", url: url)]))
                }
                name = ""
            }
        }
        return result
    }

    static func parseReplay(_ text: String) -> [ReplayItem] {
        var result: [ReplayItem] = []
        var ch = "", title = ""
        for raw in text.split(separator: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("#EXTINF") {
                ch = attr(line, "tvg-name") ?? ""
                title = line.split(separator: ",", maxSplits: 1).last.map(String.init) ?? ""
            } else if line.hasPrefix("http"), let url = URL(string: line), !ch.isEmpty {
                result.append(ReplayItem(channel: ch, title: title, url: url))
                ch = ""
            }
        }
        return result
    }

    static func attr(_ line: String, _ key: String) -> String? {
        guard let r = line.range(of: "\(key)=\"") else { return nil }
        let rest = line[r.upperBound...]
        guard let end = rest.firstIndex(of: "\"") else { return nil }
        return String(rest[..<end])
    }
}

struct LogoView: View {
    let logo: String?; let name: String; var w: CGFloat = 110; var h: CGFloat = 62
    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 10).fill(.white.opacity(0.92))
            if let logo, let u = URL(string: logo) {
                AsyncImage(url: u) { img in img.resizable().scaledToFit().padding(6) }
                placeholder: { Text(name).font(.caption.bold()).foregroundStyle(.black).lineLimit(1) }
            } else {
                Text(name).font(.caption.bold()).foregroundStyle(.black).lineLimit(1).padding(4)
            }
        }.frame(width: w, height: h)
    }
}

struct ContentView: View {
    @StateObject var store = ChannelStore()
    @State var playing: Channel?
    @State var selectedGroup: String?
    @AppStorage("lastChannel") var lastChannel = ""

    var body: some View {
        ZStack {
            LinearGradient(colors: [Color(red: 0.45, green: 0.02, blue: 0.05), .black],
                           startPoint: .topLeading, endPoint: .bottomTrailing).ignoresSafeArea()
            if store.loading {
                VStack(spacing: 30) {
                    Text("电信TV").font(.system(size: 90, weight: .black))
                    ProgressView().scaleEffect(1.6)
                    Text("加载频道…").foregroundStyle(.secondary)
                }
            } else if let e = store.error, store.channels.isEmpty {
                VStack(spacing: 24) {
                    Text(e).font(.title2)
                    Button("重试") { Task { await store.load() } }
                }
            } else {
                HStack(alignment: .top, spacing: 0) {
                    // 左：分组
                    VStack(alignment: .leading, spacing: 6) {
                        Text("电信TV").font(.system(size: 54, weight: .black))
                            .foregroundStyle(.red).padding(.bottom, 18)
                        ForEach(store.groups, id: \.0) { g, chans in
                            Button { selectedGroup = g } label: {
                                HStack {
                                    Text(g).font(.title3.bold())
                                    Spacer()
                                    Text("\(chans.count)").foregroundStyle(.secondary)
                                }.frame(width: 300)
                            }
                            .buttonStyle(.plain)
                            .padding(.vertical, 10).padding(.horizontal, 18)
                            .background((selectedGroup ?? store.groups.first?.0) == g
                                        ? Color.red.opacity(0.85) : Color.white.opacity(0.08))
                            .clipShape(RoundedRectangle(cornerRadius: 14))
                        }
                        Spacer()
                        Text("共 \(store.channels.count) 台 · 回看 \(store.replay.count) 条")
                            .font(.callout).foregroundStyle(.secondary)
                    }
                    .padding(50)
                    // 右：频道
                    ScrollView {
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: 330), spacing: 26)], spacing: 26) {
                            ForEach(currentChannels) { ch in
                                Button { playing = ch; lastChannel = ch.name } label: {
                                    HStack(spacing: 18) {
                                        LogoView(logo: ch.logo, name: ch.name)
                                        VStack(alignment: .leading, spacing: 4) {
                                            Text(ch.name).font(.title3.bold()).lineLimit(1)
                                            Text("\(ch.sources.count) 源" +
                                                 (store.replay(for: ch).isEmpty ? "" : " · 可回看"))
                                                .font(.callout).foregroundStyle(.secondary)
                                        }
                                        Spacer()
                                    }.padding(16)
                                }
                                .buttonStyle(.card)
                            }
                        }.padding(50)
                    }
                }
            }
        }
        .task { await store.load() }
        .fullScreenCover(item: $playing) { ch in
            PlayerView(store: store, channel: ch) { playing = nil }
        }
    }
    var currentChannels: [Channel] {
        let g = selectedGroup ?? store.groups.first?.0
        return store.groups.first(where: { $0.0 == g })?.1 ?? store.channels
    }
}
