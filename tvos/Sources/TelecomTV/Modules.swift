// 1.3.0 Nuvio 移植模块。
// 来源声明：以下机制移植/改写自 bobsupra/NuvioTVOS（GPL-3.0，
// https://github.com/bobsupra/NuvioTVOS），按电信源+1905 直播场景改造：
// 频道归一化合并（Core/IPTV/IPTVChannelGrouping）、EPG 刷新退避
// （Core/IPTV/IPTVGuideRefreshPolicy）、收藏/最近小模块、设置注册表
// （其 706 项索引生成管线的缩小版）。本文件以 GPL-3.0 发布，见仓库 LICENSE/NOTICE。
import SwiftUI
import CoreImage.CIFilterBuiltins

// MARK: - 频道归一化合并（思路移植自 Nuvio IPTVChannelGrouping，中文规则自加）
// 归一化 key：剥质量后缀（高清/超清/HD/FHD）、全半角统一、CCTV 别名统一；
// CCTV5+ 的 plus 保留与 CCTV5 分开；4K/8K/超高清保留为独立 key
// （超高清台是独立频道，不能并进普通台丢掉）。
enum ChannelGrouping {
    static func key(_ name: String) -> String {
        var s = name.uppercased()
            .replacingOccurrences(of: "＋", with: "+")
            .replacingOccurrences(of: " ", with: "")
            .replacingOccurrences(of: "-", with: "")
            .replacingOccurrences(of: "_", with: "")
        // 2.1.5重出 CCTV别名归一: 1905台名带描述后缀(CCTV3综艺/CCTV4中文国际/
        // CCTV5+体育赛事/CCTV16奥林匹克/CCTV16 4K),剥后缀并入电信同名台成网络备源;
        // CCTV4欧洲/CCTV4美洲是独立频道不剥,CCTV4K/CCTV8K超高清独立台不剥。
        if s.hasPrefix("CCTV") {
            let rest = String(s.dropFirst(4))
            let descriptive = ["综合", "财经", "综艺", "中文国际", "体育赛事", "体育", "电影",
                               "国防军事", "电视剧", "纪录", "科教", "戏曲", "社会与法", "新闻",
                               "少儿", "音乐", "奥林匹克", "农业农村",
                               "4K", "8K", "4K超高清", "8K超高清", "超高清"]
            for n in stride(from: 17, through: 1, by: -1) {
                for plus in ["+", ""] {
                    let head = "\(n)\(plus)"
                    if rest.hasPrefix(head), descriptive.contains(String(rest.dropFirst(head.count))) {
                        return "CCTV" + head
                    }
                }
            }
        }
        let ultra = s.contains("8K") || s.contains("4K") || s.contains("超高清")
        for suf in ["超高清", "高清", "超清", "FHD", "HD", "频道"] {
            s = s.replacingOccurrences(of: suf, with: "")
        }
        if ultra && !s.contains("K") { s += "ULTRA" }
        return s
    }
    // 2.2.0 统一清晰度评分：委托 tvQuality() 单一实现，与 ChannelStore.qualityScore 共用
    static func quality(_ name: String) -> Int {
        return tvQuality(for: name, group: "").rawValue
    }
}

// MARK: - 收藏/最近（移植自 Nuvio 小模块，UserDefaults 持久化）
@MainActor
final class LibraryStore: ObservableObject {
    static let shared = LibraryStore()
    @Published var favorites: [String] = UserDefaults.standard.stringArray(forKey: "favorites") ?? []
    @Published var recents: [String] = UserDefaults.standard.stringArray(forKey: "recents") ?? []
    func isFavorite(_ name: String) -> Bool { favorites.contains(name) }
    func toggleFavorite(_ name: String) {
        if let i = favorites.firstIndex(of: name) { favorites.remove(at: i) }
        else { favorites.append(name) }
        UserDefaults.standard.set(favorites, forKey: "favorites")
    }
    func recordRecent(_ name: String) {
        recents.removeAll { $0 == name }
        recents.insert(name, at: 0)
        if recents.count > 32 { recents = Array(recents.prefix(32)) }
        UserDefaults.standard.set(recents, forKey: "recents")
    }
}

// MARK: - EPG 刷新退避（整搬 Nuvio IPTVGuideRefreshPolicy 思路）
// 窗口 -6h~+48h；成功后下次刷新=断粮前 2h 钳制 [30分钟,12小时]；
// 失败退避 2/5/15/30/60 分钟；60s 时钟检查。防服务端停更时狂刷。
struct GuideRefreshPolicy {
    var failures = 0
    var nextRefresh = Date.distantPast
    mutating func succeeded(latestEnd: Date?) {
        failures = 0
        let base = (latestEnd ?? Date().addingTimeInterval(48 * 3600)).addingTimeInterval(-2 * 3600)
        let clamped = min(max(base.timeIntervalSinceNow, 1800), 12 * 3600)
        nextRefresh = Date().addingTimeInterval(clamped)
    }
    mutating func failed() {
        let steps: [Double] = [2, 5, 15, 30, 60]
        let m = steps[min(failures, steps.count - 1)]
        failures += 1
        nextRefresh = Date().addingTimeInterval(m * 60)
    }
    var due: Bool { Date() >= nextRefresh }
}

// 节目进度（0...1），无时间信息返回 nil
extension ReplayItem {
    var progress: Double? {
        guard let a = start, let b = end, b > a else { return nil }
        return min(max(Date().timeIntervalSince(a) / b.timeIntervalSince(a), 0), 1)
    }
    var timeRange: String {
        guard let a = start, let b = end else { return "" }
        return "\(Self.fmt2.string(from: a))-\(Self.fmt2.string(from: b))"
    }
}

// 进度条（Nuvio 频道行 2.5pt，卡片放大 4pt）
struct ProgressBar: View {
    let value: Double
    var height: CGFloat = 4
    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.12))
                Capsule().fill(TVTheme.accentBright)
                    .frame(width: max(geo.size.width * value, height))
            }
        }.frame(height: height)
    }
}
