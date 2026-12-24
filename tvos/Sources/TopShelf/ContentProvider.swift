import TVServices
import Foundation
import UIKit

// 1.2.9 TopShelf 改静态海报：动态截图预览重启仍不恢复（系统缓存刷新时机
// 不可控），按用户思路改固定海报图+App名称（像 YouTube）。扩展本地渲染
// 海报、不拉网络、不依赖截图服务，永不空白；过期设 30 天，系统无需勤重拉。
final class ContentProvider: TVTopShelfContentProvider {
    override func loadTopShelfContent() async -> (any TVTopShelfContent)? {
        let item = TVTopShelfSectionedItem(identifier: "telecomtv-poster")
        item.title = "电信TV"
        item.expirationDate = Date().addingTimeInterval(30 * 24 * 3600)
        item.imageShape = .hdtv
        if let poster = Self.posterURL() {
            item.setImageURL(poster, for: .screenScale1x)
            item.setImageURL(poster, for: .screenScale2x)
        }
        item.displayAction = TVTopShelfAction(url: URL(string: "telecomtv://home")!)
        item.playAction = item.displayAction
        let section = TVTopShelfItemCollection(items: [item])
        section.title = "电信TV · 正在直播"
        return TVTopShelfSectionedContent(sections: [section])
    }

    // 本地渲染静态海报 1920×720：深色底 + 红色播放三角（与 App 图标一致）
    // +「电信TV」大字 + 副标题，居中排布抗系统填充裁切。
    // 2.2.0 海报改存 Application Support，避免被 CacheJanitor 每 15 分钟清临时目录
    static func posterURL() -> URL? {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
            .appendingPathComponent("TelecomTV", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let file = dir.appendingPathComponent("topshelf-poster-v201.jpg")
        if FileManager.default.fileExists(atPath: file.path) { return file }
        let canvas = CGSize(width: 1920, height: 720)
        let renderer = UIGraphicsImageRenderer(size: canvas)
        let img = renderer.image { ctx in
            // 深绿黑渐变底
            let colors = [UIColor(red: 0.04, green: 0.10, blue: 0.08, alpha: 1).cgColor,
                          UIColor(red: 0.02, green: 0.04, blue: 0.05, alpha: 1).cgColor]
            if let grad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(),
                                     colors: colors as CFArray, locations: [0, 1]) {
                ctx.cgContext.drawLinearGradient(grad, start: .zero,
                                                 end: CGPoint(x: canvas.width, y: canvas.height),
                                                 options: [])
            }
            let cx = canvas.width / 2
            // 红色圆角方块 + 白色播放三角（App 图标风格）
            let box = CGRect(x: cx - 90, y: 150, width: 180, height: 180)
            UIColor(red: 0.90, green: 0.16, blue: 0.14, alpha: 1).setFill()
            UIBezierPath(roundedRect: box, cornerRadius: 40).fill()
            let tri = UIBezierPath()
            tri.move(to: CGPoint(x: cx - 32, y: 195))
            tri.addLine(to: CGPoint(x: cx - 32, y: 285))
            tri.addLine(to: CGPoint(x: cx + 48, y: 240))
            tri.close()
            UIColor.white.setFill(); tri.fill()
            // App 名称
            let title = "电信TV" as NSString
            let titleAttrs: [NSAttributedString.Key: Any] = [
                .font: UIFont.systemFont(ofSize: 110, weight: .bold),
                .foregroundColor: UIColor.white]
            let ts = title.size(withAttributes: titleAttrs)
            title.draw(at: CGPoint(x: cx - ts.width / 2, y: 370), withAttributes: titleAttrs)
            // 副标题
            let sub = "正在直播 · 电信高清 + 1905" as NSString
            let subAttrs: [NSAttributedString.Key: Any] = [
                .font: UIFont.systemFont(ofSize: 44, weight: .medium),
                .foregroundColor: UIColor(white: 1, alpha: 0.72)]
            let ss = sub.size(withAttributes: subAttrs)
            sub.draw(at: CGPoint(x: cx - ss.width / 2, y: 510), withAttributes: subAttrs)
        }
        guard let jpg = img.jpegData(compressionQuality: 0.9) else { return nil }
        do { try jpg.write(to: file, options: .atomic); return file }
        catch { return nil }
    }
}
