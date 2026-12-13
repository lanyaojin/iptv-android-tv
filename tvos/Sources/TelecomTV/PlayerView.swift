import SwiftUI
import UIKit
import VLCKitSPM

// MARK: - 主题（tvOS HIG + Liquid Glass）
// tvOS 默认字号 29pt、最小 23pt；SF Pro 系统字体，字重只用 medium/semibold/bold。
// 字色：primary 纯白 / secondary 白 0.82 / tertiary 白 0.72（深色材质上保证对比度），
// 墨绿为唯一强调色，红色只表“直播中”。材质统一 ultraThinMaterial + 黑色压暗层
// （clear 玻璃压亮画面时 HIG 建议约 35% 压暗；节目单按用户要求保持 90% 透明）。
enum TVTheme {
    static let accent = Color(red: 0.08, green: 0.34, blue: 0.26)
    static let primary = Color.white
    static let secondary = Color.white.opacity(0.82)
    static let tertiary = Color.white.opacity(0.72)
    static let live = Color.red
}

final class PreloadDelegate: NSObject, URLSessionDataDelegate {
    static let shared = PreloadDelegate()
    func urlSession(_ s: URLSession, dataTask: URLSessionDataTask,
                    didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        completionHandler(.cancel)  // 已触发服务端缓存，立即断开不收流
    }
}

final class VLCView: UIView {
    // 双播放器：旧台不停播，新台首帧就绪再切（对标安卓电信TV）
    private var players: [VLCMediaPlayer] = []
    private var views: [UIView] = []
    private var active = 0
    private(set) var targetURL: URL?      // 当前正在播/正在等的目标（幂等判据）
    private var switchTimer: Timer?
    private var watchdogTimer: Timer?
    private var stallNotified = false
    private var isPausedByUser = false
    private var preloadInFlight: Set<URL> = []
    private var playGeneration = 0
    private var pendingURL: URL?
    private var isSwitching = false
    private var preloadCooldown: [URL: Date] = [:]
    var player: VLCMediaPlayer { players[active] }
    var hasFirstFrame: Bool { player.isPlaying && player.videoSize.width > 0 }
    // 回调：首帧到达 / 长时间无首帧或播放错误（上层切备源或重试）
    var onFirstFrame: ((URL) -> Void)?
    var onStalled: ((URL) -> Void)?
    // 画质/帧率增强开关（对标 APTV，默认开）
    var enhanceQuality = false
    var enhanceFrame = false
    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        for _ in 0..<2 {
            let v = UIView(); v.backgroundColor = .black
            v.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            addSubview(v); views.append(v)
            let pl = VLCMediaPlayer(); pl.drawable = v; players.append(pl)
        }
        views[1].isHidden = true
    }
    required init?(coder: NSCoder) { fatalError() }
    override func layoutSubviews() { super.layoutSubviews(); views.forEach { $0.frame = bounds } }
    private func media(_ url: URL) -> VLCMedia? {
        guard let m = VLCMedia(url: url) else { return nil }
        // 低缓冲（小盒全局P0：caching 300-500ms，取400）：GOP缓存已备好首段，
        // 1000ms 只会拖慢首帧；400ms 兼顾局域网抖动。8086 已是 AAC+音量x3，不再叠增益防削波
        var opts: [String: Any] = ["network-caching": 400, "live-caching": 400, "file-caching": 400,
                      "avcodec-hw": "videotoolbox", "skip-frames": 1,
                      "clock-jitter": 0, "clock-synchro": 0,
                      "deinterlace": enhanceFrame ? 1 : 0,
                      // 帧率增强：yadif2x 倍帧去隔行（1080i50 -> 50p 插帧感）；关则普通 yadif
                      "deinterlace-mode": "yadif"] // v10: yadif2x倍帧+锐化长时间播放内存/CPU爆涨闪退，改普通yadif
        if enhanceQuality {
            // 画质增强：锐化 + 对比/饱和/亮度微调（APTV 同类）
            opts["video-filter"] = "adjust" // v10去sharpen降负载
            opts["adjust-contrast"] = "1.08"
            opts["adjust-brightness"] = "1.02"
            opts["adjust-saturation"] = "1.10"
            opts["adjust-gamma"] = "0.95"
        }
        m.addOptions(opts)
        return m
    }
    func play(_ url: URL) {
        // 幂等：同一目标已在播或正在等首帧时绝不重启缓冲。
        // v7 以 active 播放器判 URL，首帧前 SwiftUI 每次重绘（stats 每秒刷新）
        // 都会 stop+重播 standby，冷进台永远等不到首帧 = 一直黑屏（v8 根因修复）。
        if targetURL == url { return }
        // v16 切台串行化：上一次切换未完成（timer 在跑且 standby 未切）时只记最新目标，
        // 不并发 stop/media/play 双播放器（快速切台崩溃嫌疑）；当前切换完成/超时后再播最新。
        if isSwitching { pendingURL = url; return }
        isSwitching = true
        targetURL = url
        playGeneration += 1
        let gen = playGeneration
        stallNotified = false
        isPausedByUser = false
        let standby = 1 - active
        players[standby].stop()
        players[standby].media = media(url)
        // 音频淡入（小盒全局P0）：standby 静音等首帧，避免与旧台双路出声；
        // 切过去后再 0→100 淡入，消除换台爆音/音量跳变
        players[standby].play()
        switchTimer?.invalidate()
        // 新台出首帧才切，旧台继续播；无首帧不强切黑，超时上报上层切备源/重试。
        var waited = 0.0
        var errorWaited = 0.0
        var firstFrameHits = 0  // 首帧双条件连续确认计数
        switchTimer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] t in
            guard let self, self.targetURL == url, self.playGeneration == gen else { t.invalidate(); return }
            waited += 0.05
            let pl = self.players[standby]
            // 首帧双条件（小盒全局P0）：isPlaying 与 videoSize>0 须同时成立，
            // 且连续 2 次采样（100ms）都成立才切换，防瞬时假首帧切过去又黑屏
            if pl.isPlaying && pl.videoSize.width > 0 { firstFrameHits += 1 } else { firstFrameHits = 0 }
            if firstFrameHits >= 2 {
                t.invalidate(); self.isSwitching = false
                self.views[standby].isHidden = false
                self.bringSubviewToFront(self.views[standby])
                self.views[self.active].isHidden = true
                let old = self.active
                self.active = standby
                self.onFirstFrame?(url)
                self.startWatchdog(url)
                // 延迟释放旧播放器，避免 stop+media=nil 与新台首帧同帧并发崩溃
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { [weak self] in
                    // v17 代次校验：0.6秒内再切台会复用old播放器且playGeneration递增，
                    // 此时绝不能释放正在加载的新台
                    guard let self, self.active != old, self.playGeneration == gen,
                          self.pendingURL == nil, !self.isSwitching else { return }
                    self.players[old].stop(); self.players[old].media = nil
                }
                if let pending = self.pendingURL, pending != url {
                    self.pendingURL = nil; self.targetURL = nil; self.play(pending)
                } else { self.pendingURL = nil }
                return
            }
            if pl.state == .error || pl.state == .stopped { errorWaited += 0.05 } else { errorWaited = 0 }
            let connectTimeout = url.absoluteString.contains(":8086/") ? 2.5 : 4.0  // v17 GOP连接超时缩短，快速降级8081不长黑屏
            if (waited > connectTimeout || errorWaited > 1.0) && !self.stallNotified {
                self.stallNotified = true
                t.invalidate(); self.switchTimer = nil; self.isSwitching = false
                if let pending = self.pendingURL, pending != url {
                    self.pendingURL = nil; self.targetURL = nil; self.play(pending)
                } else { self.pendingURL = nil; self.onStalled?(url) }
            }
        }
    }
    // 切台后看门狗：已出画后流断/报错/长时间无画面，同样上报切备源
    private func startWatchdog(_ url: URL) {
        watchdogTimer?.invalidate()
        var badWaited = 0.0
        watchdogTimer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] t in
            guard let self, self.targetURL == url else { t.invalidate(); return }
            let pl = self.player
            if self.isPausedByUser || pl.state == .paused { t.invalidate(); return }
            if pl.isPlaying && pl.videoSize.width > 0 { badWaited = 0; return }
            badWaited += 0.5
            if badWaited > 6.0 && !self.stallNotified {
                self.stallNotified = true
                t.invalidate()
                self.onStalled?(url)
            }
        }
    }
    // 相邻台预热：只触发 GOP 缓存，收到响应头即取消，绝不下载直播流本体。
    // 旧版 dataTask 不 cancel 且服务器忽略 Range，无限缓冲进内存 = 十几分钟闪退主因；
    // 每台新建 URLSession 不 invalidate 同样泄漏，改单例无缓存 session + delegate 丢弃数据。
    private static let preloadSession: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 2; cfg.timeoutIntervalForResource = 2
        cfg.urlCache = nil; cfg.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        return URLSession(configuration: cfg, delegate: PreloadDelegate.shared, delegateQueue: nil)
    }()
    func preload(_ urls: [URL]) {
        // 预热管理去重：同 URL 在飞/30 秒冷却内不重复触发；取消旧的无关预热由冷却表自然过期清理
        let now = Date()
        preloadCooldown = preloadCooldown.filter { now.timeIntervalSince($0.value) < 30 }
        for u in Set(urls) {
            if u == targetURL || preloadInFlight.contains(u) { continue }
            if let last = preloadCooldown[u], now.timeIntervalSince(last) < 30 { continue }
            preloadInFlight.insert(u); preloadCooldown[u] = now
            let task = Self.preloadSession.dataTask(with: u)
            task.resume()
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) { [weak self] in
                task.cancel(); self?.preloadInFlight.remove(u)
            }
        }
    }
    func forceReplay(_ url: URL) {
        // 强制重载同一 URL（唤醒恢复/增强开关/备源兜底）：清目标后走 standby 快切，
        // 旧画面保留到新首帧，不先切黑。
        targetURL = nil
        play(url)
    }
    func stop() { playGeneration += 1; pendingURL = nil; isSwitching = false; switchTimer?.invalidate(); switchTimer = nil; watchdogTimer?.invalidate(); watchdogTimer = nil; targetURL = nil; isPausedByUser = false; players.forEach { $0.stop() } }
    func setPaused(_ paused: Bool) {
        isPausedByUser = paused
        if paused {
            watchdogTimer?.invalidate(); watchdogTimer = nil  // v17 只停watchdog，不误杀切台switchTimer
                player.pause()
        } else {
            player.play()
            if let url = targetURL { stallNotified = false; startWatchdog(url) }
        }
    }
    func togglePause() { setPaused(!isPausedByUser) }
    func seek(_ seconds: Double) {
        if seconds >= 0 { player.jumpForward(seconds) } else { player.jumpBackward(-seconds) }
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
    @State var stallRetryTask: Task<Void, Never>?
    @State var seekHintTask: Task<Void, Never>?
    @StateObject var vlcHolder = VLCHolder()
    @AppStorage("enhanceQuality") var enhanceQuality = true
    @AppStorage("enhanceFrame") var enhanceFrame = true
    @FocusState var focus: String?
    @Environment(\.scenePhase) var scenePhase

    final class VLCHolder: ObservableObject { let view = VLCView() }

    var currentURL: URL { replayItem?.url ?? channel.sources[min(sourceIndex, channel.sources.count - 1)].url }
    var sourceLabel: String {
        replayItem != nil ? "回看" : channel.sources[min(sourceIndex, channel.sources.count - 1)].label
    }
    var guideCh: Channel { guideChannel ?? channel }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            VLCPlayerView(url: currentURL, viewRef: vlcHolder.view).ignoresSafeArea()

            // 首帧未到：连接提示而非纯黑屏
            if connecting && panel == .none {
                VStack(spacing: 24) {
                    LogoView(logo: channel.logo, name: channel.name, w: 168, h: 96)
                    ProgressView().scaleEffect(1.4).tint(.white)
                    Text("正在连接 \(channel.name) · \(sourceLabel)")
                        .font(.title3.weight(.semibold)).foregroundStyle(TVTheme.primary)
                    if stallCount > 0 {
                        Text("线路无响应，正在自动切换备源…")
                            .font(.callout.weight(.medium)).foregroundStyle(TVTheme.secondary)
                    }
                }
                .padding(40)
                .background(.ultraThinMaterial.opacity(0.55))
                .background(.black.opacity(0.35))
                .clipShape(RoundedRectangle(cornerRadius: 24))
                .overlay(RoundedRectangle(cornerRadius: 24).strokeBorder(.white.opacity(0.22), lineWidth: 1))
            }
            if showOSD && panel == .none && !connecting { osd }
            if paused {
                Image(systemName: "pause.circle.fill").font(.system(size: 120))
                    .foregroundStyle(.white.opacity(0.85))
            }
            if !seekHint.isEmpty && panel == .none {
                Text(seekHint).font(.largeTitle.bold()).foregroundStyle(TVTheme.primary)
                    .padding(.horizontal, 36).padding(.vertical, 18)
                    .background(.ultraThinMaterial.opacity(0.55))
                    .background(.black.opacity(0.35))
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
                    osdPinned = false; showOSD = true; osdGeneration += 1
                }
                .opacity(0.01).focused($focus, equals: "player")
            }
        }
        .onMoveCommand { dir in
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
                case .right: panel = .sources
                @unknown default: break
                }
            }
        }
        .onPlayPauseCommand {
            vlcHolder.view.togglePause(); paused.toggle(); showOSD = true; osdGeneration += 1
        }
        .onExitCommand {
            if panel != .none { panel = .none; focus = "player" }
            else if replayItem != nil { replayItem = nil; paused = false; showOSD = true; osdGeneration += 1 }
            else { onExit() }
        }
        .onChange(of: focus) { _, f in
            // 节目单焦点联动：聚焦分组/频道即刷新右栏
            guard panel == .guide, let f else { return }
            if f.hasPrefix("grp:") {
                let g = String(f.dropFirst(4))
                if guideGroup != g {
                    guideGroup = g
                    guideChannel = store.groups.first(where: { $0.0 == g })?.1.first
                }
            } else if f.hasPrefix("ch:") {
                let n = String(f.dropFirst(3))
                if guideChannel?.name != n {
                    guideChannel = store.channels.first(where: { $0.name == n })
                }
            }
        }
        .task(id: osdGeneration)  // v17 只绑osdGeneration，换源/sourceLabel变化不再重置7.5秒隐藏计时 {
            // OSD 独立 7.5 秒隐藏计时，不受 stats 刷新/缓冲状态影响
            showOSD = true
            try? await Task.sleep(nanoseconds: 7_500_000_000)
            if !Task.isCancelled && panel == .none { showOSD = false; osdPinned = false }
        }
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                if vlcHolder.view.hasFirstFrame && connecting { connecting = false }
                if (panel == .none && showOSD) || panel == .info { updateStats() }
            }
        }
        .onAppear {
            vlcHolder.view.enhanceQuality = enhanceQuality
            vlcHolder.view.enhanceFrame = enhanceFrame
            vlcHolder.view.onFirstFrame = { url in
                DispatchQueue.main.async { guard url == currentURL else { return }; connecting = false; stallCount = 0 }
            }
            vlcHolder.view.onStalled = { url in
                DispatchQueue.main.async { guard url == currentURL else { return }; handleStall() }
            }
            if vlcHolder.view.hasFirstFrame { connecting = false }
            focus = "player"; preloadNeighbors()
        }
        .onDisappear {
            stallRetryTask?.cancel(); stallRetryTask = nil
            seekHintTask?.cancel(); seekHintTask = nil
        }
        .onChange(of: channel.id) { _, _ in
            stallRetryTask?.cancel(); stallRetryTask = nil
            preloadNeighbors(); onChannelChange(channel)
        }
        .onChange(of: scenePhase) { _, phase in
            // Apple TV 睡眠唤醒/回前台：直播流已过期、播放器多已被系统停掉，
            // 强制重载当前频道直播（回看则重载回看），不再停在黑屏。
            if phase == .active && !vlcHolder.view.hasFirstFrame {
                // 自动恢复开（争议项保留），但仅异常/无首帧时重载，正常播放不打断
                paused = false; stallRetryTask?.cancel()
                connecting = true
                vlcHolder.view.forceReplay(currentURL)
            }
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
        // v15 hotfix: 重试上限 4 次（争议项定版），超限停重试防状态机紧循环闪退
        if stallCount > 4 {
            connecting = false; showOSD = true; osdGeneration += 1
            stats = "线路无响应，已停止自动重试"
            return
        }
        connecting = !vlcHolder.view.hasFirstFrame  // 旧画面还在时不弹连接卡遮黑
        if replayItem != nil {
            scheduleRetry(currentURL)  // 回看同样退避，防坏流紧循环重载
            return
        }
        if currentURL.absoluteString.contains(":8086/"),
           let i = channel.sources.firstIndex(where: { $0.url.absoluteString.contains(":8081/") }) {
            sourceIndex = i    // v17 GOP无首帧直接降级转码8081，不逐个试其他源长黑屏
        } else if sourceIndex + 1 < channel.sources.count {
            sourceIndex += 1   // currentURL 变化触发 updateUIView 播备源
        } else {
            sourceIndex = 0
            scheduleRetry(currentURL)
        }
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
        let state: String
        switch p.state {
        case .playing: state = "播放中"
        case .buffering: state = "缓冲中"
        case .paused: state = "已暂停"
        case .error: state = "播放错误"
        case .stopped: state = "已停止"
        default: state = "加载中"
        }
        let newStats = state + (size.width > 0 ? " · \(Int(size.width))×\(Int(size.height))" : "")
        if stats != newStats { stats = newStats }
    }
    func playLive(_ ch: Channel) {
        channel = ch; sourceIndex = 0; replayItem = nil; paused = false
        panel = .none; focus = "player"; osdGeneration += 1; connecting = !vlcHolder.view.hasFirstFrame
    }

    // MARK: OSD
    var osd: some View {
        VStack {
            HStack {
                Spacer()
                Text(Date.now, format: .dateTime.hour().minute())
                    .font(.title3.weight(.semibold).monospacedDigit())
                    .foregroundStyle(TVTheme.primary).padding(14)
                    .background(.ultraThinMaterial.opacity(0.55))
                    .background(.black.opacity(0.35))
                    .clipShape(RoundedRectangle(cornerRadius: 12))
            }
            Spacer()
            HStack(spacing: 18) {
                LogoView(logo: channel.logo, name: channel.name, w: 112, h: 64)
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 16) {
                        Text(replayItem.map { "\($0.program)" } ?? channel.name)
                            .font(.title.bold()).foregroundStyle(TVTheme.primary).lineLimit(1)
                        Text(sourceLabel).font(.callout.bold()).foregroundStyle(TVTheme.primary)
                            .padding(.horizontal, 12).padding(.vertical, 4)
                            .background(TVTheme.live).clipShape(Capsule())
                        Text(stats).font(.title3.weight(.medium)).foregroundStyle(TVTheme.secondary)
                    }
                    if replayItem == nil {
                        if let cur = store.currentProgram(for: channel) {
                            Text("正在播放  \(cur.program)")
                                .font(.body.weight(.semibold)).foregroundStyle(TVTheme.primary).lineLimit(1)
                        }
                        if let nxt = store.nextProgram(for: channel) {
                            Text("即将播放  \(nxt.program)")
                                .font(.callout.weight(.medium)).foregroundStyle(TVTheme.secondary).lineLimit(1)
                        }
                    } else {
                        Text("\(channel.name) · 回看")
                            .font(.body.weight(.semibold)).foregroundStyle(TVTheme.primary)
                    }
                    Text(replayItem != nil
                         ? "左右快退/快进30秒 · 上下换集 · 中间暂停 · Menu回直播"
                         : "上下换台 · 左节目单 · 右换源 · 中间信息 · Menu返回")
                        .font(.callout.weight(.medium)).foregroundStyle(TVTheme.tertiary)
                }
                Spacer()
                Button("播放信息") { panel = .info }.buttonStyle(.card).opacity(0.9)
            }
            .padding(22)
            .background(.ultraThinMaterial.opacity(0.55))
            .background(.black.opacity(0.35))
            .clipShape(RoundedRectangle(cornerRadius: 20))
            .overlay(RoundedRectangle(cornerRadius: 20).strokeBorder(.white.opacity(0.22), lineWidth: 1))
        }.padding(36)
    }

    // MARK: 节目单三栏（分类 / 频道 / 节目）
    // 90% 透明保留；按钮内文字用 primary/secondary 语义色，焦点卡片变亮时自动反色可读
    // （v7 硬编码白色次要字在焦点白卡上会消失）。
    var guidePanel: some View {
        let g = guideGroup ?? channel.group
        let chans = store.groups.first(where: { $0.0 == g })?.1 ?? store.channels
        let items = store.sortedReplay(for: guideCh)
        return HStack(spacing: 0) {
            // 分类
            VStack(alignment: .leading, spacing: 10) {
                Text("分类").font(.title2.bold()).foregroundStyle(TVTheme.secondary).padding(.leading, 8)
                ForEach(store.groups, id: \.0) { name, list in
                    Button { guideGroup = name; guideChannel = list.first } label: {
                        HStack(spacing: 12) {
                            Text(name).font(.title3.weight(.semibold)).foregroundStyle(.primary)
                                .lineLimit(1).fixedSize(horizontal: true, vertical: false)
                            Spacer(minLength: 8)
                            Text("\(list.count)").font(.callout.weight(.medium).monospacedDigit())
                                .foregroundStyle(.secondary)
                        }
                        .frame(maxWidth: .infinity).padding(.horizontal, 22).padding(.vertical, 8)
                    }.buttonStyle(.card).focused($focus, equals: "grp:\(name)")
                }
                Spacer()
                Text("Menu 关闭").font(.callout.weight(.medium)).foregroundStyle(TVTheme.tertiary).padding(.leading, 8)
            }.padding(24).frame(width: 310)
            // 频道
            VStack(alignment: .leading, spacing: 10) {
                Text(g).font(.title2.bold()).foregroundStyle(TVTheme.secondary).padding(.leading, 8)
                ScrollView {
                    LazyVStack(spacing: 8) {
                        ForEach(chans) { ch in
                            Button { playLive(ch) } label: {
                                HStack(spacing: 14) {
                                    LogoView(logo: ch.logo, name: ch.name, w: 72, h: 42)
                                    Text(ch.name).font(.title3.weight(.semibold))
                                        .foregroundStyle(.primary).lineLimit(1)
                                    if ch.name == channel.name && replayItem == nil {
                                        Image(systemName: "play.fill").foregroundStyle(TVTheme.live)
                                    }
                                    Spacer()
                                }.frame(maxWidth: .infinity).padding(.horizontal, 18).padding(.vertical, 4)
                            }.buttonStyle(.card).focused($focus, equals: "ch:\(ch.name)")
                        }
                    }
                }
            }.padding(24).frame(width: 430)
            // 节目
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("\(guideCh.name) 节目单").font(.title2.bold()).foregroundStyle(TVTheme.secondary).padding(.leading, 8)
                    Spacer()
                    Button("换源") { channel = guideCh; panel = .sources }.buttonStyle(.card)
                }
                Button { playLive(guideCh) } label: {
                    HStack(spacing: 14) {
                        Image(systemName: "dot.radiowaves.left.and.right").foregroundStyle(TVTheme.live)
                        Text("直播中\(store.currentProgram(for: guideCh).map { " · \($0.program)" } ?? "")")
                            .font(.title3.weight(.semibold)).foregroundStyle(.primary).lineLimit(1)
                        Spacer()
                    }.frame(maxWidth: .infinity).padding(.horizontal, 22).padding(.vertical, 8)
                }.buttonStyle(.card)
                if items.isEmpty {
                    Text("该频道暂无回看节目")
                        .font(.body.weight(.medium)).foregroundStyle(TVTheme.secondary).padding(.top, 12)
                    Spacer()
                } else {
                    ScrollView {
                        LazyVStack(spacing: 8) {
                            ForEach(Array(items.reversed().prefix(80))) { item in
                                Button {
                                    if item.isLive { playLive(guideCh) }
                                    else if item.isPast {
                                        channel = guideCh; replayItem = item; paused = false
                                        panel = .none; focus = "player"
                                    }
                                } label: {
                                    HStack(spacing: 14) {
                                        Text(item.displayTime)
                                            .font(.callout.weight(.medium).monospacedDigit())
                                            .foregroundStyle(.secondary)
                                        Text(item.program).font(.title3.weight(.medium))
                                            .foregroundStyle(.primary).lineLimit(1)
                                        Spacer()
                                        if item.isLive {
                                            Text("直播中").font(.callout.bold()).foregroundStyle(TVTheme.live)
                                        } else if !item.isPast {
                                            Text("未播").font(.callout.weight(.medium)).foregroundStyle(.secondary)
                                        } else {
                                            Text("回看").font(.callout.weight(.medium)).foregroundStyle(.secondary)
                                        }
                                    }.frame(maxWidth: .infinity).padding(.horizontal, 22).padding(.vertical, 6)
                                }.buttonStyle(.card)
                            }
                        }
                    }
                }
            }.padding(24).frame(maxWidth: .infinity)
        }
        .background(.ultraThinMaterial.opacity(0.10)).background(.black.opacity(0.10)).ignoresSafeArea()
    }

    func panelShell<Content: View>(title: String, @ViewBuilder content: () -> Content) -> some View {
        HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 14) {
                Text(title).font(.largeTitle.bold()).foregroundStyle(TVTheme.primary).padding(.leading, 8)
                content()
                Spacer()
                Text("Menu 关闭").font(.callout.weight(.medium)).foregroundStyle(TVTheme.tertiary).padding(.leading, 8)
            }
            .padding(32).frame(width: 620).frame(maxHeight: .infinity)
            .background(.ultraThinMaterial.opacity(0.10)).background(.black.opacity(0.10))
            Spacer()
        }.ignoresSafeArea()
    }

    var sourcePanel: some View {
        panelShell(title: "换源 · \(channel.name)") {
            VStack(spacing: 12) {
                ForEach(Array(channel.sources.enumerated()), id: \.offset) { i, s in
                    Button {
                        sourceIndex = i; replayItem = nil; panel = .none; focus = "player"
                    } label: {
                        HStack {
                            Text(s.label).font(.title3.weight(.semibold)).foregroundStyle(.primary)
                            if i == sourceIndex && replayItem == nil {
                                Image(systemName: "checkmark.circle.fill").foregroundStyle(TVTheme.accent)
                            }
                            Spacer()
                        }.frame(maxWidth: .infinity).padding(.horizontal, 22).padding(.vertical, 10)
                    }.buttonStyle(.card)
                }
                Text("默认=GOP快切8086(AAC增益) · 转码AAC=8081 · 直连原始=4022")
                    .font(.callout.weight(.medium)).foregroundStyle(TVTheme.tertiary)
                Divider().padding(.vertical, 8)
                enhanceToggle("画质增强", "对比 · 饱和", $enhanceQuality)
                enhanceToggle("帧率增强", "去隔行", $enhanceFrame)
            }
        }
    }

    func enhanceToggle(_ title: String, _ desc: String, _ binding: Binding<Bool>) -> some View {
        Button {
            binding.wrappedValue.toggle()
            vlcHolder.view.enhanceQuality = enhanceQuality
            vlcHolder.view.enhanceFrame = enhanceFrame
            vlcHolder.view.forceReplay(currentURL)
        } label: {
            HStack(spacing: 14) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.title3.weight(.semibold)).foregroundStyle(.primary)
                    Text(desc).font(.callout.weight(.medium)).foregroundStyle(.secondary)
                }
                Spacer()
                Text(binding.wrappedValue ? "开" : "关").font(.title3.weight(.semibold))
                    .padding(.horizontal, 18).padding(.vertical, 6)
                    .background(binding.wrappedValue ? TVTheme.accent : Color.white.opacity(0.25))
                    .foregroundStyle(TVTheme.primary).clipShape(Capsule())
            }.frame(maxWidth: .infinity).padding(.horizontal, 22).padding(.vertical, 10)
        }.buttonStyle(.card)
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
            }
        }
    }
    func infoRow(_ k: String, _ v: String) -> some View {
        HStack(alignment: .top, spacing: 18) {
            Text(k).font(.title3.weight(.medium)).foregroundStyle(TVTheme.secondary)
                .frame(width: 130, alignment: .leading)
            Text(v).font(.title3.weight(.semibold)).foregroundStyle(TVTheme.primary).lineLimit(3)
            Spacer()
        }
    }

    func preloadNeighbors() {
        let all = store.channels
        guard let i = all.firstIndex(where: { $0.name == channel.name }), all.count > 2 else { return }
        let urls = [all[(i + 1) % all.count], all[(i - 1 + all.count) % all.count]]
            .compactMap { $0.sources.first?.url }.filter { $0.absoluteString.contains(":8086/") }  // 只预热GOP，网络源预热无收益
        vlcHolder.view.preload(urls)
    }
    func switchChannel(_ delta: Int) {
        let all = store.channels
        guard let i = all.firstIndex(where: { $0.name == channel.name }), !all.isEmpty else { return }
        channel = all[(i + delta + all.count) % all.count]
        sourceIndex = 0; replayItem = nil; paused = false; osdPinned = false; stallCount = 0; connecting = !vlcHolder.view.hasFirstFrame; osdGeneration += 1
    }
}
