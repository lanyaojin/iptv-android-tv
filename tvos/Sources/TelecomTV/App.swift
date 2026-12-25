import SwiftUI
import TVServices
import UIKit

@main
struct TelecomTVApp: App {
    init() {
        URLCache.shared = URLCache(memoryCapacity: 16<<20, diskCapacity: 32<<20)
        CacheJanitor.shared.start()
    }
    var body: some Scene { WindowGroup { ContentView() } }
}


// 主动自我清理（v24 立、1.2.5 加强）：软件运行期间定时巡检。
// 1.2.7 用户定巡检改回每 5 分钟（1.2.5 的 2 分钟太频繁）；用量超上限四分之一
// 提前清（原一半）；满 15 分钟无条件清 URL 缓存与临时目录旧文件
// （原 30 分钟）。清理只删可重下的数据（截图/台标/订阅响应），
// 不动频道、节目单与播放器，播放中清理不影响已建立的直播流。
// 收到系统内存警告立即清内存缓存，防长播内存堆积被系统终止。
// 界面不显示任何清理倒计时/计时提示（用户 2026-12-15 要求）。
final class CacheJanitor {
    static let shared = CacheJanitor()
    private var timer: Timer?
    private var lastFullClean = Date()
    private init() {
        NotificationCenter.default.addObserver(forName: UIApplication.didReceiveMemoryWarningNotification,
                                               object: nil, queue: .main) { _ in
            URLCache.shared.removeAllCachedResponses()
            Task { @MainActor in FrameImageCache.shared.clear() }
        }
    }
    func start() {
        guard timer == nil else { return }
        lastFullClean = Date()
        let t = Timer(timeInterval: 300, repeats: true) { [weak self] _ in self?.tick() }
        t.tolerance = 15
        RunLoop.main.add(t, forMode: .common)
        timer = t
    }
    private func tick() {
        let cache = URLCache.shared
        let overLimit = cache.currentMemoryUsage > (4 << 20) || cache.currentDiskUsage > (8 << 20)
        let expired = Date().timeIntervalSince(lastFullClean) >= 900
        guard overLimit || expired else { return }
        cache.removeAllCachedResponses()
        Self.pruneTemporaryFiles(olderThan: 900)
        lastFullClean = Date()
    }
    private static func pruneTemporaryFiles(olderThan age: TimeInterval) {
        let fm = FileManager.default
        let cutoff = Date().addingTimeInterval(-age)
        guard let items = try? fm.contentsOfDirectory(at: fm.temporaryDirectory,
                                                      includingPropertiesForKeys: [.contentModificationDateKey]) else { return }
        for item in items {
            if let m = try? item.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate,
               m < cutoff { try? fm.removeItem(at: item) }
        }
    }
}

// 2.1.5 换台垫底图内存缓存：已解码图片同步上屏，杜绝 AsyncImage 现场拉图
// 未到时回退纯黑约 1 秒（2.1.4 实机时黑时不黑根因）。
// 上限 50 MB（按图片数据字节计）+ 最多 20 帧，超限 LRU 淘汰最旧；
// 源面板/设置页可主动一键清理，内存警告自动清。
@MainActor
final class FrameImageCache: ObservableObject {
    static let shared = FrameImageCache()
    static let limitBytes = 50 << 20
    static let maxFrames = 20
    @Published private(set) var usageBytes = 0
    private var images: [String: UIImage] = [:]
    private var costs: [String: Int] = [:]
    private var order: [String] = []  // 旧 -> 新
    private var inflight: Set<String> = []
    private init() {}
    var usageText: String { "\(Int((Double(usageBytes) / 1048576.0).rounded())) / 50 MB" }
    func image(for url: URL?) -> UIImage? {
        guard let url, let img = images[url.absoluteString] else { return nil }
        touch(url.absoluteString)
        return img
    }
    func clear() {
        images.removeAll(); costs.removeAll(); order.removeAll(); usageBytes = 0
    }
    private func touch(_ key: String) {
        order.removeAll { $0 == key }; order.append(key)
    }
    private func store(_ img: UIImage, cost: Int, key: String) {
        if let old = costs[key] { usageBytes -= old }
        images[key] = img; costs[key] = cost; usageBytes += cost
        touch(key)
        while (usageBytes > Self.limitBytes || order.count > Self.maxFrames), let victim = order.first {
            order.removeFirst(); images[victim] = nil
            usageBytes -= costs[victim] ?? 0; costs[victim] = nil
        }
    }
    // 预取并解码入缓存；已缓存则同步回调。completion 在主线程。
    func prefetch(_ url: URL?, completion: ((UIImage) -> Void)? = nil) {
        guard let url else { return }
        let key = url.absoluteString
        if let img = images[key] { touch(key); completion?(img); return }
        guard !inflight.contains(key) else { return }
        inflight.insert(key)
        Task {
            let data = try? await URLSession.shared.data(from: url).0
            inflight.remove(key)
            guard let data, let img = UIImage(data: data) else { return }
            store(img, cost: data.count, key: key)
            completion?(img)
        }
    }
}

enum SourceOrigin: Hashable { case telecom, network }
enum SourceKind: Hashable { case gop, normal, direct }
struct Source: Identifiable, Hashable {
    var id: String { url.absoluteString }
    let label: String
    let url: URL
    var origin: SourceOrigin = .telecom
    var quality: Int = 1  // 8K5/4K4/FHD3/HD2/普通1/SD0
    var kind: SourceKind = .normal
    var qualityText: String {
        // 2.1.5重出: 无标记(1)=普通,不冒充SD; 只有明确标清(0)才显示SD
        switch quality { case 5: return "8K"; case 4: return "4K"; case 2, 3: return "HD"; case 0: return "SD"; default: return "普通" }
    }
    var shortLabel: String { (origin == .telecom ? "电信-" : "网络-") + qualityText }
}

struct Channel: Identifiable, Hashable {
    var id: String { name }
    let name: String
    let group: String
    let logo: String?
    var sources: [Source]
    // 2.0.2 服务端 playable 字段：1905 补节目单的台无回看权，角标只对真可回看台显示
    var playable: Bool = true
    var url: URL? { sources.first?.url }  // 2.2.0 安全访问，空源不崩溃
    // 当前节目截图（PVE 8085 抓帧，缓存120秒），失败回退台标
    // 截图按分钟桶更新：只保留最新一帧，旧桶由 URLCache 上限(16MB内存/32MB磁盘)自动淘汰
    func snapshotURL(bucket: Int) -> URL? {
        for src in sources {
            let a = src.url.absoluteString
            if let r = a.range(of: "/rtp/") {
                return URL(string: "http://192.168.6.2:8085/snap/rtp/" + String(a[r.upperBound...]) + "?t=\(bucket)")
            }
        }
        return nil
    }
}

struct ReplayItem: Identifiable, Hashable {
    var id: String { url.absoluteString }
    let channel: String
    let title: String
    let url: URL
    // 标题形如 "12-13 08:00-09:30 节目名" 或 "08:00-09:30 节目名"
    let start: Date?; let end: Date?; let program: String
    init(channel: String, title: String, url: URL) {
        self.channel = channel; self.title = title; self.url = url
        let p = Self.parse(title); start = p.0; end = p.1; program = p.2
    }
    var isLive: Bool { if let a=start, let b=end { return a<=Date() && Date()<b }; return false }
    var isPast: Bool { if let b=end { return b<=Date() }; return true }
    // 1.2.8 日期简写：今天只显时分；昨天/前天/明天用相对日；
    // 其余日期用 MM-dd。缩短时间列、消除与节目名重叠。
    var displayTime: String {
        guard let a = start, let b = end else { return "" }
        let g = Self.fmt2
        let cal = Calendar.current
        let day = cal.dateComponents([.day], from: cal.startOfDay(for: Date()),
                                     to: cal.startOfDay(for: a)).day ?? 0
        let range = "\(g.string(from: a))-\(g.string(from: b))"
        switch day {
        case 0: return range
        case -1: return "昨天 \(range)"
        case -2: return "前天 \(range)"
        case 1: return "明天 \(range)"
        default: return "\(Self.fmt3.string(from: a)) \(range)"
        }
    }
    static let fmt3: DateFormatter = { let f=DateFormatter(); f.dateFormat="MM-dd"; return f }()
    static let fmt1: DateFormatter = { let f=DateFormatter(); f.dateFormat="MM-dd HH:mm"; return f }()
    static let fmt2: DateFormatter = { let f=DateFormatter(); f.dateFormat="HH:mm"; return f }()
    static func parse(_ t: String) -> (Date?, Date?, String) {
        let cal = Calendar.current; let now = Date()
        var raw = t
        // 去掉标题开头的频道名，如 "CCTV-1HD 12-09 12:35-13:08 今日说法"
        let toks = raw.split(separator: " ").map(String.init)
        if toks.count > 3, !toks[0].contains(":"),
           toks[1].range(of: "^\\d{2}-\\d{2}$", options: .regularExpression) != nil {
            raw = toks.dropFirst().joined(separator: " ")
        }
        let parts = raw.split(separator: " ", maxSplits: 2).map(String.init)
        func hm(_ s: String, day: Date) -> Date? {
            let c = s.split(separator: ":").compactMap { Int($0) }
            guard c.count == 2 else { return nil }
            return cal.date(bySettingHour: c[0], minute: c[1], second: 0, of: day)
        }
        // MM-dd HH:mm-HH:mm 节目
        if parts.count == 3, parts[0].contains("-"), parts[1].contains("-") {
            let md = parts[0].split(separator: "-").compactMap { Int($0) }
            let se = parts[1].split(separator: "-").map(String.init)
            if md.count == 2, se.count == 2,
               var day = cal.date(from: DateComponents(year: cal.component(.year, from: now), month: md[0], day: md[1])) {
                if day > now.addingTimeInterval(86400) { day = cal.date(byAdding: .year, value: -1, to: day) ?? day }
                var end = hm(se[1], day: day)
                if let a = hm(se[0], day: day), let b = end, b < a { end = cal.date(byAdding: .day, value: 1, to: b) }
                return (hm(se[0], day: day), end, parts[2])
            }
        }
        // HH:mm-HH:mm 节目（按今天）
        if parts.count >= 2, parts[0].contains("-"), parts[0].contains(":") {
            let se = parts[0].split(separator: "-").map(String.init)
            if se.count == 2 { return (hm(se[0], day: now), hm(se[1], day: now), parts.dropFirst().joined(separator: " ")) }
        }
        return (nil, nil, t)
    }
}

@MainActor
final class ChannelStore: ObservableObject {
    @Published var channels: [Channel] = []
    @Published var replay: [ReplayItem] = []
    @Published var error: String?
    @Published var loading = true

    @Published var groups: [(String, [Channel])] = []
    private var replayIndex: [String: [ReplayItem]] = [:]
    private var programCache: [String: (cur: ReplayItem?, nxt: ReplayItem?)] = [:]
    func rebuildIndexes() {
        var order: [String] = []; var map: [String: [Channel]] = [:]
        for c in channels {
            if map[c.group] == nil { order.append(c.group) }
            map[c.group, default: []].append(c)
        }
        groups = order.map { ($0, map[$0]!) }
        replayIndex = Dictionary(grouping: replay) { Self.normalize($0.channel) }
            .mapValues { $0.sorted { ($0.start ?? .distantPast) < ($1.start ?? .distantPast) } }
        // 当前/下一节目只算一次，首页卡片渲染不再逐卡扫描回看表
        // 1.2.5 EPG 日期校验：过期数据（服务端停更）不再冒充"正在播放"。
        // 当前节目只认正在直播的；无直播信息时仅当最近一条是今天的才展示。
        let todayStart = Calendar.current.startOfDay(for: Date())
        programCache = Dictionary(channels.map { ch in
            let items = replayIndex[Self.normalize(ch.name)] ?? []
            let live = items.first(where: \.isLive)
            let recentPast = items.last(where: \.isPast)
            let cur = live ?? ((recentPast?.end ?? .distantPast) >= todayStart ? recentPast : nil)
            return (ch.name, (cur, items.first { ($0.start ?? .distantPast) > Date() }))
        }, uniquingKeysWith: { a, _ in a })
    }
    func replay(for channel: Channel) -> [ReplayItem] {
        replayIndex[Self.normalize(channel.name)] ?? []
    }
    static func normalize(_ s: String) -> String {
        s.replacingOccurrences(of: "-HD", with: "")
         .replacingOccurrences(of: "HD", with: "")
         .replacingOccurrences(of: "-", with: "")
         .replacingOccurrences(of: " ", with: "")
         .uppercased()
    }
    func sortedReplay(for channel: Channel) -> [ReplayItem] { replay(for: channel) }
    func currentProgram(for channel: Channel) -> ReplayItem? { programCache[channel.name]?.cur }
    func nextProgram(for channel: Channel) -> ReplayItem? { programCache[channel.name]?.nxt }

    func load() async {
        // 冷开机/唤醒后网络可能晚就绪：频道为空时自动重试（最多约 30 秒）
        for attempt in 0..<6 {
            await loadOnce()
            if !channels.isEmpty { return }
            if attempt < 5 { try? await Task.sleep(nanoseconds: 5_000_000_000) }
        }
    }
    func loadOnce() async {
        loading = true
        // 1.2.5 进入提速：先拉频道出界面/进上次频道，节目单大列表（5600+行）
        // 后台再拉，不再阻塞首屏约 2 秒。
        async let aptv = fetch("http://192.168.6.2:8080/aptv.m3u")
        async let multi = fetch("http://192.168.6.2:8080/iptv.m3u")
        // 1.2.7 恢复超高清：电信源无 CCTV8K，靠 1905 内网源补充。
        // 此前 tvOS 版从未融合 1905（安卓版手动填过），故 CCTV8超高清一直缺失。
        let netURL = UserDefaults.standard.string(forKey: "net1905URL")
            ?? "http://192.168.6.4:1905/interface.m3u"
        async let net = fetch(netURL)
        let (a, m, n) = await (aptv, multi, net)
        var chans = Self.parseChannels(a ?? "")
        // 2.0 频道归一化合并（移植 Nuvio IPTVChannelGrouping，中文规则+电信权重）：
        // iptv.m3u 变体按归一化 key 并入（CCTV-1/CCTV1HD 同 key，CCTV5+ 独立）。
        let variants = Dictionary(grouping: Self.parseChannels(m ?? "")) { ChannelGrouping.key($0.name) }
        for i in chans.indices {
            for v in variants[ChannelGrouping.key(chans[i].name)] ?? [] {
                for s in v.sources {
                    // 2.1.5重出: 同URL变体不丢弃,用变体清晰度升级已有源
                    // (aptv主条目无标记=普通,iptv.m3u同URL的HD变体须把主条目升为HD,
                    //  否则HD标签丢失、全标SD; GOP/直连随后继承升级后清晰度)
                    if let j = chans[i].sources.firstIndex(where: { $0.url == s.url }) {
                        chans[i].sources[j].quality = max(chans[i].sources[j].quality, s.quality)
                    } else {
                        chans[i].sources.append(Source(label: Self.qualityLabel(name: v.name, group: v.group), url: s.url, origin: .telecom, quality: s.quality))
                    }
                }
            }
            // 派生线路：GOP快切8086（上游8081转码，AAC+音量x3，画质音量与默认HD一致）/ 直连4022
            // GOP/直连继承最佳电信源清晰度：SD 派生不得排到电信 HD 前。
            let telecom8081 = chans[i].sources.enumerated()
                .filter { $0.element.origin == .telecom && $0.element.url.absoluteString.contains(":8081/") }
                .sorted { (-$0.element.quality, $0.offset) < (-$1.element.quality, $1.offset) }
            if let first = telecom8081.first?.element {
                let gop = first.url.absoluteString.replacingOccurrences(of: ":8081/", with: ":8086/")
                let direct = first.url.absoluteString.replacingOccurrences(of: ":8081/", with: ":4022/")
                if let u = URL(string: gop) {
                    chans[i].sources.append(Source(label: "GOP快切", url: u, origin: .telecom, quality: first.quality, kind: .gop))
                }
                if let u = URL(string: direct) {
                    chans[i].sources.append(Source(label: "直连原始", url: u, origin: .telecom, quality: first.quality, kind: .direct))
                }
            }
        }
        // 2.0 1905 归一化合并替代硬编码补台：同名台成真备源（标签 1905），
        // 电信源权重优先（本地组播稳、GOP 快切，primary 不被 1905 顶掉）；
        // 电信没有的台仅超高清/4K/8K 补入央视组，不整表融合防重复台。
        // 1905 不在线时静默跳过，电信台不受影响。
        var byKey: [String: Int] = [:]
        for (i, c) in chans.enumerated() { byKey[ChannelGrouping.key(c.name)] = i }
        for c in Self.parseChannels(n ?? "") {
            if let i = byKey[ChannelGrouping.key(c.name)] {
                for s in c.sources {
                    if let j = chans[i].sources.firstIndex(where: { $0.url == s.url }) {
                        chans[i].sources[j].quality = max(chans[i].sources[j].quality, s.quality)
                    } else {
                        chans[i].sources.append(Source(label: "1905-" + Self.qualityLabel(name: c.name, group: c.group), url: s.url, origin: .network, quality: s.quality))
                    }
                }
            } else if ChannelGrouping.quality(c.name) >= 4 && c.name.uppercased().contains("CCTV") {  // 2.0.6 仅CCTV超高清补入央视，湖南/浙江/LoveNature等不再混入
                byKey[ChannelGrouping.key(c.name)] = chans.count
                chans.append(Channel(name: c.name, group: "央视", logo: c.logo,
                                     sources: c.sources.map { Source(label: "1905-" + Self.qualityLabel(name: c.name, group: c.group), url: $0.url, origin: .network, quality: $0.quality) },
                                     playable: false))
            }
        }
        // 2.0.5 源优先级（用户原则，全频道）：机顶盒高清 > 机顶盒SD > 1905高清 > 一般源。
        // 稳定排序写死，不依赖各订阅合并顺序；GOP快切为机顶盒高清派生，仍默认。
        // 既定优先级：电信高清 > 电信普通 > 网络高清 > 网络普通；
        // 同清晰度内 GOP > 转码 > 直连，派生源继承原清晰度不越级。
        func rank(_ src: Source) -> Int {
            let origin = src.origin == .telecom ? 0 : 100
            let kind = src.kind == .gop ? 0 : (src.kind == .normal ? 1 : 2)
            return origin + (5 - src.quality) * 10 + kind
        }
        for i in chans.indices {
            var seenURLs = Set<String>()
            chans[i].sources = chans[i].sources.enumerated()
                .sorted { (rank($0.element), $0.offset) < (rank($1.element), $1.offset) }
                .map(\.element)
                .filter { seenURLs.insert($0.url.absoluteString).inserted }
        }
        channels = chans
        rebuildIndexes()
        loading = false
        if channels.isEmpty { error = "订阅加载失败，检查 PVE 8080 是否在线"; return }
        // 节目单后台加载，到了再刷新索引（不阻塞进入）
        if UserDefaults.standard.object(forKey: "autoEPG") as? Bool ?? true {
            await refreshGuide()
            startGuideClock()
        }
    }
    // 2.0 EPG 刷新退避（整搬 Nuvio IPTVGuideRefreshPolicy）：60s 时钟检查，
    // 成功断粮前 2h 刷新钳制 [30分钟,12小时]，失败退避 2/5/15/30/60 分钟。
    private var guidePolicy = GuideRefreshPolicy()
    private var guideClock: Task<Void, Never>?
    func refreshGuide() async {
        if let t = await fetch("http://192.168.6.2:8082/tvod/list") {
            replay = Self.parseReplay(t)
            rebuildIndexes()
            guidePolicy.succeeded(latestEnd: replayLatestDate)
        } else {
            guidePolicy.failed()
        }
    }
    func startGuideClock() {
        guard guideClock == nil else { return }
        guideClock = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 60_000_000_000)
                guard let self, self.guidePolicy.due else { continue }
                await self.refreshGuide()
            }
        }
    }
    // 节目单数据最新日期（服务端停更时供界面提示过期）
    var replayLatestDate: Date? { replay.compactMap(\.end).max() }
    var replayIsStale: Bool {
        guard let latest = replayLatestDate else { return false }
        return latest < Calendar.current.startOfDay(for: Date())
    }

    func fetch(_ s: String) async -> String? {
        guard let u = URL(string: s) else { return nil }
        var req = URLRequest(url: u); req.timeoutInterval = 10
        req.cachePolicy = .reloadIgnoringLocalCacheData  // 1.2.5 订阅/节目单永不吃本地缓存
        guard let (d, _) = try? await URLSession.shared.data(for: req) else { return nil }
        return String(decoding: d, as: UTF8.self)
    }

    // 2.2.0 统一清晰度评分：委托 tvQuality() 单一实现，ChannelGrouping.quality 共用
    static func qualityScore(name: String, group: String) -> Int {
        return tvQuality(for: name, group: group).rawValue
    }
    static func qualityLabel(name: String, group: String) -> String {
        return tvQuality(for: name, group: group).text
    }
    static func parseChannels(_ text: String) -> [Channel] {
        var result: [Channel] = []
        var name = "", group = "", logo: String?; var playable = true
        for raw in text.split(separator: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("#EXTINF") {
                group = attr(line, "group-title") ?? ""
                logo = attr(line, "tvg-logo")
                playable = !["0", "false", "no"].contains((attr(line, "playable") ?? "1").lowercased())
                name = line.split(separator: ",", maxSplits: 1).last.map(String.init) ?? ""
            } else if line.hasPrefix("http"), let url = URL(string: line), !name.isEmpty {
                let q = qualityScore(name: name, group: group)
                let label = qualityLabel(name: name, group: group)
                if let i = result.firstIndex(where: { $0.name == name && $0.group == group }) {
                    result[i].sources.append(Source(label: label, url: url, quality: q))
                } else {
                    result.append(Channel(name: name, group: group.isEmpty ? "其他" : group,
                                          logo: logo, sources: [Source(label: label, url: url, quality: q)], playable: playable))
                }
                name = ""  // 2.2.0 重置状态
            } else if !line.isEmpty && !line.hasPrefix("#") {
                // 2.2.0 非 # 开头且非 URL 的行重置状态，防脏数据残留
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
    // 2.2.0 台标图片缓存：已解码 UIImage 缓存，重复渲染（换台/重进面板）
    // 不再重复网络拉取，消除 AsyncImage placeholder 闪烁。
    // 2.2.1 台标缓存设上限：200张/32MB，防5600+频道解码图无限堆积
    static let logoCache: NSCache<NSString, UIImage> = {
        let c = NSCache<NSString, UIImage>()
        c.countLimit = 200
        c.totalCostLimit = 32 * 1024 * 1024
        return c
    }()
    static let palette: [[Color]] = [
        [Color(red: 0.20, green: 0.32, blue: 0.45), Color(red: 0.13, green: 0.22, blue: 0.32)],
        [Color(red: 0.38, green: 0.26, blue: 0.45), Color(red: 0.26, green: 0.17, blue: 0.32)],
        [Color(red: 0.48, green: 0.33, blue: 0.20), Color(red: 0.34, green: 0.22, blue: 0.13)],
        [Color(red: 0.16, green: 0.40, blue: 0.32), Color(red: 0.10, green: 0.28, blue: 0.22)],
        [Color(red: 0.25, green: 0.25, blue: 0.50), Color(red: 0.16, green: 0.16, blue: 0.36)],
        [Color(red: 0.42, green: 0.20, blue: 0.24), Color(red: 0.30, green: 0.13, blue: 0.16)],
    ]
    var body: some View {
        ZStack {
            // 2.0 台标兜底 6 色品牌色底按台名 hash 取色（借鉴 Nuvio），
            // 无台标的台也有辨识度；有台标时深底衬白标不糊。
            RoundedRectangle(cornerRadius: 12)
                .fill(LinearGradient(colors: Self.palette[name.unicodeScalars.reduce(0) { $0 + Int($1.value) } % Self.palette.count],
                                     startPoint: .top, endPoint: .bottom))
            RoundedRectangle(cornerRadius: 12)
                .strokeBorder(.white.opacity(0.28), lineWidth: 1.5)
            if let logo, let u = URL(string: logo) {
                if let cached = Self.logoCache.object(forKey: u.absoluteString as NSString) {
                    Image(uiImage: cached).resizable().scaledToFit().padding(8)
                } else {
                    AsyncImage(url: u) { img in
                        img.resizable().scaledToFit().padding(8)
                    } placeholder: {
                        Text(name).font(.system(size: 25, weight: .semibold)).foregroundStyle(.white).lineLimit(1).minimumScaleFactor(0.45).padding(.horizontal, 6)
                    }
                    .task {
                        if Self.logoCache.object(forKey: u.absoluteString as NSString) == nil,
                           let (data, _) = try? await URLSession.shared.data(from: u),
                           let ui = UIImage(data: data) {
                            Self.logoCache.setObject(ui, forKey: u.absoluteString as NSString, cost: data.count)
                        }
                    }
                }
            } else {
                Text(name).font(.system(size: 25, weight: .semibold)).foregroundStyle(.white).lineLimit(1).minimumScaleFactor(0.45).padding(.horizontal, 6)
            }
        }.frame(width: w, height: h)
    }
}


// 2.1.3 顶栏单条胶囊内单项（仿 APTV 照片）：图标+小字，深蓝灰字，
// 选中项内嵌稍深胶囊底，焦点加白描边；整条胶囊底在 ContentView 统一绘制。
struct TopBarItemStyle: ButtonStyle {
    let selected: Bool
    let focused: Bool
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(Color(red: 0.16, green: 0.22, blue: 0.32))
            .padding(.horizontal, 14).frame(height: 50)
            .background(selected ? Color(red: 0.62, green: 0.72, blue: 0.85).opacity(0.85) : Color.clear)
            .clipShape(Capsule())
            .overlay(Capsule().strokeBorder(focused ? Color.white : Color.clear, lineWidth: 3))
            .shadow(color: .black.opacity(focused ? 0.25 : 0), radius: 8, y: 3)
            .animation(TVTheme.focusAnim, value: focused)
    }
}

// 2.1.3 预览卡：无卡片底，未选中预览图黑边框，选中微放大+边框变窄变蓝
struct ChannelCardStyle: ButtonStyle {
    let focused: Bool
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.99 : (focused ? 1.035 : 1.0))
            .shadow(color: .black.opacity(focused ? 0.35 : 0.12), radius: focused ? 18 : 6, y: focused ? 10 : 4)
            .animation(.easeOut(duration: 0.16), value: focused)
            .zIndex(focused ? 1 : 0)
    }
}

// 分组精简两字：央视/卫视/安徽…（去电信TV-等前缀后取前两字）
func shortGroup(_ g: String) -> String {
    var t = g
    for p in ["电信TV-", "电信TV", "电信-", "电信"] where t.hasPrefix(p) { t = String(t.dropFirst(p.count)) }
    t = t.trimmingCharacters(in: .whitespaces)
    return t.count > 2 ? String(t.prefix(2)) : t
}

struct ContentView: View {
    @StateObject var store = ChannelStore()
    @State var playing: Channel?
    // 2.2.0 分组记忆：上次选中的分组持久化，重启回上次分组而非首页
    @AppStorage("lastGroup") var selectedGroup = ""
    @FocusState var focusedGroup: String?
    @AppStorage("lastChannel") var lastChannel = ""
    @State var pendingChannel = ""
    @State var didAutoOpen = false
    @State var snapBucket = Int(Date().timeIntervalSince1970 / 60)
    @StateObject var library = LibraryStore.shared
    @FocusState var focusedCard: String?
    // 2.1.2 APTV 式首页：顶部胶囊标签（最近播放/分组/收藏/配置/设置/搜索）
    @State var homePage = "channels"  // channels/config/settings/search
    @State var searchText = ""
    // 2.2.0 搜索防抖：5600+ 频道逐键 filter 会卡顿/闪烁，0.3s 防抖后再 filter
    @State var debouncedSearch = ""
    @State var searchDebounceTask: Task<Void, Never>?
    @AppStorage("showPreview") var showPreview = true
    @AppStorage("showGroupLabel") var showGroupLabel = true
    @AppStorage("showDelay") var showDelay = true
    @AppStorage("previewAnim") var previewAnim = true
    @AppStorage("appLogo") var appLogo = true
    @AppStorage("gridColumns") var gridColumns = 5
    @AppStorage("recordProgress") var recordProgress = true
    @State var toastText = ""  // 按键瞬时提示（收藏/取消收藏），不常驻占底部
    // 2.0.7 打开直达上次频道：冷启动有上次频道时只显启动页等频道表，
    // 不先闪首页预览墙再跳播放；手动进台/退出回首页后 didAutoOpen 置真，
    // 首页正常显示。频道不存在时 openLastChannel 清 lastChannel 回首页。
    var splashPending: Bool {
        playing == nil && !didAutoOpen && store.error == nil
            && (!lastChannel.isEmpty || !pendingChannel.isEmpty)
    }

    var body: some View {
        homeRoot
        .overlay(alignment: .bottom) {
            if !toastText.isEmpty {
                Text(toastText).font(.system(size: 25, weight: .semibold)).foregroundStyle(.white)
                    .padding(.horizontal, 28).padding(.vertical, 14)
                    .background(Color(red: 0.12, green: 0.16, blue: 0.25).opacity(0.9))
                    .clipShape(Capsule()).shadow(color: .black.opacity(0.3), radius: 14, y: 6)
                    .padding(.bottom, 36).transition(.opacity)
            }
        }
        .animation(.easeOut(duration: 0.2), value: toastText)
        .task { await initialLoad() }
        .task { await snapshotClock() }
        .onChange(of: store.channels.count) { _, n in if n > 0 { openPending(); openLastChannel() } }
        .onOpenURL { handleOpenURL($0) }
        .onPlayPauseCommand { toggleFocusedFavorite() }
        .fullScreenCover(item: $playing) { ch in
            PlayerView(store: store, channel: ch, onExit: { didAutoOpen = true; playing = nil },
                       onChannelChange: { lastChannel = $0.name; if recordProgress { library.recordRecent($0.name) } })
        }
    }
    func initialLoad() async {
        await store.load()
        let ver = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
        let lastVer = UserDefaults.standard.string(forKey: "topShelfVersion") ?? ""
        let last = UserDefaults.standard.double(forKey: "topShelfRefresh")
        if ver != lastVer || Date().timeIntervalSince1970 - last > 600 {
            UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: "topShelfRefresh")
            UserDefaults.standard.set(ver, forKey: "topShelfVersion")
            TVTopShelfContentProvider.topShelfContentDidChange()
        }
        openPending(); openLastChannel()
    }
    func snapshotClock() async {
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 60_000_000_000)
            if playing == nil { snapBucket = Int(Date().timeIntervalSince1970 / 60) }
        }
    }
    func handleOpenURL(_ url: URL) {
        pendingChannel = url.lastPathComponent.removingPercentEncoding ?? url.lastPathComponent
        openPending()
    }
    func toggleFocusedFavorite() {
        guard playing == nil, let n = focusedCard else { return }
        library.toggleFavorite(n)
        toastText = library.isFavorite(n) ? "★ 已收藏 \(n)" : "已取消收藏 \(n)"
        let shown = toastText
        Task {
            try? await Task.sleep(nanoseconds: 1_600_000_000)
            if toastText == shown { toastText = "" }
        }
    }

    // CI type-check 拆分:顶栏/卡片各自子视图,布局/焦点不变
    var topBar: some View {
                    ZStack(alignment: .center) {
                        HStack(spacing: 2) {
                            topItem("最近播放", icon: "clock.arrow.circlepath", label: "最近播放") {
                                homePage = "channels"; selectedGroup = "最近播放" }
                            topItem("快速", icon: "play.rectangle", label: "快速") {
                                homePage = "channels"; selectedGroup = "快速" }
                            ForEach(store.groups, id: \.0) { g, _ in
                                topItem(g, icon: "globe", label: shortGroup(g)) {
                                    homePage = "channels"; selectedGroup = g }
                            }
                            topItem("收藏", icon: "heart", label: "收藏") {
                                homePage = "channels"; selectedGroup = "收藏" }
                            topItem("settings", icon: "gearshape", label: "设置") { homePage = "settings" }
                            topItem("search", icon: "magnifyingglass", label: "") { homePage = "search" }
                        }
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .background(Color(red: 0.78, green: 0.85, blue: 0.93).opacity(0.9))
                        .clipShape(Capsule())
                        .shadow(color: .black.opacity(0.12), radius: 10, y: 4)
                        HStack { Spacer(minLength: 0)
                        TimelineView(.periodic(from: .now, by: 1)) { ctx in
                            VStack(spacing: 0) {
                                Text(ctx.date, format: .dateTime.hour(.twoDigits(amPM: .omitted)).minute().second())
                                    .font(.system(size: 33, weight: .medium).monospacedDigit())
                                    .foregroundStyle(Color(red: 0.16, green: 0.22, blue: 0.32)).lineLimit(1)
                                Text(ctx.date, format: .dateTime.month().day().weekday(.abbreviated))
                                    .font(.system(size: 18, weight: .medium))
                                    .foregroundStyle(Color(red: 0.16, green: 0.22, blue: 0.32).opacity(0.6)).lineLimit(1)
                            }
                            .padding(.horizontal, 22).padding(.vertical, 7)
                            .background(Color.white.opacity(0.45))
                            .clipShape(RoundedRectangle(cornerRadius: 18))
                        }
                        .fixedSize()
                        }.allowsHitTesting(false)
                    }.padding(.horizontal, 48).padding(.top, 28)
    }
    func channelCard(_ idx: Int, _ ch: Channel) -> some View {
                                Button { didAutoOpen = true; playing = ch; lastChannel = ch.name; if recordProgress { library.recordRecent(ch.name) } } label: {
                                    VStack(alignment: .leading, spacing: 4) {
                                        // 2.0.3 预览统一16:9等高：截图源图比例不一，
                                        // 用GeometryReader定框+scaledToFill裁切，禁止原图尺寸撑高卡片
                                        GeometryReader { geo in
                                            ZStack(alignment: .topLeading) {
                                                RoundedRectangle(cornerRadius: 14)
                                                    .fill(Color.black)
                                                if showPreview, let snap = ch.snapshotURL(bucket: snapBucket) {
                                                    AsyncImage(url: snap) { phase in
                                                        if let img = phase.image {
                                                            img.resizable().scaledToFill()
                                                                .frame(width: geo.size.width, height: geo.size.height)
                                                                .clipped()
                                                        } else {
                                                            LogoView(logo: ch.logo, name: ch.name, w: 210, h: 118)
                                                                .frame(width: geo.size.width, height: geo.size.height)
                                                        }
                                                    }
                                                } else {
                                                    LogoView(logo: ch.logo, name: ch.name, w: 210, h: 118)
                                                        .frame(width: geo.size.width, height: geo.size.height)
                                                }
                                                // 2.0.4 按示意图3：预览左下频道名、右下数字，半透明文字框
                                                VStack {
                                                    Spacer(minLength: 0)
                                                    HStack(alignment: .bottom, spacing: 8) {
                                                        Text(String(format: "%03d", idx + 1)).font(.callout.bold().monospacedDigit())
                                                            .lineLimit(1).truncationMode(.tail)
                                                            .padding(.horizontal, 10).padding(.vertical, 3)
                                                            .background(.black.opacity(0.55)).foregroundStyle(.white)
                                                            .clipShape(RoundedRectangle(cornerRadius: 8))
                                                            .frame(maxWidth: geo.size.width * 0.68, alignment: .leading)
                                                        Spacer(minLength: 0)
                                                        Text(showGroupLabel ? ch.name : "")
                                                            .font(.callout.weight(.semibold))
                                                            .padding(.horizontal, 10).padding(.vertical, 3)
                                                            .background(.black.opacity(0.55)).foregroundStyle(.white)
                                                            .clipShape(RoundedRectangle(cornerRadius: 8))
                                                    }
                                                }.padding(12)
                                            }
                                            .frame(width: geo.size.width, height: geo.size.height)
                                            .clipShape(RoundedRectangle(cornerRadius: 14))
                                            .overlay(RoundedRectangle(cornerRadius: 14)
                                                .strokeBorder(focusedCard == ch.name
                                                    ? Color(red: 0.25, green: 0.55, blue: 0.95) : Color.black,
                                                    lineWidth: focusedCard == ch.name ? 3 : 7))
                                                                                }.frame(maxWidth: .infinity).aspectRatio(16/9, contentMode: .fit)
                                        // 2.1.3 确认稿：频道名在预览右下，节目名上移一行
                                        HStack(spacing: 8) {
                                            if library.isFavorite(ch.name) {
                                                Image(systemName: "star.fill").font(.system(size: 18)).foregroundStyle(.orange)
                                            }
                                            Text(store.currentProgram(for: ch)?.program ?? "暂无节目信息")
                                                .font(.system(size: 21, weight: .regular))
                                                .foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27).opacity(0.68))
                                                .lineLimit(1).truncationMode(.tail)
                                            Spacer(minLength: 6)
                                            if let p = store.currentProgram(for: ch), !p.timeRange.isEmpty {
                                                Text(p.timeRange).font(.system(size: 19).monospacedDigit())
                                                    .foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27).opacity(0.5))
                                                    .lineLimit(1).fixedSize()
                                            }
                                        }.padding(.horizontal, 4).frame(height: 28)
                                        ProgressBar(value: store.currentProgram(for: ch)?.progress ?? 0, height: 3)
                                            .padding(.horizontal, 4)
                                            .opacity(showDelay && store.currentProgram(for: ch)?.progress != nil ? 1 : 0)
                                    }
                                }.buttonStyle(ChannelCardStyle(focused: focusedCard == ch.name))
                                .focused($focusedCard, equals: ch.name)
    }
    // 冷启动/被系统回收后重开：自动进上次频道直播（v7 只写 lastChannel 从不读）
    func openLastChannel() {
        // 自动恢复开（争议项保留）带校验：频道须存在且有可用源，坏状态清掉回首页防闪退循环
        guard !didAutoOpen, playing == nil, pendingChannel.isEmpty, !lastChannel.isEmpty else { return }
        guard let ch = store.channels.first(where: { $0.name == lastChannel }), !ch.sources.isEmpty else {
            lastChannel = ""; return
        }
        didAutoOpen = true
        playing = ch
    }
    func openPending() {
        guard !pendingChannel.isEmpty,
              let ch = store.channels.first(where: { $0.name == pendingChannel }) else { return }
        playing = ch; lastChannel = ch.name; pendingChannel = ""
    }
    @ViewBuilder func topItem(_ id: String, icon: String, label: String, action: @escaping () -> Void) -> some View {
        let selected = (id == "config" || id == "settings" || id == "search")
            ? homePage == id
            : (homePage == "channels" && (selectedGroup.isEmpty ? store.groups.first?.0 : selectedGroup) == id)
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: icon).font(.system(size: 22, weight: .medium))
                if !label.isEmpty {
                    Text(label).font(.system(size: 24, weight: .semibold)).lineLimit(1).fixedSize()
                }
            }
        }
        .buttonStyle(TopBarItemStyle(selected: selected, focused: focusedGroup == id))
        .focused($focusedGroup, equals: id)
    }
    var homeRoot: some View {
        ZStack {
            // 2.1.3 浅蓝背景（仿 APTV 照片），干净无截图模糊层
            LinearGradient(colors: [Color(red: 0.86, green: 0.91, blue: 0.98),
                                    Color(red: 0.74, green: 0.83, blue: 0.94)],
                           startPoint: .top, endPoint: .bottom).ignoresSafeArea()
            if store.loading || splashPending {
                VStack(spacing: 30) {
                    Text("电信TV").font(.system(size: 90, weight: .black)).foregroundStyle(Color(red:0.16,green:0.22,blue:0.32))
                    ProgressView().scaleEffect(1.6)
                    Text("加载频道…").font(.title3.weight(.medium)).foregroundStyle(Color(red:0.16,green:0.22,blue:0.32).opacity(0.62))
                }
            } else if let e = store.error, store.channels.isEmpty {
                VStack(spacing: 24) {
                    Text(e).font(.title2).foregroundStyle(Color(red:0.16,green:0.22,blue:0.32))
                    Button("重试") { Task { await store.load() } }
                }
            } else {
                VStack(spacing: 10) {
                    // 2.1.3 顶栏：单条胶囊（图标+两字分组）+ 右上时钟（仿 APTV 照片）
                    topBar
                    if homePage == "settings" {
                        SettingsView(store: store)
                    } else if homePage == "config" {
                        SettingsView(store: store)  // 2.1.3 配置融入设置
                    } else if homePage == "search" {
                        searchView
                    } else if selectedGroup == "收藏" && library.favorites.isEmpty {
                        VStack(spacing: 20) {
                            Spacer()
                            Image(systemName: "star").font(.system(size: 80)).foregroundStyle(Color(red:0.16,green:0.22,blue:0.32).opacity(0.5))
                            Text("未收藏任何频道").font(.title2.bold()).foregroundStyle(Color(red:0.16,green:0.22,blue:0.32))
                            Text("聚焦频道卡按播放/暂停键收藏").font(.title3).foregroundStyle(Color(red:0.16,green:0.22,blue:0.32).opacity(0.6))
                            Spacer()
                        }
                    } else {
                    // 预览卡片墙（5 列等比例缩小，上下 3 整行+第 4 行露头，仿 APTV）
                    channelGrid

                    }
                }
            }
        }
    }
    // CI type-check 拆分:网格/搜索行子视图,行为不变
    func searchRow(_ ch: Channel) -> some View {
                        Button { didAutoOpen = true; playing = ch; lastChannel = ch.name
                                 if recordProgress { library.recordRecent(ch.name) } } label: {
                            HStack(spacing: 16) {
                                LogoView(logo: ch.logo, name: ch.name, w: 84, h: 48)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(ch.name).font(.title3.bold()).foregroundStyle(Color(red:0.13,green:0.18,blue:0.27))
                                    Text(store.currentProgram(for: ch)?.program ?? ch.group)
                                        .font(.callout).foregroundStyle(Color(red:0.13,green:0.18,blue:0.27).opacity(0.65)).lineLimit(1)
                                }
                                Spacer()
                                Text(shortGroup(ch.group)).font(.callout).foregroundStyle(Color(red:0.13,green:0.18,blue:0.27).opacity(0.55))
                            }.padding(.horizontal, 24).frame(height: 84)
                            .background(Color.white.opacity(0.5))
                            .clipShape(RoundedRectangle(cornerRadius: 16))
                        }.buttonStyle(RowButtonStyle())
    }

    var channelGrid: some View {
                    ScrollView {
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 32), count: min(6, max(3, gridColumns))), spacing: 20) {
                            ForEach(Array(currentChannels.enumerated()), id: \.element.id) { idx, ch in
                                channelCard(idx, ch)
                            }
                        }.padding(.horizontal, 64).padding(.vertical, 12)
                    }
    }
    var searchView: some View {
        VStack(alignment: .leading, spacing: 20) {
            TextField("搜索频道或节目", text: $searchText)
                .font(.title2).padding(.horizontal, 40)
                .onChange(of: searchText) { _, _ in
                    // 2.2.0 搜索防抖：0.3s 后才 filter，避免逐键全量扫描卡顿/闪烁
                    searchDebounceTask?.cancel()
                    searchDebounceTask = Task {
                        try? await Task.sleep(nanoseconds: 300_000_000)
                        if !Task.isCancelled { debouncedSearch = searchText }
                    }
                }
            ScrollView {
                LazyVStack(spacing: 10) {
                    ForEach(searchResults) { ch in
                        searchRow(ch)
                    }
                }.padding(.horizontal, 40).padding(.bottom, 40)
            }
        }.padding(.top, 10)
    }
    // 2.2.0 P2：搜索结果提取为计算属性，基于防抖后的文本 filter，
    // 避免 body 内每次重绘都全量扫描 5600+ 频道。
    var searchResults: [Channel] {
        guard !debouncedSearch.isEmpty else { return store.channels }
        return store.channels.filter {
            $0.name.contains(debouncedSearch)
            || (store.currentProgram(for: $0)?.program.contains(debouncedSearch) ?? false)
        }
    }
    var currentChannels: [Channel] {
        if selectedGroup == "收藏" {
            return library.favorites.compactMap { n in store.channels.first { $0.name == n } }
        }
        if selectedGroup == "快速" { return store.channels }
        if selectedGroup == "最近播放" || selectedGroup == "最近" {
            return library.recents.compactMap { n in store.channels.first { $0.name == n } }
        }
        let g = selectedGroup.isEmpty ? store.groups.first?.0 : selectedGroup
        return store.groups.first(where: { $0.0 == g })?.1 ?? store.channels
    }
}
