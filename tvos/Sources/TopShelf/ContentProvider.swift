import TVServices
import Foundation

final class ContentProvider: NSObject, TVTopShelfContentProvider {
    func loadTopShelfContent() async -> (any TVTopShelfContent)? {
        let channels = await Self.fetchChannels()
        let items: [TVTopShelfSectionedItem] = channels.map { ch in
            let item = TVTopShelfSectionedItem(identifier: ch.name)
            item.title = ch.name
            item.imageShape = .hdtv
            if let snap = ch.snapshot { item.setImageURL(snap, for: .screenScale1x); item.setImageURL(snap, for: .screenScale2x) }
            item.displayAction = TVTopShelfAction(url: URL(string: "telecomtv://channel/\(ch.name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? ch.name)")!)
            item.playAction = item.displayAction
            return item
        }
        let section = TVTopShelfItemCollection(items: items)
        section.title = "电信TV · 正在直播"
        return TVTopShelfSectionedContent(sections: [section])
    }

    struct Ch { let name: String; let snapshot: URL? }
    static func fetchChannels() async -> [Ch] {
        var req = URLRequest(url: URL(string: "http://192.168.6.2:8080/aptv.m3u")!)
        req.timeoutInterval = 5
        guard let (d, _) = try? await URLSession.shared.data(for: req) else { return fallback }
        var result: [Ch] = []; var name = ""
        for raw in String(decoding: d, as: UTF8.self).split(separator: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("#EXTINF") {
                name = line.split(separator: ",", maxSplits: 1).last.map(String.init) ?? ""
            } else if line.hasPrefix("http"), !name.isEmpty {
                var snap: URL?
                if let r = line.range(of: "/rtp/") {
                    snap = URL(string: "http://192.168.6.2:8085/snap/rtp/" + String(line[r.upperBound...]))
                }
                result.append(Ch(name: name, snapshot: snap)); name = ""
                if result.count >= 12 { break }
            }
        }
        return result.isEmpty ? fallback : result
    }
    static var fallback: [Ch] {
        ["CCTV1","CCTV2","CCTV3","CCTV4","CCTV5","CCTV6","CCTV8","CCTV13"].map {
            Ch(name: $0, snapshot: URL(string: "http://192.168.6.2:8080/logos/\($0).png"))
        }
    }
}
