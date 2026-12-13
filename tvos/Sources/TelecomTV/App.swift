import SwiftUI

@main
struct TelecomTVApp: App {
    var body: some Scene {
        WindowGroup { ContentView() }
    }
}

struct Channel: Identifiable, Hashable {
    let id = UUID()
    let name: String
    let group: String
    let logo: String?
    let url: URL
}

@MainActor
final class ChannelStore: ObservableObject {
    @Published var channels: [Channel] = []
    @Published var error: String?
    let subscription = URL(string: "http://192.168.6.2:8080/aptv.m3u")!

    var groups: [(String, [Channel])] {
        var order: [String] = []
        var map: [String: [Channel]] = [:]
        for c in channels {
            if map[c.group] == nil { order.append(c.group) }
            map[c.group, default: []].append(c)
        }
        return order.map { ($0, map[$0]!) }
    }

    func load() async {
        do {
            let (data, _) = try await URLSession.shared.data(from: subscription)
            channels = Self.parse(String(decoding: data, as: UTF8.self))
            if channels.isEmpty { error = "订阅为空" }
        } catch {
            self.error = "加载订阅失败: \(error.localizedDescription)"
        }
    }

    static func parse(_ text: String) -> [Channel] {
        var result: [Channel] = []
        var name = "", group = "其他", logo: String?
        for raw in text.split(separator: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("#EXTINF") {
                group = attr(line, "group-title") ?? "其他"
                logo = attr(line, "tvg-logo")
                name = line.split(separator: ",", maxSplits: 1).last.map(String.init) ?? "未知"
            } else if line.hasPrefix("http"), let url = URL(string: line), !name.isEmpty {
                result.append(Channel(name: name, group: group, logo: logo, url: url))
                name = ""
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

struct ContentView: View {
    @StateObject var store = ChannelStore()
    @State var playing: Channel?

    var body: some View {
        NavigationStack {
            List {
                if let e = store.error { Text(e).foregroundStyle(.red) }
                ForEach(store.groups, id: \.0) { group, chans in
                    Section(group) {
                        ForEach(chans) { ch in
                            Button {
                                playing = ch
                            } label: {
                                HStack(spacing: 24) {
                                    if let logo = ch.logo, let u = URL(string: logo) {
                                        AsyncImage(url: u) { img in
                                            img.resizable().scaledToFit()
                                        } placeholder: { Color.clear }
                                        .frame(width: 96, height: 54)
                                    }
                                    Text(ch.name).font(.title3)
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("电信TV")
        }
        .task { await store.load() }
        .fullScreenCover(item: $playing) { ch in
            PlayerView(channel: ch, all: store.channels) { playing = nil }
        }
    }
}
