import TVServices
import Foundation

final class ContentProvider: TVTopShelfContentProvider {
    override func loadTopShelfContent() async -> (any TVTopShelfContent)? {
        var channels = await Self.fetchChannels()
        var seen = Set<String>(); channels = channels.filter { $0.snapshot != nil && seen.insert($0.name).inserted }
        if channels.count < 6 { for f in Self.fallback where seen.insert(f.name).inserted { channels.append(f) } }
        // CCTV1 当前节目截图作首项预览
        if let i = channels.firstIndex(where: { $0.name.hasPrefix("CCTV1") && !$0.name.contains("4K") }) { channels.insert(channels.remove(at: i), at: 0) }
        let items: [TVTopShelfSectionedItem] = channels.prefix(8).map { ch in
            // v20 深查：v19 的 60 秒 expirationDate 过短，系统过期即撤下预览且
            // 重拉节流，表现为预览消失；分钟桶 identifier 每分钟换新又迫使图片
            // 全量重下（8085 抓帧慢）。改稳定 identifier + 30 分钟过期，
            // 图片 URL 仍带 30 秒桶，系统重拉时拿最新帧，过期前预览常驻。
            let item = TVTopShelfSectionedItem(identifier: ch.name)
            item.title = ch.name
            item.expirationDate = Date().addingTimeInterval(1800)
            item.imageShape = .hdtv
            if let snap = ch.snapshot { item.setImageURL(snap, for: .screenScale1x); item.setImageURL(snap, for: .screenScale2x) }
            item.displayAction = TVTopShelfAction(url: URL(string: "telecomtv://channel/\(ch.name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? ch.name)")!)
            item.playAction = item.displayAction
            return item
        }
        // v21 深查：扩展保留但无预览。静态图在包内且 Info.plist TVTopShelfImage 正确，
        // 动态条目一旦返回、图片却拉不到（扩展缺本地网络说明/8085慢），系统显示空白并
        // 覆盖静态图。先探活首图，失败返回 nil 让系统回退静态 Top Shelf 图兜底。
        if let first = channels.first?.snapshot {
            var req = URLRequest(url: first); req.timeoutInterval = 4
            let ok = (try? await URLSession.shared.data(for: req)).map { $0.0.count > 10000 } ?? false
            if !ok { return nil }
        } else { return nil }
        let section = TVTopShelfItemCollection(items: items)
        section.title = "电信TV · 正在直播"
        // 动态预览：30分钟过期后系统重拉最新截图（TopShelf不支持视频，用实时抓帧近似）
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
                if result.count >= 8 { break }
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
