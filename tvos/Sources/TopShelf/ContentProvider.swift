import TVServices
import Foundation

final class ContentProvider: TVTopShelfContentProvider {
    override func loadTopShelfContent() async -> (any TVTopShelfContent)? {
        var channels = await Self.fetchChannels()
        var seen = Set<String>(); channels = channels.filter { $0.snapshot != nil && seen.insert($0.name).inserted }
        if channels.count < 6 { for f in Self.fallback where seen.insert(f.name).inserted { channels.append(f) } }
        // CCTV1 当前节目截图作首项预览
        if let i = channels.firstIndex(where: { $0.name.hasPrefix("CCTV1") && !$0.name.contains("4K") }) { channels.insert(channels.remove(at: i), at: 0) }
        let items: [TVTopShelfSectionedItem] = channels.map { ch in
            let bucket = Int(Date().timeIntervalSince1970 / 60)
            // v19 identifier 带分钟桶：恒定 identifier 会被系统缓存去重，预览消失后永不刷新
            let item = TVTopShelfSectionedItem(identifier: "\(ch.name)-\(bucket)")
            item.title = ch.name
            item.expirationDate = Date().addingTimeInterval(60)
            item.imageShape = .hdtv
            if let snap = ch.snapshot { item.setImageURL(snap, for: .screenScale1x); item.setImageURL(snap, for: .screenScale2x) }
            item.displayAction = TVTopShelfAction(url: URL(string: "telecomtv://channel/\(ch.name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? ch.name)")!)
            item.playAction = item.displayAction
            return item
        }
        let section = TVTopShelfItemCollection(items: items)
        section.title = "电信TV · 正在直播"
        // 动态预览：item 60秒过期，系统重新拉取最新频道截图（TopShelf不支持视频，用实时抓帧近似）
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
                    snap = URL(string: "http://192.168.6.2:8085/snap/rtp/" + String(line[r.upperBound...]) + "?t=\(Int(Date().timeIntervalSince1970 / 30))")
                }
                result.append(Ch(name: name, snapshot: snap)); name = ""
                if result.count >= 12 { break }
            }
        }
        return result.isEmpty ? fallback : result
    }
    static var fallback: [Ch] {
        // 订阅拉取失败时用已知央视截图兜底，避免预览空白
        [("CCTV1","238.1.78.166:7200"),("CCTV2","238.1.78.235:7752"),
         ("CCTV3","238.1.78.170:7232"),("CCTV5","238.1.78.171:7240"),
         ("CCTV6","238.1.78.172:7248"),("CCTV8","238.1.78.173:7256")].map {
            Ch(name: $0.0, snapshot: URL(string: "http://192.168.6.2:8085/snap/rtp/\($0.1)?t=\(Int(Date().timeIntervalSince1970 / 30))"))
        }
    }
}
