import SwiftUI
import UIKit
import VLCKitSPM
// 2.1.4 build50

// MARK: - 主题（tvOS HIG + Liquid Glass）
// tvOS 默认字号 29pt、最小 23pt；SF Pro 系统字体，字重只用 medium/semibold/bold。
// 字色：primary 纯白 / secondary 白 0.82 / tertiary 白 0.72（深色材质上保证对比度），
// 墨绿为唯一强调色，直播标记用低调灰绿不用大红。材质统一 ultraThinMaterial + 黑色压暗层
// （clear 玻璃压亮画面时 HIG 建议约 35% 压暗；节目单按用户要求保持 90% 透明）。
enum TVTheme {
    static let accent = Color(red: 0.08, green: 0.34, blue: 0.26)
    static let accentBright = Color(red: 0.25, green: 0.78, blue: 0.58)
    static let primary = Color.white
    static let secondary = Color.white.opacity(0.82)
    static let tertiary = Color.white.opacity(0.72)
    static let live = Color(red: 0.32, green: 0.42, blue: 0.40)  // v24 低调灰绿，弃鲜艳大红（GOP快切胶囊/直播标记）
    // 2.0 令牌层（思路借鉴 NuvioTVOS）：全 App 一套深色底/圆角/动效，
    // 消除浅色墙+深色面板+OSD 三套视觉语言并存。
    static let bg = Color(red: 0.07, green: 0.08, blue: 0.10)
    static let bgDeep = Color(red: 0.04, green: 0.05, blue: 0.07)
    static let cardBG = Color.white.opacity(0.07)
    static let rowBGFlat = Color.white.opacity(0.07)       // 玻璃分级：行卡平填防叠玻璃
    static let rowBGFlat2 = Color.white.opacity(0.18)
    enum Radius { static let panel: CGFloat = 32; static let hud: CGFloat = 24
                  static let card: CGFloat = 16; static let row: CGFloat = 14 }
    static let focusAnim = Animation.easeOut(duration: 0.14)
}

final class VLCView: UIView {
    // v18 单播放器验证：只保留一个 VLCMediaPlayer 和一个 drawable。
    // v17 去 GOP 后切台仍闪退，隔离双播放器并发 stop/media/play、旧台延迟释放、
    // standby 首帧切换等变量；代价是切台会短暂黑屏/连接卡，先保稳定。
    // 2.1.0 C 整组替换（小盒全量）：每次切台 stop 后新建 player+drawable，
    // 播放前绑定，旧 vout/place 随旧 player 一起销毁，不再跨台残留递缩。
    // drawable 只在 stop 状态下、play 之前更换（2.0.7 是播放中途换才黑屏）。
    private var singlePlayer = VLCMediaPlayer()
    private var previousPlayer: VLCMediaPlayer?
    private var videoView = UIView()
    private var lastAspectKey = ""
    private(set) var targetURL: URL?
    private var switchTimer: Timer?
    private var watchdogTimer: Timer?
    private var stallNotified = false
    private var isPausedByUser = false
    private var playGeneration = 0
    private var pendingWork: DispatchWorkItem?
    var player: VLCMediaPlayer { singlePlayer }
    // 2.1.0 首帧防假阳性（小盒 S1）：不再直接读 videoSize（可能是上一台残留），
    // 只认当前 generation 经 switch timer 多次采样确认后置位的标记。
    private var firstFrameGen = -1
    var hasFirstFrame: Bool { firstFrameGen == playGeneration && playGeneration > 0 }
    var onFirstFrame: ((URL) -> Void)?
    // 2.0 display criteria 去重（借鉴 Nuvio）：同格式换台不重写 criteria，
    // 减少 HDMI 重新协商黑闪；仅分辨率档变化时才更新。
    private var lastCriteriaKey = ""
    func applyCriteriaIfChanged(width: Int, height: Int) {
        guard width > 0, height > 0 else { return }
        let key = height >= 2160 ? "4k" : (height >= 720 ? "hd" : "sd")
        guard key != lastCriteriaKey else { return }
        lastCriteriaKey = key
        // 注：不实际写 preferredDisplayCriteria——电信台同为 1080i50 SDR，
        // 系统默认模式已匹配，强写反而触发 HDMI 重新协商黑闪；
        // 去重守卫保证同格式换台零 criteria 写入（借鉴 Nuvio 策略）。
    }
    var onStalled: ((URL) -> Void)?
    // 2.2.1 音量记忆修复：期望音量存 VLCView，每次 play() 新建 player 后
    // 立即应用到新 player（旧写法设在旧 player 上，切台即失效）。
    var desiredVolume: Int = 100
    func applyDesiredVolume() {
        singlePlayer.audio.volume = Int32(desiredVolume)
        singlePlayer.audio.mute = desiredVolume == 0
    }
    var enhanceQuality = false
    var enhanceFrame = false
    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        videoView.backgroundColor = .black
        videoView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        videoView.contentMode = .scaleAspectFit
        addSubview(videoView)
        singlePlayer.drawable = videoView
        resetVideoGeometry()
    }
    // 2.0.8 紧急修复（2.0.7 回归）：2.0.7 在首帧后、播放中途换新 drawable
    // 强制 vout 重建，VLCKit tvOS 播放中换 drawable 不重新挂载视频输出，
    // 新 view 永远黑屏、音频照常（CCTV11 切台全黑有声实测）。
    // 铁律：drawable 一生只绑一次，永不中途更换（v18 单 drawable 稳定性）。
    // 几何只走参数：每次换台清旧台 aspect/crop、scaleFactor=0（fit），
    // 首帧后再按用户画面比例模式重申一遍（vout 创建时可能重置参数），
    // 全程不碰 drawable，黑屏与小画面两个问题都不再触发。
    // 720×576 标清源（如 CCTV11）原始比例即 4:3 左右黑边，非源故障；
    // 想要全屏用下面画面比例模式（拉伸/裁剪/16:9）。
    var aspectMode: AspectMode = .original
    // 2.0.9 D1 去重三连写（小盒审核）：aspect/crop/scaleFactor 三连写每次都
    // 触发 vout place 重算，2.0.8 在 init/play/首帧/onAppear 反复写同一组值，
    // 把已缩小矩形固化递缩。去重：同模式只写一次；仅模式变化或 stop 重建
    // vout 后（lastApplied=nil）才重写。首帧/onAppear 调用自动变 no-op。
    private var lastAppliedAspectMode: AspectMode?
    // 2.0.9 B DAR 变化 stop 重建：按 URL 学习 DAR 档（720x576 编码比1.25
    // vs 1920x1080 比1.78，阈值1.5），同档无 stop 快切保 GOP 速度，
    // 异档 stop 销毁旧 vout 再播，新 place 按全窗口算，不再递缩。
    private var lastDARBucket: String?
    private var darCache: [String: String] = [:]
    private var darRebuiltGen: Int?
    private func darBucket(width: CGFloat, height: CGFloat) -> String? {
        guard width > 0, height > 0 else { return nil }
        return (width / height) < 1.5 ? "sd43" : "hd169"
    }
    func resetVideoGeometry() { applyAspectMode() }
    func applyAspectMode() {
        guard lastAppliedAspectMode != aspectMode else { videoView.frame = bounds; return }
        lastAppliedAspectMode = aspectMode
        switch aspectMode {
        case .original:  // 原始比例，4:3 标清留左右黑边，不变形不裁切
            singlePlayer.videoAspectRatio = nil
            singlePlayer.setCropRatioWithNumerator(0, denominator: 0)
        case .stretch:   // 拉伸全屏：强制铺满屏幕比例，画面变形但无黑边
            singlePlayer.setCropRatioWithNumerator(0, denominator: 0)
            singlePlayer.videoAspectRatio = "16:9"
        case .cropFill:  // 裁剪填充：按 16:9 裁掉上下（4:3 源）后铺满，不变形
            singlePlayer.videoAspectRatio = nil
            singlePlayer.setCropRatioWithNumerator(16, denominator: 9)
        case .force169:  // 16:9：强制显示宽高比 16:9（变形同拉伸，专治变形像素误判）
            singlePlayer.setCropRatioWithNumerator(0, denominator: 0)
            singlePlayer.videoAspectRatio = "16:9"
        }
        singlePlayer.scaleFactor = 0  // fit to window
        videoView.frame = bounds
    }
    // 首帧回调：只重申几何参数 + 布局，绝不换 drawable（2.0.7 黑屏根因）。
    // 首帧：学 DAR 档入缓存；若目标档事先未知且与上一台异档、且本代未重建，
    // 立即 stop 重播一次重建 vout（返回 true，调用方重挂 switch timer）。
    // 已知异档在 play() 已 stop 重建，这里不再重复。几何写走去重 no-op。
    func rebindDrawableIfAspectChanged(width: CGFloat, height: CGFloat, url: URL, gen: Int) -> Bool {
        // 2.1.0：每次 play 已整组重建，此处只学习 DAR 档入缓存，不再 stop 重播。
        guard let bucket = darBucket(width: width, height: height) else { return false }
        lastAspectKey = "\(Int(width))x\(Int(height))"
        darCache[url.absoluteString] = bucket
        lastDARBucket = bucket
        forceGeometryReassert(gen: gen)
        return false
    }
    // 2.1.1 VLCKit 几何优化（2.1.0 实测：递缩不再累积扩散，只剩 CCTV11
    // 上下相邻台缩一档、再切一台恢复）：异 DAR 切台那一瞬新 vout 的 place
    // 仍按旧矩形算了一次。首帧确认后强制按全屏 bounds 重申几何——
    // 校正 drawable 及其 vout 子视图 frame 到全屏、清去重标记重写
    // aspect/crop/scaleFactor 触发 place 按全窗口重算；0.3s/0.8s 再各
    // 重申一次覆盖 vout 迟到创建。generation 守卫防旧台回调误伤新台，
    // 全程不换 drawable、不 stop，不影响 GOP 快切首帧速度。
    func forceGeometryReassert(gen: Int) {
        guard gen == playGeneration else { return }
        let full = bounds.width > 0 ? bounds : (window?.bounds ?? UIScreen.main.bounds)
        frame = full
        videoView.frame = full
        videoView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        for sub in videoView.subviews {
            sub.frame = videoView.bounds
            sub.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            sub.contentMode = .scaleAspectFit
        }
        lastAppliedAspectMode = nil
        applyAspectMode()
        videoView.frame = full
        setNeedsLayout(); layoutIfNeeded()
        for delay in [0.3, 0.8] {
            DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
                guard let self, gen == self.playGeneration else { return }
                let f = self.bounds.width > 0 ? self.bounds : full
                self.videoView.frame = f
                for sub in self.videoView.subviews {
                    sub.frame = self.videoView.bounds
                    sub.autoresizingMask = [.flexibleWidth, .flexibleHeight]
                }
                self.lastAppliedAspectMode = nil
                self.applyAspectMode()
                self.videoView.frame = f
                self.setNeedsLayout(); self.layoutIfNeeded()
            }
        }
    }
    required init?(coder: NSCoder) { fatalError() }
    override func layoutSubviews() {
        super.layoutSubviews(); videoView.frame = bounds
        // 2.1.1：vout 子视图若被 VLCKit 按旧 place 摆小，布局时拉回全屏
        for sub in videoView.subviews where sub.frame != videoView.bounds {
            sub.frame = videoView.bounds
            sub.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        }
    }
    private func media(_ url: URL) -> VLCMedia? {
        guard let m = VLCMedia(url: url) else { return nil }
        var opts: [String: Any] = ["network-caching": 250, "live-caching": 250, "file-caching": 250,
                      "avcodec-hw": "videotoolbox", "skip-frames": 1,
                      "clock-jitter": 0, "clock-synchro": 0,
                      "deinterlace": enhanceFrame ? 1 : 0,
                      "deinterlace-mode": "yadif"]
        if UserDefaults.standard.string(forKey: "subtitleMode") == "off" { opts["no-spu"] = 1 }
        if enhanceQuality {
            opts["video-filter"] = "adjust"
            opts["adjust-contrast"] = "1.08"
            opts["adjust-brightness"] = "1.02"
            opts["adjust-saturation"] = "1.10"
            opts["adjust-gamma"] = "0.95"
        }
        m.addOptions(opts)
        return m
    }
    func play(_ url: URL) {
        if targetURL == url && pendingWork == nil { return }
        targetURL = url
        playGeneration += 1
        let gen = playGeneration
        stallNotified = false
        isPausedByUser = false
        // 2.0 连按选择先行（移植 Nuvio zap 逻辑）：去掉防抖等待，每按一次
        // 立即步进、取消上一 tune、只认最后一次（generation 守卫）。
        pendingWork?.cancel(); pendingWork = nil
        switchTimer?.invalidate(); switchTimer = nil
        watchdogTimer?.invalidate(); watchdogTimer = nil
        // 2.1.0 A+C 全量（2.0.9 的 D1+B 实测仍缩，用户令全量改）：
        // 每次切台先 stop（A 保底），再整组换新 player+drawable（C），
        // 旧 vout/place 彻底销毁，新 place 按全窗口算。截图遮黑盖黑闪。
        // 旧 player 保留引用到新首帧确认后释放，防 dealloc 时序闪退。
        singlePlayer.stop()
        previousPlayer = singlePlayer
        let newView = UIView()
        newView.backgroundColor = .black
        newView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        newView.contentMode = .scaleAspectFit
        newView.frame = bounds
        videoView.removeFromSuperview()
        videoView = newView
        addSubview(videoView)
        singlePlayer = VLCMediaPlayer()
        singlePlayer.drawable = videoView
        darRebuiltGen = gen
        lastAppliedAspectMode = nil
        resetVideoGeometry()
        videoView.frame = bounds
        singlePlayer.media = media(url)
        applyDesiredVolume()  // 2.2.1 新 player 创建后应用记忆音量（含首次进入）
        singlePlayer.play()
        startSwitchTimer(url, gen: gen)
    }
    private func startSwitchTimer(_ url: URL, gen: Int, minWait: Double = 0) {
        var waited = 0.0
        var errorWaited = 0.0
        var firstFrameHits = 0
        switchTimer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] t in
            guard let self, self.targetURL == url, self.playGeneration == gen else { t.invalidate(); return }
            waited += 0.05
            let pl = self.singlePlayer
            // S1：至少等 0.35s（新 player 冷启，videoSize 不可能是上一台残留）
            // 且连续 3 次采样 isPlaying+有尺寸，才认首帧。
            if waited >= 0.35 && pl.isPlaying && pl.videoSize.width > 0 { firstFrameHits += 1 } else { firstFrameHits = 0 }
            if firstFrameHits >= 3 && waited >= minWait {
                t.invalidate(); self.switchTimer = nil
                if self.rebindDrawableIfAspectChanged(width: pl.videoSize.width, height: pl.videoSize.height, url: url, gen: gen) {
                    // DAR 异档已 stop 重播：重挂 timer 等新首帧（0.3s 防旧 videoSize 误判）
                    self.startSwitchTimer(url, gen: gen, minWait: 0.3)
                    return
                }
                self.firstFrameGen = gen
                self.previousPlayer = nil
                self.applyCriteriaIfChanged(width: Int(pl.videoSize.width), height: Int(pl.videoSize.height))
                self.onFirstFrame?(url)
                self.startWatchdog(url, gen: gen)
                return
            }
            if pl.state == .error || pl.state == .stopped { errorWaited += 0.05 } else { errorWaited = 0 }
            let connectTimeout = url.absoluteString.contains(":8086/") ? 1.8 : 2.8  // 2.1.4 实测:黟县8086 503/5s、8081 502/6s,CCTV1首字节0.85s
            if (waited > connectTimeout || errorWaited > 0.6) && !self.stallNotified {
                self.stallNotified = true
                t.invalidate(); self.switchTimer = nil
                self.onStalled?(url)
            }
        }
    }
    private func startWatchdog(_ url: URL, gen: Int) {
        watchdogTimer?.invalidate()
        var badWaited = 0.0
        watchdogTimer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] t in
            guard let self, self.targetURL == url, self.playGeneration == gen else { t.invalidate(); return }
            let pl = self.singlePlayer
            if self.isPausedByUser || pl.state == .paused { t.invalidate(); return }
            if pl.isPlaying && pl.videoSize.width > 0 { badWaited = 0; return }  // watchdog 看原始活性
            badWaited += 0.5
            if badWaited > 6.0 && !self.stallNotified {
                self.stallNotified = true
                t.invalidate(); self.watchdogTimer = nil
                self.onStalled?(url)
            }
        }
    }
    // v23 相邻预热（成熟 IPTV 做法）：只预热服务端 GOP 缓存，收到响应头即取消，
    // 不解码、不占播放器；单飞取消上一批，防快速切台连接堆积（v11 教训）。
    private var preloadTasks: [URLSessionDataTask] = []
    func preload(_ urls: [URL]) {
        preloadTasks.forEach { $0.cancel() }; preloadTasks = []
        for u in urls.prefix(2) {
            var req = URLRequest(url: u); req.timeoutInterval = 3
            req.setValue("bytes=0-131071", forHTTPHeaderField: "Range")
            let t = URLSession.shared.dataTask(with: req) { _, _, _ in }
            preloadTasks.append(t); t.resume()
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { t.cancel() }
        }
    }
    func forceReplay(_ url: URL) {
        targetURL = nil
        play(url)
    }
    func stop() {
        playGeneration += 1
        pendingWork?.cancel(); pendingWork = nil
        switchTimer?.invalidate(); switchTimer = nil
        watchdogTimer?.invalidate(); watchdogTimer = nil
        targetURL = nil; isPausedByUser = false
        lastDARBucket = nil; lastAppliedAspectMode = nil
        singlePlayer.stop()
    }
    func setPaused(_ paused: Bool) {
        isPausedByUser = paused
        if paused {
            watchdogTimer?.invalidate(); watchdogTimer = nil
            singlePlayer.pause()
        } else {
            singlePlayer.play()
            if let url = targetURL { stallNotified = false; startWatchdog(url, gen: playGeneration) }
        }
    }
    func togglePause() { setPaused(!isPausedByUser) }
    func seek(_ seconds: Double) {
        if seconds >= 0 { singlePlayer.jumpForward(seconds) } else { singlePlayer.jumpBackward(-seconds) }
    }
}

struct VLCPlayerView: UIViewRepresentable {
    let url: URL
    let viewRef: VLCView
    func makeUIView(context: Context) -> VLCView { viewRef.play(url); return viewRef }
    func updateUIView(_ v: VLCView, context: Context) {
        if v.targetURL != url { v.play(url) }
    }
    static func dismantleUIView(_ v: VLCView, coordinator: ()) { v.stop() }
}

enum Panel { case none, guide, sources, info }

// 2.0.8 画面比例（用户令）：标清 4:3 源默认原始黑边，可选拉伸/裁剪/16:9。
// 选择持久化（AppStorage aspectMode），切换即时生效不重播、不换 drawable。
enum AspectMode: String, CaseIterable {
    case original, stretch, cropFill, force169
    var label: String {
        switch self {
        case .original: return "原始"
        case .stretch: return "拉伸全屏"
        case .cropFill: return "裁剪填充"
        case .force169: return "16:9"
        }
    }
}

// 2.0.1 行按钮：弃系统 .card（聚焦放大+自带内边距，实测与标题/相邻行重叠、
// 底部行被切）。不放大，聚焦靠 rowGlass 白底区分，尺寸完全由行内容决定。
struct RowButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.99 : 1.0)
    }
}

struct PlayerView: View {
    @ObservedObject var store: ChannelStore
    @State var channel: Channel
    let onExit: () -> Void
    var onChannelChange: (Channel) -> Void = { _ in }
    @State var sourceIndex = 0
    @State var panel: Panel = .none
    @State var showOSD = true
    @State var osdPinned = false
    @State var osdGeneration = 0
    @State var replayItem: ReplayItem?
    @State var paused = false
    @State var stats = ""
    @State var seekHint = ""
    @State var guideGroup: String?
    @State var guideChannel: Channel?
    @State var connecting = true
    @State var stallCount = 0
    @State var lastFrameImage: UIImage?  // 2.1.5 已解码垫底图,同步上屏永不回退纯黑
    @ObservedObject var frameCache = FrameImageCache.shared
    @State var bufferingStreak = 0
    @State var stallRetryTask: Task<Void, Never>?
    @State var seekHintTask: Task<Void, Never>?
    @State var osdHideTask: Task<Void, Never>?
    @State var connectingSince = Date()
    @State var connectingTick = 0
    @State var sameSourceRetried = false
    // 2.2.0 全部源失败标记：超限后不再只闪一行 stats（5s 后消失留黑屏），
    // 改为常驻失败卡 + 重试入口，与备用源接管/退避重试衔接。
    @State var allSourcesFailed = false
    @StateObject var failover = SourceFailoverCoordinator()
    @StateObject var vlcHolder = VLCHolder()
    @AppStorage("enhanceQualityV2") var enhanceQuality = false  // 2.1.0 S2：adjust 默认关（破坏 VideoToolbox 零拷贝），换 key 使旧默认开失效，用户可手动开
    @AppStorage("enhanceFrame") var enhanceFrame = true
    @AppStorage("aspectMode") var aspectModeRaw = AspectMode.original.rawValue
    @AppStorage("showInfoCard") var showInfoCard = true
    @AppStorage("blackOnZap") var blackOnZap = false
    @AppStorage("showSourceAddress") var showSourceAddress = false
    @AppStorage("showQualityBadge") var showQualityBadge = true  // 2.2.0 清晰度徽标开关
    @AppStorage("autoNextChannel") var autoNextChannel = false
    @AppStorage("subtitleMode") var subtitleMode = "auto"
    var aspectMode: AspectMode { AspectMode(rawValue: aspectModeRaw) ?? .original }
    @FocusState var focus: String?
    @Environment(\.scenePhase) var scenePhase

    final class VLCHolder: ObservableObject { let view = VLCView() }

    var currentURL: URL {
        if let r = replayItem { return r.url }
        guard !channel.sources.isEmpty else { return URL(string: "http://localhost") ?? URL(string: "about:blank")! }
        return channel.sources[min(sourceIndex, channel.sources.count - 1)].url
    }
    var sourceLabel: String {
        if replayItem != nil { return "回看" }
        guard !channel.sources.isEmpty else { return "无源" }  // 2.2.1 空源防护
        return channel.sources[min(sourceIndex, channel.sources.count - 1)].label
    }
    var guideCh: Channel { guideChannel ?? channel }
    // 垫底图：优先当前台已缓存截图（本分钟/上一分钟桶），否则保留上一台画面
    var padImage: UIImage? {
        let bucket = Int(Date().timeIntervalSince1970 / 60)
        return frameCache.image(for: channel.snapshotURL(bucket: bucket))
            ?? frameCache.image(for: channel.snapshotURL(bucket: bucket - 1))
            ?? lastFrameImage
    }
    // 预取某台截图入内存缓存；到图且仍在该台时更新垫底图
    func refreshPadImage(for ch: Channel) {
        let bucket = Int(Date().timeIntervalSince1970 / 60)
        if let img = frameCache.image(for: ch.snapshotURL(bucket: bucket))
            ?? frameCache.image(for: ch.snapshotURL(bucket: bucket - 1)) {
            lastFrameImage = img
        }
        frameCache.prefetch(ch.snapshotURL(bucket: bucket)) { img in
            if channel.id == ch.id { lastFrameImage = img }
        }
    }
    // 1.2.5 面板对比度：弃语义色 .primary/.secondary（.card 按钮上渲染成黑字
    // 压半透底，亮画面下糊）。未聚焦白字+深底，聚焦时卡片变亮则反黑字，
    // 任何画面下都可读。
    func rowBG(_ id: String) -> Color { focus == id ? Color.white.opacity(0.94) : Color.black.opacity(0.58) }
    // 2.0 玻璃分级（借鉴 Nuvio onGlassPanel 防叠玻璃）：背景保留 90% 透明
    // 玻璃，行卡改平填（白7%）不再套第二层材质，亮画面不再糊字；
    // 聚焦行白底黑字保留（已验收好用）。
    @ViewBuilder func rowGlass(_ id: String) -> some View {
        if focus == id {
            Color.white.opacity(0.94)
        } else {
            Color.black.opacity(0.42)
                .overlay(TVTheme.rowBGFlat)
                .overlay(RoundedRectangle(cornerRadius: TVTheme.Radius.row)
                    .strokeBorder(.white.opacity(0.14), lineWidth: 1))
        }
    }
    func rowFG(_ id: String) -> Color { focus == id ? .black : TVTheme.primary }
    func rowFG2(_ id: String) -> Color { focus == id ? Color.black.opacity(0.62) : TVTheme.secondary }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            VLCPlayerView(url: currentURL, viewRef: vlcHolder.view).ignoresSafeArea()

            // 2.1.5 旧画面垫底：内存缓存已解码图同步上屏，永不回退纯黑；
            // 无缓存图时不垫（仅冷启动首台），连接卡 1.25s 后兜底提示。
            if connecting && !blackOnZap, let img = padImage {
                Image(uiImage: img).resizable().scaledToFill()
                    .ignoresSafeArea().overlay(Color.black.opacity(0.12).ignoresSafeArea())
            }
            // 2.0 zap 横幅（移植 Nuvio PlayerLiveZapBanner）：换台按键瞬间弹
            // 目标台，停留 3.5s 淡出；底部 OSD 保留给 select 唤出。
            if panel == .none && showInfoCard && (showOSD || connecting) { infoCard }
            zapArrowsOverlay
            // 首帧未到：连接提示而非纯黑屏。2.0 缓冲提示 1.25s 门槛
            // （借鉴 Nuvio 分级延迟上屏），短暂抖动不弹提示打扰观看。
            connectingCard
            // 2.2.0 全部源失败常驻兜底卡（带重试入口），不再只闪一行文字后留黑屏
            failureCard

            playerOverlays
        }
        .onMoveCommand { handleMove($0) }
        .onPlayPauseCommand { vlcHolder.view.togglePause(); paused.toggle(); flashOSD() }
        .onExitCommand { handleExit() }
        .onChange(of: focus) { _, f in handleGuideFocus(f) }
        // 2.2.0 焦点恢复兜底：任何路径关闭面板（guide/sources/info）都回 player，
        // 不再依赖各关闭点各自记得设 focus，避免焦点丢失到已消失的行。
        .onChange(of: panel) { _, newPanel in
            if newPanel == .none { focus = "player" }
            if newPanel == .guide { refreshGuideCache() }
        }
        .task { await playerClock() }
        .onAppear { playerAppeared() }
        .onDisappear { playerDisappeared() }
        .onChange(of: sourceIndex) { _, _ in sameSourceRetried = false }
        // 2.2.1 节目单缓存改事件驱动刷新，body 只读（禁止绘制期改 @State）
        .onChange(of: guideCh.name) { _, _ in refreshGuideCache() }
        .onChange(of: store.replay.count) { _, _ in refreshGuideCache() }
        .onChange(of: channel.id) { _, _ in channelChanged() }
        .onChange(of: scenePhase) { _, phase in sceneChanged(phase) }
    }

    func handleMove(_ dir: MoveCommandDirection) {
        guard panel == .none else { return }
        if replayItem != nil {
            switch dir {
            case .left: seek(-30)
            case .right: seek(30)
            case .up: stepReplay(-1)
            case .down: stepReplay(1)
            @unknown default: break
            }
        } else {
            switch dir {
            case .up: switchChannel(-1)
            case .down: switchChannel(1)
            case .left:
                guideGroup = channel.group; guideChannel = channel; panel = .guide
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { focus = "ch:\(channel.name)" }
            case .right: openSourcesPanel()
            @unknown default: break
            }
        }
    }
    func handleExit() {
        if panel != .none {
            withAnimation(.spring(response: 0.32, dampingFraction: 0.88)) { panel = .none }
            focus = "player"
        } else if replayItem != nil {
            replayItem = nil; sourceIndex = 0; paused = false; resetPlaybackState(); flashOSD()
        } else { onExit() }
    }
    func handleGuideFocus(_ f: String?) {
        guard panel == .guide, let f else { return }
        if f.hasPrefix("grp:") {
            let g = String(f.dropFirst(4))
            if guideGroup != g {
                guideGroup = g
                guideChannel = store.groups.first(where: { $0.0 == g })?.1.first
            }
        } else if f.hasPrefix("ch:") {
            let n = String(f.dropFirst(3))
            if guideChannel?.name != n { guideChannel = store.channels.first(where: { $0.name == n }) }
        }
    }
    func playerClock() async {
        var n = 0
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 500_000_000)
            n += 1
            if vlcHolder.view.hasFirstFrame && connecting { connecting = false }
            if connecting { connectingTick += 1 }
            if n % 4 == 0, (panel == .none && showOSD) || panel == .info { updateStats() }
        }
    }
    func playerAppeared() {
        vlcHolder.view.enhanceQuality = enhanceQuality
        vlcHolder.view.enhanceFrame = enhanceFrame
        vlcHolder.view.aspectMode = aspectMode
        vlcHolder.view.applyAspectMode()
        vlcHolder.view.onFirstFrame = { url in
            DispatchQueue.main.async {
                guard url == currentURL else { return }
                connecting = false; stallCount = 0; sameSourceRetried = false; bufferingStreak = 0
                failover.onSuccess()  // 首帧成功：清空 tried，恢复健康状态
                allSourcesFailed = false  // 2.2.0 失败卡随首帧消失
                refreshPadImage(for: channel)  // 首帧后备好垫底图,下次换台同步上屏
            }
        }
        vlcHolder.view.onStalled = { url in
            DispatchQueue.main.async { guard url == currentURL else { return }; handleStall() }
        }
        sourceIndex = 0
        applyVolume()  // 2.2.1 首次进入应用该台记忆音量
        refreshPadImage(for: channel)
        if vlcHolder.view.hasFirstFrame { connecting = false }
        focus = "player"; flashOSD(); preloadNeighbors()
    }
    func playerDisappeared() {
        stallRetryTask?.cancel(); stallRetryTask = nil
        seekHintTask?.cancel(); seekHintTask = nil
        osdHideTask?.cancel(); osdHideTask = nil
    }
    func channelChanged() {
        stallRetryTask?.cancel(); stallRetryTask = nil
        failover.reset()  // 换台重置接管状态
        applyVolume()  // 2.2.0 换台恢复该台记忆音量
        preloadNeighbors(); onChannelChange(channel)
    }
    func sceneChanged(_ phase: ScenePhase) {
        if phase == .active && !vlcHolder.view.hasFirstFrame {
            paused = false; resetPlaybackState()
            vlcHolder.view.forceReplay(currentURL)
        }
    }

    // v23 OSD 独立隐藏计时：不用 SwiftUI .task(id:)（stats/连接状态重绘会干扰），
    // 显式可取消 Task，5 秒无条件隐藏（面板打开也隐藏），杜绝常驻。
    func flashOSD() {
        showOSD = true; osdPinned = false
        osdHideTask?.cancel()
        osdHideTask = Task {
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            if !Task.isCancelled { withAnimation(.easeOut(duration: 0.35)) { showOSD = false } }
        }
    }
    // 无首帧/断流兜底：直播依次切下一备源（GOP8086→转码8081→…→直连4022），
    // 全部试完后回 GOP 延迟重试；回看直接重载。
    // 重试退避（小盒全局P0）：2→4→8→16→30 秒指数退避，30 秒封顶。
    // 源全挂时不再每 2 秒无限猛重试打爆服务端/耗电；恢复后 stallCount 清零重新计。
    var retryBackoffSeconds: Double { min(30.0, pow(2.0, Double(min(stallCount, 5)))) }
    func scheduleRetry(_ url: URL) {
        let delay = retryBackoffSeconds
        stallRetryTask?.cancel()
        stallRetryTask = Task {
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            if !Task.isCancelled && currentURL == url { vlcHolder.view.forceReplay(url) }
        }
    }
    func handleStall() {
        stallCount += 1
        // v15 hotfix: 重试上限，超限停重试防状态机紧循环闪退
        // 2.2.1 兜底门槛降低：单源台第4轮即出卡，不再等7轮
        if stallCount > (replayItem == nil ? max(3, min(6, channel.sources.count + 2)) : 3) {
            failover.reset()
            if autoNextChannel && replayItem == nil { switchChannel(1); return }
            connecting = false; flashOSD()
            stats = "线路无响应，已停止自动重试"
            allSourcesFailed = true  // 2.2.0 常驻失败卡，不再只闪一行文字后留黑屏
            // 2.2.1 重试按钮获焦：卡出现后焦点落到重试，遥控器可直接点
            if panel == .none { DispatchQueue.main.async { focus = "retry" } }
            return
        }
        connecting = true; connectingSince = Date()
        // 标记当前源为已试（APL-TV tried 集合：每源一次，用户选台重置）
        failover.markTried(currentURL)
        // 同源先重试一次（借鉴 Nuvio）：组播瞬时抖动常见，直接降级浪费 GOP 快切
        if replayItem == nil && !sameSourceRetried && !currentURL.absoluteString.contains(":8086/") {
            sameSourceRetried = true
            vlcHolder.view.forceReplay(currentURL)
            return
        }
        // 回看：退避重载
        if replayItem != nil {
            scheduleRetry(currentURL)
            return
        }
        // 2.1.4 单电信源优化：8086 无首帧直接降级直连4022（跳过8081转码，
        // 地方台转码502但直连字节即达）
        let hasTelecomVariant = channel.sources.filter { $0.origin == .telecom && $0.kind == .normal }.count > 1
        if !hasTelecomVariant, currentURL.absoluteString.contains(":8086/"),
           let i = channel.sources.firstIndex(where: { $0.kind == .direct }) {
            sameSourceRetried = false; sourceIndex = i
            return
        }
        // 2.2.0 接管器：按 rank 顺序挑下一个未试过的源（防横跳/防死循环）
        if let nextIdx = failover.nextCandidate(from: channel.sources, currentIndex: sourceIndex) {
            sameSourceRetried = false
            sourceIndex = nextIdx
            let src = channel.sources[nextIdx]
            failover.notifySwitch(to: src.shortLabel)
            return
        }
        // 全部试完：重置 tried 集合，退避后从头重试
        sameSourceRetried = false; sourceIndex = 0
        failover.reset()
        scheduleRetry(currentURL)
    }
    func seek(_ s: Double) {
        vlcHolder.view.seek(s)
        seekHint = s > 0 ? "快进 30 秒" : "快退 30 秒"
        seekHintTask?.cancel()
        seekHintTask = Task {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            if !Task.isCancelled { seekHint = "" }
        }
    }
    func stepReplay(_ d: Int) {
        guard let cur = replayItem else { return }
        let items = store.sortedReplay(for: channel)
        guard let i = items.firstIndex(of: cur) else { return }
        let j = i + d
        if items.indices.contains(j) { replayItem = items[j]; paused = false }
    }
    func updateStats() {
        let p = vlcHolder.view.player
        let size = p.videoSize
        // v19 OSD缓冲防抖：瞬时 buffering 不上屏，连续2次采样(约4秒)才显示；已出画默认播放中
        if p.state == .buffering { bufferingStreak += 1 } else { bufferingStreak = 0 }
        let state: String
        switch p.state {
        case .playing: state = "播放中"
        case .buffering: state = (bufferingStreak >= 2 && !vlcHolder.view.hasFirstFrame) ? "缓冲中" : "播放中"
        case .paused: state = "已暂停"
        case .error: state = "播放错误"
        case .stopped: state = "已停止"
        default: state = "加载中"
        }
        let newStats = state + (size.width > 0 ? " · \(Int(size.width))×\(Int(size.height))" : "")
        if stats != newStats { stats = newStats }
    }
    func resetPlaybackState() {
        stallRetryTask?.cancel(); stallRetryTask = nil
        stallCount = 0; sameSourceRetried = false; bufferingStreak = 0
        allSourcesFailed = false  // 2.2.0 复位失败卡状态
        connecting = true; connectingSince = Date()
    }
    // 2.2.0 每频道独立音量记忆：UserDefaults 持久化，换台自动恢复该台音量
    var channelVolumeKey: String { "vol2.2:\(channel.name)" }
    func storedVolume() -> Int {
        // 2.2.1 用 object(forKey:) 区分未设置与存了0，音量0可静音不跳回100
        guard UserDefaults.standard.object(forKey: channelVolumeKey) != nil else { return 100 }
        return max(0, min(100, UserDefaults.standard.integer(forKey: channelVolumeKey)))
    }
    func applyVolume() {
        // 2.2.1 写入 VLCView 期望音量：当前 player 立即生效，
        // 之后每次 play() 新建 player 也自动应用（切台/首次进入都覆盖）
        vlcHolder.view.desiredVolume = storedVolume()
        vlcHolder.view.applyDesiredVolume()
    }
    func setVolume(_ delta: Int) {
        var v = storedVolume() + delta
        v = max(0, min(100, v))
        UserDefaults.standard.set(v, forKey: channelVolumeKey)
        applyVolume()
        flashOSD()
    }

    func openSourcesPanel() {
        withAnimation(.easeOut(duration: 0.22)) { panel = .sources }
        let i = min(sourceIndex, max(channel.sources.count - 1, 0))
        // 2.2.1 当前源是派生源（面板不列）时焦点落到第一个真源，防焦点丢失
        let target = trueSourceIndices.contains(i) ? i : (trueSourceIndices.first ?? i)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { focus = "src:\(target)" }
    }
    func playLive(_ ch: Channel) {
        channel = ch; sourceIndex = 0; replayItem = nil; paused = false
        failover.reset()  // 用户选台重置接管状态
        refreshPadImage(for: ch)
        resetPlaybackState()
        applyVolume()  // 2.2.0 恢复该台记忆音量
        panel = .none; focus = "player"; flashOSD()
    }

    // CI type-check 拆分:body/OSD 子视图,行为不变
    @ViewBuilder var connectingCard: some View {
            if connecting && panel == .none && Date().timeIntervalSince(connectingSince) > 1.25 {
                VStack(spacing: 24) {
                    LogoView(logo: channel.logo, name: channel.name, w: 168, h: 96)
                    ProgressView().scaleEffect(1.4).tint(.white)
                    Text("正在连接 \(channel.name)")
                        .font(.title3.weight(.semibold)).foregroundStyle(TVTheme.primary)
                    if stallCount > 0 {
                        Text("线路无响应，正在自动切换备源…")
                            .font(.callout.weight(.medium)).foregroundStyle(TVTheme.secondary)
                    }
                    if let msg = failover.switchMessage {
                        Text(msg)
                            .font(.callout.weight(.medium)).foregroundStyle(TVTheme.accentBright)
                    }
                }
                .padding(40)
                .background(.thinMaterial.opacity(0.92))
                .background(.black.opacity(0.62))
                .clipShape(RoundedRectangle(cornerRadius: 24))
                .overlay(RoundedRectangle(cornerRadius: 24).strokeBorder(.white.opacity(0.22), lineWidth: 1))
            }
    }

    @ViewBuilder var zapArrowsOverlay: some View {
            if panel == .none && (connecting || (showOSD && enhanceQuality)) {
                ZStack {
                    if connecting {
                        HStack {
                            Text("‹").font(.system(size: 72, weight: .light)).foregroundStyle(.white.opacity(0.6))
                            Spacer()
                            Text("›").font(.system(size: 72, weight: .light)).foregroundStyle(.white.opacity(0.6))
                        }.padding(.horizontal, 28)
                    }
                    if showOSD && enhanceQuality {
                        VStack { Spacer(); HStack { Spacer()
                            Text("画面增强").font(.callout.bold()).foregroundStyle(.white)
                                .padding(.horizontal, 18).padding(.vertical, 8)
                                .background(.black.opacity(0.55)).clipShape(Capsule())
                        } }.padding(40)
                    }
                }
            }
    }

    // 2.2.0 全部源失败兜底卡：源全挂或长时间无首帧时常驻提示 + 重试入口，
    // 不再只闪一行 stats（5s 后消失留黑屏）。重试复用备用源接管 + 退避重试。
    @ViewBuilder var failureCard: some View {
        if allSourcesFailed && panel == .none {
            VStack(spacing: 22) {
                Image(systemName: "wifi.exclamationmark").font(.system(size: 64))
                    .foregroundStyle(TVTheme.secondary)
                Text("无法播放 \(channel.name)")
                    .font(.title2.weight(.semibold)).foregroundStyle(TVTheme.primary)
                Text("所有线路均无响应，已停止自动重试")
                    .font(.callout).foregroundStyle(TVTheme.secondary)
                Button("重试") { retryAllSources() }
                    .buttonStyle(RowButtonStyle()).focused($focus, equals: "retry")
                    .padding(.top, 4)
            }
            .padding(40)
            .background(.thinMaterial.opacity(0.92))
            .background(.black.opacity(0.62))
            .clipShape(RoundedRectangle(cornerRadius: 24))
            .overlay(RoundedRectangle(cornerRadius: 24).strokeBorder(.white.opacity(0.22), lineWidth: 1))
        }
    }

    // 2.2.0 重试入口：复位接管/退避状态，从头重试全部源
    func retryAllSources() {
        allSourcesFailed = false
        stallCount = 0; sameSourceRetried = false; bufferingStreak = 0
        failover.reset()
        sourceIndex = 0
        resetPlaybackState()
        vlcHolder.view.forceReplay(currentURL)
        focus = "player"; flashOSD()
    }

    @ViewBuilder var playerOverlays: some View {
            if paused {
                Image(systemName: "pause.circle.fill").font(.system(size: 120))
                    .foregroundStyle(.white.opacity(0.85))
            }
            if !seekHint.isEmpty && panel == .none {
                Text(seekHint).font(.largeTitle.bold()).foregroundStyle(TVTheme.primary)
                    .padding(.horizontal, 36).padding(.vertical, 18)
                    .background(.thinMaterial.opacity(0.92))
                    .background(.black.opacity(0.62))
                    .clipShape(RoundedRectangle(cornerRadius: 20))
            }
            switch panel {
            case .guide: guidePanel
            case .sources: sourcePanel
            case .info: infoPanel
            case .none: EmptyView()
            }
            // 中间键承接：无面板时隐藏按钮获焦，select 切换 OSD
            if panel == .none {
                Button("") {
                    if replayItem != nil { vlcHolder.view.togglePause(); paused.toggle() }
                    // v15 hotfix: select 只唤出 OSD 并重启独立隐藏计时，不再永久 pin（OSD 常驻根因）
                    flashOSD()
                }
                .opacity(0.01).focused($focus, equals: "player")
            }
    }

    var osdBottomBar: some View {
            HStack(spacing: 18) {
                LogoView(logo: channel.logo, name: channel.name, w: 112, h: 64)
                VStack(alignment: .leading, spacing: 6) {
                    // 2.0.1 正在播放是主要信息放大突出；分辨率/状态降次要行
                    HStack(spacing: 16) {
                        Text(channel.name)
                            .font(.title.bold()).foregroundStyle(TVTheme.primary).lineLimit(1)
                        if replayItem == nil, let cur = store.currentProgram(for: channel) {
                            Text("正在播放  \(cur.program)")
                                .font(.title2.weight(.bold)).foregroundStyle(TVTheme.primary).lineLimit(1)
                        } else if let r = replayItem {
                            Text("回看  \(r.program)")
                                .font(.title2.weight(.bold)).foregroundStyle(TVTheme.primary).lineLimit(1)
                        }
                    }
                    HStack(spacing: 12) {
                        // 2.0.1 不显示线路徽标（GOP快切等非主要信息，功能保留）
                        Text(stats).font(.callout.weight(.medium)).foregroundStyle(TVTheme.secondary)
                    }
                }
                Spacer()
                Button("播放信息") { panel = .info }.buttonStyle(RowButtonStyle()).opacity(0.9)
            }
            // v22 OSD 信息框延伸到两头全宽半透明：无圆角无左右边距，内容内边距留白
            .padding(.horizontal, 48).padding(.vertical, 22)
            .frame(maxWidth: .infinity)
            .background(.ultraThinMaterial.opacity(0.45))
            .background(.black.opacity(0.38))
            .overlay(alignment: .top) { Rectangle().fill(.white.opacity(0.22)).frame(height: 1) }
            .padding(.bottom, 48)  // v23 不贴底，下方留白，第二行不被底边切
    }

    // MARK: OSD
    var osd: some View {
        VStack {
            HStack {
                Spacer()
                TimelineView(.periodic(from: .now, by: 1)) { ctx in
                    Text(ctx.date, format: .dateTime.hour().minute())
                        .font(.title3.weight(.semibold).monospacedDigit())
                }
                    .foregroundStyle(TVTheme.primary).padding(14)
                    .background(.ultraThinMaterial.opacity(0.45))
                    .background(.black.opacity(0.38))
                    .clipShape(RoundedRectangle(cornerRadius: 12))
            }.padding(36)
            Spacer()
            osdBottomBar
        }
    }

    // MARK: 节目单三栏（分类 / 频道 / 节目）
    // 90% 透明保留；按钮内文字用 primary/secondary 语义色，焦点卡片变亮时自动反色可读
    // （v7 硬编码白色次要字在焦点白卡上会消失）。
    // 2.2.0 P2：过滤去重结果缓存到 @State，避免 body 每次重绘全量扫描 5600+ 条
    @State private var guideItemsCache: (items: [ReplayItem], liveID: String?) = ([], nil)
    @State private var guideCacheKey = ""
    // 2.2.1 缓存刷新只在事件回调里做（onChange 面板/频道/回看条数），
    // guidePanel body 只读缓存，禁止绘制期改 @State。
    func refreshGuideCache() {
        let cacheKey = "\(guideCh.name)|\(store.replay.count)"
        guard cacheKey != guideCacheKey else { return }
        guideCacheKey = cacheKey
        guideItemsCache = Self.filterGuideItems(store.sortedReplay(for: guideCh))
    }
    var guidePanel: some View {
        let g = guideGroup ?? channel.group
        let chans = store.groups.first(where: { $0.0 == g })?.1 ?? store.channels
        let items = guideItemsCache.items
        let liveID = guideItemsCache.liveID
        return ZStack {
            Color.clear.background(.ultraThinMaterial.opacity(0.10)).background(.black.opacity(0.08)).ignoresSafeArea()
          HStack(spacing: 16) {
            guideCategoryColumn
            guideChannelColumn(g, chans)
            guideProgramColumn(items, liveID)
          }
          .padding(.horizontal, 16).padding(.vertical, 16)
          .frame(maxWidth: .infinity, maxHeight: .infinity)
          .ignoresSafeArea()
          .transaction { $0.animation = nil }
        }
    }
    // 2.2.0 提取过滤去重逻辑为静态方法，便于缓存与单测
    static func filterGuideItems(_ all: [ReplayItem]) -> (items: [ReplayItem], liveID: String?) {
        var seenItemKeys = Set<String>()
        let filtered = all.filter { item in
            if let a = item.start, let b = item.end, b.timeIntervalSince(a) < 60, !item.isLive { return false }
            let k = "\(item.start?.timeIntervalSince1970 ?? 0)|\(item.end?.timeIntervalSince1970 ?? 0)|\(item.program)"
            return seenItemKeys.insert(k).inserted
        }
        let liveIdx = filtered.firstIndex(where: \.isLive)
            ?? filtered.firstIndex(where: { !$0.isPast }) ?? max(filtered.count - 1, 0)
        let items: [ReplayItem] = filtered.isEmpty ? [] :
            Array(filtered[max(0, liveIdx - 40)..<min(filtered.count, liveIdx + 25)])
        let liveID = filtered.indices.contains(liveIdx) ? filtered[liveIdx].id : nil
        return (items, liveID)
    }

    // CI type-check 拆分:三栏各自子视图,布局/焦点不变
    var guideCategoryColumn: some View {
            // 分类
            VStack(alignment: .leading, spacing: 12) {
                Text("分类").font(.title3.bold()).foregroundStyle(TVTheme.primary).padding(.horizontal,16).padding(.vertical,6).background(Color.black.opacity(0.5)).clipShape(Capsule())
                ForEach(store.groups, id: \.0) { name, list in
                    Button { guideGroup = name; guideChannel = list.first } label: {
                        HStack(spacing: 12) {
                            Text(name).font(.title3.weight(.semibold)).foregroundStyle(rowFG("grp:\(name)"))
                                .lineLimit(1).fixedSize(horizontal: true, vertical: false)
                            Spacer(minLength: 8)
                            Text("\(list.count)").font(.callout.weight(.medium).monospacedDigit())
                                .foregroundStyle(rowFG2("grp:\(name)"))
                        }
                        .frame(maxWidth: .infinity).frame(height: 64).padding(.leading, 20).padding(.trailing, 24).background(rowGlass("grp:\(name)")).clipShape(RoundedRectangle(cornerRadius: 14))
                    }.buttonStyle(RowButtonStyle()).focused($focus, equals: "grp:\(name)")
                }
                Spacer()
            }.padding(16).frame(width: 264).frame(maxHeight: .infinity, alignment: .top).background(.ultraThinMaterial.opacity(0.10)).background(Color.black.opacity(0.08)).clipShape(RoundedRectangle(cornerRadius: 24)).focusSection()
    }
    func guideChannelColumn(_ g: String, _ chans: [Channel]) -> some View {
            // 频道
            VStack(alignment: .leading, spacing: 12) {
                Text(g).font(.title3.bold()).foregroundStyle(TVTheme.primary).padding(.horizontal,16).padding(.vertical,6).background(Color.black.opacity(0.5)).clipShape(Capsule())
                ScrollViewReader { chProxy in
                ScrollView {
                    LazyVStack(spacing: 8) {
                        ForEach(chans) { ch in
                            Button { playLive(ch) } label: {
                                // 2.0 频道行当前节目副行+进度条（借鉴 Nuvio 频道行）：
                                // 选台前知各台在播什么，少一次误切。行高约 92。
                                HStack(spacing: 14) {
                                    LogoView(logo: ch.logo, name: ch.name, w: 64, h: 38)
                                    VStack(alignment: .leading, spacing: 3) {
                                        HStack(spacing: 8) {
                                            Text(ch.name).font(.title3.weight(.semibold))
                                                .foregroundStyle(rowFG("ch:\(ch.name)")).lineLimit(1)
                                            if LibraryStore.shared.isFavorite(ch.name) {
                                                Image(systemName: "star.fill").font(.caption).foregroundStyle(.yellow)
                                            }
                                            if ch.name == channel.name && replayItem == nil {
                                                Image(systemName: "play.fill").foregroundStyle(TVTheme.accentBright)
                                            }
                                        }
                                        if let cur = store.currentProgram(for: ch) {
                                            Text(cur.program).font(.system(size: 19))
                                                .foregroundStyle(rowFG2("ch:\(ch.name)")).lineLimit(1)
                                            if let p = cur.progress { ProgressBar(value: p, height: 3) }
                                        }
                                    }
                                    Spacer()
                                }.frame(maxWidth: .infinity, alignment: .leading).frame(height: 96).padding(.horizontal, 16)
                                .background(rowGlass("ch:\(ch.name)"))
                                .overlay {
                                    if ch.name == channel.name && replayItem == nil {
                                        RoundedRectangle(cornerRadius: TVTheme.Radius.row)
                                            .strokeBorder(TVTheme.accentBright.opacity(0.8), lineWidth: 1.5)
                                    }
                                }
                                .clipShape(RoundedRectangle(cornerRadius: TVTheme.Radius.row))
                            }.buttonStyle(RowButtonStyle()).focused($focus, equals: "ch:\(ch.name)")
                                .id("ch:\(ch.name)")
                        }
                    }.padding(.horizontal, 4).padding(.vertical, 8)
                }
                .onAppear { chProxy.scrollTo("ch:\(channel.name)", anchor: .center) }
                }
            }.padding(16).frame(width: 500).frame(maxHeight: .infinity, alignment: .top).background(.ultraThinMaterial.opacity(0.10)).background(Color.black.opacity(0.08)).clipShape(RoundedRectangle(cornerRadius: 24)).focusSection()
    }
    func guideProgramColumn(_ items: [ReplayItem], _ liveID: String?) -> some View {
            // 节目
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("\(guideCh.name) 节目单").font(.title3.bold()).foregroundStyle(TVTheme.primary).padding(.horizontal,16).padding(.vertical,6).background(Color.black.opacity(0.5)).clipShape(Capsule())
                    Spacer()
                    Button("换源") { channel = guideCh; sourceIndex = 0; replayItem = nil; paused = false; resetPlaybackState(); openSourcesPanel() }.buttonStyle(RowButtonStyle())
                }
                Button { playLive(guideCh) } label: {
                    HStack(spacing: 14) {
                        Image(systemName: "dot.radiowaves.left.and.right").foregroundStyle(TVTheme.live)
                        Text("直播中\(store.currentProgram(for: guideCh).map { " · \($0.program)" } ?? "")")
                            .font(.callout.weight(.semibold)).foregroundStyle(rowFG("live")).lineLimit(1)
                        Spacer()
                    }.frame(maxWidth: .infinity).frame(height: 56).padding(.horizontal, 22).background(rowGlass("live")).clipShape(RoundedRectangle(cornerRadius: 14))
                }.buttonStyle(RowButtonStyle()).focused($focus, equals: "live")
                if store.replayIsStale, let d = store.replayLatestDate {
                    Text("节目单数据已过期（最新 \(ReplayItem.fmt1.string(from: d))），回看仍可播")
                        .font(.callout.weight(.semibold)).foregroundStyle(.yellow)
                        .padding(.horizontal, 16).padding(.vertical, 6)
                        .background(Color.black.opacity(0.55)).clipShape(Capsule())
                }
                if items.isEmpty {
                    Text("该频道暂无回看节目")
                        .font(.body.weight(.medium)).foregroundStyle(TVTheme.secondary).padding(.top, 12)
                    Spacer()
                } else {
                    ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 4) {
                            ForEach(items) { item in
                                Button {
                                    if item.isLive { playLive(guideCh) }
                                    else if item.isPast {
                                        channel = guideCh; sourceIndex = 0; replayItem = item; paused = false
                                        resetPlaybackState(); panel = .none; focus = "player"; flashOSD()
                                    }
                                } label: {
                                    HStack(spacing: 14) {
                                        Text(item.displayTime)
                                            .font(.caption.weight(.medium).monospacedDigit())
                                            .foregroundStyle(rowFG2("rp:\(item.id)"))
                                            .lineLimit(1).minimumScaleFactor(0.8)
                                            .frame(width: 216, alignment: .leading)  // 1.2.8 时间列252→216，日期简写后不再溢出重叠
                                        Text(item.program).font(.callout.weight(.semibold))  // 1.2.8 节目名降至回看标签同档，靠半粗分层
                                            .foregroundStyle(rowFG("rp:\(item.id)")).lineLimit(1)
                                        Spacer()
                                        if item.isLive {
                                            Text("直播中").font(.callout.bold()).foregroundStyle(TVTheme.live).frame(width: 72, alignment: .trailing)
                                        } else if !item.isPast {
                                            Text("未播").font(.callout.weight(.medium)).foregroundStyle(focus == "rp:\(item.id)" ? Color.black.opacity(0.5) : Color.white.opacity(0.55)).frame(width: 72, alignment: .trailing)
                                        } else {
                                            Text("回看").font(.callout.weight(.semibold)).foregroundStyle(focus == "rp:\(item.id)" ? Color.black.opacity(0.62) : Color(red: 0.62, green: 0.76, blue: 0.82)).frame(width: 72, alignment: .trailing)
                                        }
                                    }.frame(maxWidth: .infinity).frame(height: 52).padding(.horizontal, 20)
                                    .background(item.isLive && focus != "rp:\(item.id)" ? Color.white.opacity(0.22) : Color.clear)
                                    .background(rowGlass("rp:\(item.id)"))
                                    .overlay { if item.isLive { RoundedRectangle(cornerRadius: 14).strokeBorder(TVTheme.accentBright.opacity(0.9), lineWidth: 1.5) } }
                                    .clipShape(RoundedRectangle(cornerRadius: 14))
                                }.buttonStyle(RowButtonStyle()).focused($focus, equals: "rp:\(item.id)")
                                    .id(item.id)
                            }
                        }.padding(.horizontal, 4).padding(.vertical, 8)
                    }
                    .onAppear { if let liveID { proxy.scrollTo(liveID, anchor: .center) } }
                    .onChange(of: guideCh.name) { _, _ in
                        if let liveID { proxy.scrollTo(liveID, anchor: .center) }
                    }
                    }
                }
            }.padding(16).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top).background(.ultraThinMaterial.opacity(0.10)).background(Color.black.opacity(0.08)).clipShape(RoundedRectangle(cornerRadius: 24)).focusSection()
    }

    func panelShell<Content: View>(title: String, @ViewBuilder content: () -> Content) -> some View {
        // 2.0.1 与三栏同边距24；内容可滚动（原无滚动、内容超高上下被切）；
        // 背景压暗对齐预期图，亮画面下文字可读。
        HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 14) {
                Text(title).font(.title.bold()).foregroundStyle(TVTheme.primary).padding(.horizontal,20).padding(.vertical,8).background(Color.black.opacity(0.5)).clipShape(Capsule())
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) { content() }
                        .padding(.horizontal, 4).padding(.vertical, 8)
                }
            }
            .padding(24).frame(width: 580).frame(maxHeight: .infinity)
            .background(.ultraThinMaterial.opacity(0.45)).background(.black.opacity(0.55))
            .clipShape(RoundedRectangle(cornerRadius: 24))
            Spacer()
        }.padding(.horizontal, 24).padding(.vertical, 24).ignoresSafeArea()
    }

    // 2.0.6 换源版2：小字体横向胶囊，右键从右上角丝滑弹出，只显主要信息
    // 2.1.4 线路标清来源-清晰度:电信-HD/SD/4K、网络-HD/SD/8K,无#号
    // 2.1.5 信息长条(确认示意图1):全宽延伸两端、不贴底(底边距48)、高150、
    // 70%透明;播放中后跟正在播放节目名,下面即将播放,分辨率不显示,无快切徽标
    var infoCard: some View {
        VStack(spacing: 0) {
            infoClockRow
            Spacer()
            infoBottomBar
        }
        .ignoresSafeArea()
        .transition(.opacity)
    }
    var infoClockRow: some View {
        HStack {
            Spacer()
            TimelineView(.periodic(from: .now, by: 1)) { ctx in
                Text(ctx.date, format: .dateTime.hour().minute())
                    .font(.title3.weight(.semibold).monospacedDigit()).foregroundStyle(.white)
                    .padding(.horizontal, 20).padding(.vertical, 10)
                    .background(Color.black.opacity(0.45)).clipShape(Capsule())
            }
        }.padding(.horizontal, 48).padding(.top, 36)
    }
    var infoBottomBar: some View {
        HStack(spacing: 24) {
            LogoView(logo: channel.logo, name: channel.name, w: 128, h: 72)
            infoProgramColumn
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 64)
        .frame(maxWidth: .infinity, alignment: .leading)
        .frame(height: 150)
        .background(Color.black.opacity(0.50))  // 2.1.6 50%透明
        .padding(.bottom, 88)  // 2.1.6上提不贴底
    }
    var infoProgramColumn: some View {
        VStack(alignment: .leading, spacing: 8) {
            infoTitleRow
            infoProgramRows
        }
    }
    var infoTitleText: String {
        if let r = replayItem { return "\(channel.name)  回看 • \(r.program)" }
        if let cur = store.currentProgram(for: channel) {
            return "\(channel.name)  正在播放 • \(cur.program)"
        }
        return "\(channel.name)"
    }
    var infoTitleRow: some View {
        HStack(spacing: 10) {
            Text(infoTitleText).font(.title.bold()).foregroundStyle(.white).lineLimit(1)
            // 2.2.0 清晰度徽标：取当前生效源的标称清晰度，受设置开关控制
            if showQualityBadge && replayItem == nil, !channel.sources.isEmpty {
                let idx = min(sourceIndex, channel.sources.count - 1)
                let q = tvQuality(for: channel.sources[idx].label, group: channel.group)
                QualityBadge(quality: q)
            }
        }
    }
    // 2.2.0 信息长条节目进度：对齐 APL-TV 四要素
    // [频道名+徽标] / 当前节目 / [开始—自适应进度条—结束—剩余分钟] / 即将播放
    // TimelineView(by:1) 每秒刷新进度，解决 stats 不变时进度冻结
    @ViewBuilder var infoProgramRows: some View {
        if replayItem == nil {
            if let cur = store.currentProgram(for: channel) {
                InfoProgressView(item: cur)
            }
            if let nxt = store.nextProgram(for: channel) {
                Text("即将播放  \(nxt.program)  \(ReplayItem.fmt2.string(from: nxt.start ?? Date()))")
                    .font(.callout).foregroundStyle(.white.opacity(0.75)).lineLimit(1)
            }
        }
    }

    // 2.2.0 信息长条节目进度子视图：每秒刷新，起止时间+自适应进度条+剩余分钟
    struct InfoProgressView: View {
        let item: ReplayItem
        var body: some View {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 12) {
                    if let a = item.start, let b = item.end {
                        Text(ReplayItem.fmt2.string(from: a))
                            .font(.system(size: 19, weight: .medium).monospacedDigit())
                            .foregroundStyle(.white.opacity(0.7))
                        Text("—")
                            .foregroundStyle(.white.opacity(0.4))
                        Text(ReplayItem.fmt2.string(from: b))
                            .font(.system(size: 19, weight: .medium).monospacedDigit())
                            .foregroundStyle(.white.opacity(0.7))
                        Spacer(minLength: 0)
                        // 剩余时间
                        TimelineView(.periodic(from: .now, by: 1)) { ctx in
                            let remaining = max(0, b.timeIntervalSince(ctx.date))
                            let mins = Int(remaining / 60)
                            Text(mins > 0 ? "剩余 \(mins) 分钟" : "即将结束")
                                .font(.system(size: 19, weight: .medium))
                                .foregroundStyle(.white.opacity(0.6))
                        }
                    }
                }
                // 自适应进度条（不再固定 900pt）
                TimelineView(.periodic(from: .now, by: 1)) { _ in
                    if let prog = item.progress {
                        ProgressBar(value: prog, height: 4)
                    }
                }
            }
        }
    }

    // 2.1.5重出 右键源面板:宽448靠右弹出,高度随内容收缩无下空白,四边边距等宽,
    // 源每排2个编号区分(电信-HD①②…),比例四钮一排,画质/帧率增强并排,
    // 垫底图缓存用量+主动清理;GOP快切逻辑保留不显徽标
    var sourcePanel: some View {
        VStack {
            HStack(spacing: 0) {
                Spacer()
                sourcePanelCard
            }
            Spacer()
        }
        .padding(.trailing, 64).padding(.top, 64).ignoresSafeArea()  // 上/右边距等宽
        .transition(.opacity)
    }
    var sourcePanelCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            sourcePanelHeader
            sourceGrid
            Divider()
            aspectRow
            enhanceRow
            cacheRow
            Text("超上限自动淘汰最旧")
                .font(.system(size: 18)).foregroundStyle(.white.opacity(0.6)).lineLimit(1)
        }
        // 高度随内容收缩,无下空白;四边内边距等宽20
        .padding(20).frame(width: 448, alignment: .topLeading)
        .background(.ultraThinMaterial.opacity(0.45)).background(.black.opacity(0.55))
        .clipShape(RoundedRectangle(cornerRadius: 24))
        .overlay(RoundedRectangle(cornerRadius: 24).strokeBorder(.white.opacity(0.18), lineWidth: 1))
        .shadow(color: .black.opacity(0.45), radius: 24, y: 10)
    }
    var sourcePanelHeader: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text("备选线路").font(.system(size: 30, weight: .bold)).foregroundStyle(.white)
            Spacer(minLength: 0)
            Text("\(channel.name) · \(stats.isEmpty ? "连接中" : stats)")
                .font(.system(size: 19)).foregroundStyle(.white.opacity(0.7)).lineLimit(1)
        }
    }
    // 同名源编号:同 shortLabel 内按出现顺序 ①②③…
    var trueSourceIndices: [Int] { channel.sources.indices.filter { channel.sources[$0].kind == .normal } }
    func sourceNumberedLabel(_ i: Int) -> String {
        let label = channel.sources[i].shortLabel
        let n = trueSourceIndices.filter { $0 < i && channel.sources[$0].shortLabel == label }.count + 1
        let circled = ["①","②","③","④","⑤","⑥","⑦","⑧","⑨","⑩"]
        return label + " " + (n <= circled.count ? circled[n - 1] : "\(n)")
    }
    var sourceGrid: some View {
        let idx = trueSourceIndices; let rows = stride(from: 0, to: idx.count, by: 2).map { $0 }
        return ScrollView {
            VStack(spacing: 8) {
                ForEach(rows, id: \.self) { r in
                    HStack(spacing: 8) {
                        sourceButton(idx[r])
                        if r + 1 < idx.count {
                            sourceButton(idx[r + 1])
                        } else {
                            Color.clear.frame(maxWidth: .infinity).frame(height: 42)
                        }
                    }
                }
            }
        }
        .frame(height: min(CGFloat(rows.count) * 50 - 8, 142))
        .focusSection()
    }
    func sourceButton(_ i: Int) -> some View {
        Button {
            sourceIndex = i; replayItem = nil; paused = false
            failover.reset()  // 手动选源重置接管状态
            resetPlaybackState()
            withAnimation(.easeOut(duration: 0.2)) { panel = .none }
            focus = "player"; flashOSD()
        } label: {
            sourceButtonLabel(i)
        }.buttonStyle(RowButtonStyle()).focused($focus, equals: "src:\(i)")
    }
    func sourceButtonLabel(_ i: Int) -> some View {
        HStack(spacing: 6) {
            Text(sourceNumberedLabel(i))
                .font(.system(size: 23, weight: .semibold))
                .foregroundStyle(rowFG("src:\(i)")).lineLimit(1).minimumScaleFactor(0.8)
            if i == sourceIndex && replayItem == nil {
                Image(systemName: "checkmark").font(.system(size: 20, weight: .bold))
                    .foregroundStyle(TVTheme.accentBright)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 14).frame(maxWidth: .infinity).frame(height: 42)
        .background(rowGlass("src:\(i)"))
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }
    var aspectRow: some View {
        HStack(spacing: 8) {
            ForEach(AspectMode.allCases, id: \.rawValue) { mode in
                aspectButton(mode)
            }
        }
    }
    func aspectShortLabel(_ mode: AspectMode) -> String {
        switch mode {
        case .original: return "原始"
        case .stretch: return "拉伸"
        case .cropFill: return "裁剪"
        case .force169: return "16:9"
        }
    }
    func aspectButton(_ mode: AspectMode) -> some View {
        Button {
            aspectModeRaw = mode.rawValue
            vlcHolder.view.aspectMode = mode
            vlcHolder.view.applyAspectMode()
        } label: {
            aspectButtonLabel(mode)
        }.buttonStyle(RowButtonStyle()).focused($focus, equals: "asp:\(mode.rawValue)")
    }
    func aspectButtonLabel(_ mode: AspectMode) -> some View {
        Text(aspectShortLabel(mode)).font(.system(size: 21, weight: .semibold))
            .foregroundStyle(aspectMode == mode ? Color.black : rowFG("asp:\(mode.rawValue)"))
            .lineLimit(1).minimumScaleFactor(0.7)
            .frame(maxWidth: .infinity).frame(height: 42)
            .background {
                if aspectMode == mode { Color.white.opacity(0.94) }
                else { rowGlass("asp:\(mode.rawValue)") }
            }
            .clipShape(Capsule())
    }
    var enhanceRow: some View {
        HStack(spacing: 8) {
            enhanceCompactButton("画质增强", $enhanceQuality)
            enhanceCompactButton("帧率增强", $enhanceFrame)
        }
    }
    func enhanceCompactButton(_ title: String, _ binding: Binding<Bool>) -> some View {
        Button {
            binding.wrappedValue.toggle()
            vlcHolder.view.enhanceQuality = enhanceQuality
            vlcHolder.view.enhanceFrame = enhanceFrame
            resetPlaybackState()
            vlcHolder.view.forceReplay(currentURL)
        } label: {
            Text("\(title) · \(binding.wrappedValue ? "开" : "关")")
                .font(.system(size: 21, weight: .semibold))
                .foregroundStyle(rowFG("tog:\(title)")).lineLimit(1).minimumScaleFactor(0.8)
                .frame(maxWidth: .infinity).frame(height: 42)
                .background(rowBG("tog:\(title)"))
                .clipShape(RoundedRectangle(cornerRadius: 12))
        }.buttonStyle(RowButtonStyle()).focused($focus, equals: "tog:\(title)")
    }
    var cacheRow: some View {
        HStack(spacing: 10) {
            Text("垫底图缓存 \(frameCache.usageText)")
                .font(.system(size: 21, weight: .medium)).foregroundStyle(.white).lineLimit(1)
            Spacer(minLength: 0)
            Button {
                frameCache.clear()
                lastFrameImage = nil
            } label: {
                Text("清理").font(.system(size: 21, weight: .semibold)).foregroundStyle(.white)
                    .padding(.horizontal, 20).frame(height: 36)
                    .background(Color.red.opacity(0.85)).clipShape(Capsule())
            }.buttonStyle(RowButtonStyle()).focused($focus, equals: "cache:clear")
        }
        .padding(.horizontal, 14).frame(height: 42)
        .background(Color.black.opacity(0.42))
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    var infoPanel: some View {
        panelShell(title: "播放信息") {
            VStack(alignment: .leading, spacing: 16) {
                infoRow("频道", channel.name)
                infoRow("分组", channel.group)
                infoRow("线路", sourceLabel)
                infoRow("状态", stats)
                infoRow("正在播放", replayItem?.program ?? store.currentProgram(for: channel)?.program ?? "-")
                infoRow("源地址", currentURL.absoluteString)
                infoRow("可用源", channel.sources.map(\.label).joined(separator: " / "))
                infoRow("回看", "\(store.replay(for: channel).count) 条")
                infoRow("画质增强", enhanceQuality ? "开（对比/饱和）" : "关")
                infoRow("帧率增强", enhanceFrame ? "开（去隔行）" : "关")
                // 2.2.0 每频道音量记忆：信息面板内 +/- 调节，UserDefaults 持久化
                HStack(alignment: .top, spacing: 18) {
                    Text("音量").font(.title3.weight(.medium)).foregroundStyle(TVTheme.secondary)
                        .frame(width: 130, alignment: .leading)
                    Text("\(storedVolume())").font(.title3.weight(.semibold)).foregroundStyle(TVTheme.primary)
                        .frame(width: 56, alignment: .center)
                    Button("-") { setVolume(-5) }.buttonStyle(RowButtonStyle()).focused($focus, equals: "vol-")
                    Button("+") { setVolume(5) }.buttonStyle(RowButtonStyle()).focused($focus, equals: "vol+")
                    Spacer()
                }.padding(.horizontal,18).padding(.vertical,10).background(Color.black.opacity(0.45)).clipShape(RoundedRectangle(cornerRadius: 14))
            }
        }
    }
    func infoRow(_ k: String, _ v: String) -> some View {
        HStack(alignment: .top, spacing: 18) {
            Text(k).font(.title3.weight(.medium)).foregroundStyle(TVTheme.secondary)
                .frame(width: 130, alignment: .leading)
            Text(v).font(.title3.weight(.semibold)).foregroundStyle(TVTheme.primary).lineLimit(3)
            Spacer()
        }.padding(.horizontal,18).padding(.vertical,10).background(Color.black.opacity(0.45)).clipShape(RoundedRectangle(cornerRadius: 14))
    }

    func preloadNeighbors() {
        let all = store.channels
        guard let i = all.firstIndex(where: { $0.name == channel.name }), all.count > 2 else { return }
        let urls = [all[(i + 1) % all.count], all[(i - 1 + all.count) % all.count]]
            .compactMap { $0.sources.first?.url }.filter { $0.absoluteString.contains(":8086/") }  // 只预热GOP，网络源预热无收益
        vlcHolder.view.preload(urls)
        // 2.1.5 相邻台截图预取入垫底缓存,上下换台同步上屏不黑
        let bucket = Int(Date().timeIntervalSince1970 / 60)
        frameCache.prefetch(all[(i + 1) % all.count].snapshotURL(bucket: bucket))
        frameCache.prefetch(all[(i - 1 + all.count) % all.count].snapshotURL(bucket: bucket))
    }
    // 2.2.0 P2：移除死代码 zapBanner/zapBannerCard（从未在 body 中渲染），
    // flashZap 简化为只唤出 OSD
    func flashZap() {
        flashOSD()
    }
    func switchChannel(_ delta: Int) {
        let all = store.channels
        guard let i = all.firstIndex(where: { $0.name == channel.name }), !all.isEmpty else { return }
        channel = all[(i + delta + all.count) % all.count]
        sourceIndex = 0; replayItem = nil; paused = false; osdPinned = false
        failover.reset()  // 换台重置接管状态
        refreshPadImage(for: channel)
        resetPlaybackState()
        applyVolume()  // 2.2.0 换台恢复该台记忆音量
        flashZap()  // 按键瞬间反馈目标台，不等首帧/OSD
    }
}
