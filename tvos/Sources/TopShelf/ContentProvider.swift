import TVServices
import Foundation
import UIKit

final class ContentProvider: TVTopShelfContentProvider {
    override func loadTopShelfContent() async -> (any TVTopShelfContent)? {
        var channels = await Self.fetchChannels()
        var seen = Set<String>(); channels = channels.filter { $0.snapshot != nil && seen.insert($0.name).inserted }
        if channels.count < 6 { for f in Self.fallback where seen.insert(f.name).inserted { channels.append(f) } }
        // CCTV1 当前节目截图作首项预览
        if let i = channels.firstIndex(where: { $0.name.hasPrefix("CCTV1") && !$0.name.contains("4K") }) { channels.insert(channels.remove(at: i), at: 0) }
        let picked = Array(channels.prefix(8))
        // 1.2.5 预览裁切修复：8085 截图 640×360 全帧，系统作背景填充裁切
        // 成局部放大。扩展内把截图缩进留边画布（四周深色边距），裁切只吃
        // 边距，完整画面可见；渲染失败回退远程 URL，不让预览空白。
        let images = await Self.paddedImages(for: picked)
        let items: [TVTopShelfSectionedItem] = picked.map { ch in
            let item = TVTopShelfSectionedItem(identifier: ch.name)
            item.title = ch.name
            item.expirationDate = Date().addingTimeInterval(900)  // 1.2.6 15分钟过期，系统更勤重拉新帧
            item.imageShape = .hdtv
            if let local = images[ch.name] {
                item.setImageURL(local, for: .screenScale1x); item.setImageURL(local, for: .screenScale2x)
            } else if let snap = ch.snapshot {
                item.setImageURL(snap, for: .screenScale1x); item.setImageURL(snap, for: .screenScale2x)
            }
            item.displayAction = TVTopShelfAction(url: URL(string: "telecomtv://channel/\(ch.name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? ch.name)")!)
            item.playAction = item.displayAction
            return item
        }
        // 永不返回 nil：动态条目常驻，图片拉不到系统保留旧图
        let section = TVTopShelfItemCollection(items: items)
        section.title = "电信TV · 正在直播"
        return TVTopShelfSectionedContent(sections: [section])
    }

    // 并行下载截图并渲染留边图到临时目录，返回 频道名 -> 本地文件 URL
    static func paddedImages(for channels: [Ch]) async -> [String: URL] {
        await withTaskGroup(of: (String, URL?).self) { group in
            for ch in channels {
                group.addTask {
                    guard let snap = ch.snapshot else { return (ch.name, nil) }
                    var req = URLRequest(url: snap); req.timeoutInterval = 5
                    req.cachePolicy = .reloadIgnoringLocalCacheData
                    guard let (data, _) = try? await URLSession.shared.data(for: req),
                          let img = UIImage(data: data) else { return (ch.name, nil) }
                    let canvas = CGSize(width: 1280, height: 720)
                    let renderer = UIGraphicsImageRenderer(size: canvas)
                    let out = renderer.image { ctx in
                        UIColor(red: 0.05, green: 0.07, blue: 0.06, alpha: 1).setFill()
                        ctx.fill(CGRect(origin: .zero, size: canvas))
                        // 截图缩至画布 70% 宽居中偏上，四周留边抗系统裁切
                        let w = canvas.width * 0.70
                        let h = w * img.size.height / max(img.size.width, 1)
                        let rect = CGRect(x: (canvas.width - w) / 2, y: (canvas.height - h) / 2 - 20,
                                          width: w, height: h)
                        img.draw(in: rect)
                    }
                    guard let jpg = out.jpegData(compressionQuality: 0.85) else { return (ch.name, nil) }
                    // 1.2.6 强制刷新：文件名带时间戳唯一化。旧版固定文件名，
                    // 系统按 URL 缓存旧图，装新版/重启仍显示旧放大画面。
                    let stamp = Int(Date().timeIntervalSince1970)
                    let file = FileManager.default.temporaryDirectory
                        .appendingPathComponent("topshelf-\(ch.name)-v126-\(stamp).jpg")
                    do { try jpg.write(to: file, options: .atomic); return (ch.name, file) }
                    catch { return (ch.name, nil) }
                }
            }
            var result: [String: URL] = [:]
            for await (name, url) in group { if let url { result[name] = url } }
            return result
        }
    }

    struct Ch { let name: String; let snapshot: URL? }
    static func fetchChannels() async -> [Ch] {
        var req = URLRequest(url: URL(string: "http://192.168.6.2:8080/aptv.m3u")!)
        req.timeoutInterval = 5
        req.cachePolicy = .reloadIgnoringLocalCacheData
        guard let (d, _) = try? await URLSession.shared.data(for: req) else { return fallback }
        var result: [Ch] = []; var name = ""
        for raw in String(decoding: d, as: UTF8.self).split(separator: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("#EXTINF") {
                name = line.split(separator: ",", maxSplits: 1).last.map(String.init) ?? ""
            } else if line.hasPrefix("http"), !name.isEmpty {
                var snap: URL?
                if let r = line.range(of: "/rtp/") {
                    snap = URL(string: "http://192.168.6.2:8085/snap/rtp/" + String(line[r.upperBound...]) + "?t=\(Int(Date().timeIntervalSince1970 / 300))")
                }
                result.append(Ch(name: name, snapshot: snap)); name = ""
                if result.count >= 8 { break }
            }
        }
        return result.isEmpty ? fallback : result
    }
    static var fallback: [Ch] {
        [("CCTV1","238.1.78.166:7200"),("CCTV2","238.1.78.235:7752"),
         ("CCTV3","238.1.78.170:7232"),("CCTV5","238.1.78.171:7240"),
         ("CCTV6","238.1.78.172:7248"),("CCTV8","238.1.78.173:7256")].map {
            Ch(name: $0.0, snapshot: URL(string: "http://192.168.6.2:8085/snap/rtp/\($0.1)?t=\(Int(Date().timeIntervalSince1970 / 300))"))
        }
    }
}
