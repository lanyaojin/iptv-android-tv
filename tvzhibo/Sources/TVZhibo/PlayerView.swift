import SwiftUI
import UIKit
import AVFoundation
import VLCKitSPM

// MARK: - 主题（tvOS HIG + Liquid Glass）
enum TVTheme {
    static let accent = Color(red: 0.08, green: 0.34, blue: 0.26)
    static let accentBright = Color(red: 0.25, green: 0.78, blue: 0.58)
    static let primary = Color.white
    static let secondary = Color.white.opacity(0.82)
    static let tertiary = Color.white.opacity(0.72)
    static let live = Color(red: 0.32, green: 0.42, blue: 0.40)
    static let bg = Color(red: 0.07, green: 0.08, blue: 0.10)
    static let bgDeep = Color(red: 0.04, green: 0.05, blue: 0.07)
    static let cardBG = Color.white.opacity(0.07)
    static let rowBGFlat = Color.white.opacity(0.07)
    static let rowBGFlat2 = Color.white.opacity(0.18)
    enum Radius { static let panel: CGFloat = 32; static let hud: CGFloat = 24
                  static let card: CGFloat = 16; static let row: CGFloat = 14 }
    static let focusAnim = Animation.easeOut(duration: 0.14)
}

// MARK: - 双核播放层（0.1.3）
// 根因修复：KSPlayer 2.3.4 的 FFmpeg/Metal 核在 tvOS 27.3 首帧闪退
// （电信TV 2.2.0、电视直播 0.2.0 实证；VLCKit 版 2.1.1 正常）。
// 本版彻底移除 KSPlayer，改 AVPlayer+VLCKit 双核：
//   HLS（.m3u8，含 1905）→ AVPlayer 原生硬解；
//   电信 MPEG-TS（GOP8086/转码8081/直连4022/回看）→ VLCKit（2.1.1 已实证逻辑）。
// 双核抽象借鉴 Leplayer（leisurehuang/Leplayer，MIT，见 NOTICE）：
// 按格式自动选核 + 设置手动覆盖，统一 play/pause/seek/首帧/断流回调接口。
// VLCKit 几何沿用 2.1.1 实证方案：每次切台整组换 player+drawable（stop 状态下
// 绑定）、首帧后全屏 bounds 几何重申，防 CCTV11 相邻台缩一档；播放中不换 drawable。
enum EngineKind { case av, vlc }
enum PlayStateShim { case playing, buffering, paused, error, stopped, loading }
struct PlayerShim { var videoSize: CGSize; var state: PlayStateShim }

final class VLCView: UIView {
    // VLCKit 侧
    private var vlcPlayer: VLCMediaPlayer?
    private var previousVLC: VLCMediaPlayer?
    private var videoView: UIView?
    private var lastAppliedAspectMode: AspectMode?
    // AVPlayer 侧
    private var avPlayer: AVPlayer?
    private var avLayer: AVPlayerLayer?
    private var avItem: AVPlayerItem?

    private(set) var targetURL: URL?
    private(set) var engine: EngineKind = .vlc
    private var switchTimer: Timer?
    private var watchdogTimer: Timer?
    private var stallNotified = false
    private var isPausedByUser = false
    private var playGeneration = 0
    private var firstFrameGen = -1
    var hasFirstFrame: Bool { firstFrameGen == playGeneration && playGeneration > 0 }
    var onFirstFrame: ((URL) -> Void)?
    var onStalled: ((URL) -> Void)?
    var enhanceQuality = false
    var enhanceFrame = false
    var aspectMode: AspectMode = .original

    var player: PlayerShim {
        switch engine {
        case .vlc:
            guard let p = vlcPlayer else { return PlayerShim(videoSize: .zero, state: .loading) }
            // 只用 2.1.1 已实证的 VLCKit 4 alpha 状态值，避免枚举差异编译失败
            let st: PlayStateShim
            if p.state == .playing { st = isPausedByUser ? .paused : .playing }
            else if p.state == .buffering { st = .buffering }
            else if p.state == .paused { st = .paused }
            else if p.state == .error { st = .error }
            else if p.state == .stopped { st = .stopped }
            else { st = .loading }
            return PlayerShim(videoSize: p.videoSize, state: st)
        case .av:
            guard let p = avPlayer, let item = avItem else { return PlayerShim(videoSize: .zero, state: .loading) }
            let st: PlayStateShim
            if item.status == .failed { st = .error }
            else if isPausedByUser { st = .paused }
            else if p.timeControlStatus == .playing { st = .playing }
            else if item.status == .readyToPlay { st = .buffering }
            else { st = .loading }
            return PlayerShim(videoSize: item.presentationSize, state: st)
        }
    }

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
    }
    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        videoView?.frame = bounds
        if let videoView {
            for sub in videoView.subviews where sub.frame != videoView.bounds {
                sub.frame = videoView.bounds
                sub.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            }
        }
        avLayer?.frame = bounds
    }

    func applyAspectMode() {
        // AVPlayer：videoGravity 直接映射，几何无状态
        if let avLayer {
            switch aspectMode {
            case .original: avLayer.videoGravity = .resizeAspect
            case .stretch, .force169: avLayer.videoGravity = .resize
            case .cropFill: avLayer.videoGravity = .resizeAspectFill
            }
            avLayer.frame = bounds
        }
        // VLCKit：去重三连写（2.1.1 实证，同模式只写一次）
        guard let p = vlcPlayer, lastAppliedAspectMode != aspectMode else {
            videoView?.frame = bounds; return
        }
        lastAppliedAspectMode = aspectMode
        switch aspectMode {
        case .original:
            p.videoAspectRatio = nil
            p.setCropRatioWithNumerator(0, denominator: 0)
        case .stretch, .force169:
            p.setCropRatioWithNumerator(0, denominator: 0)
            p.videoAspectRatio = "16:9"
        case .cropFill:
            p.videoAspectRatio = nil
            p.setCropRatioWithNumerator(16, denominator: 9)
        }
        p.scaleFactor = 0
        videoView?.frame = bounds
    }

    // 2.1.1 几何重申：首帧后校正 drawable/vout 子视图到全屏并重写几何参数，
    // 0.3s/0.8s 再各一次覆盖 vout 迟到创建；不换 drawable、不 stop。
    private func forceGeometryReassert(gen: Int) {
        guard engine == .vlc, gen == playGeneration, let videoView else { return }
        let full = bounds.width > 0 ? bounds : (window?.bounds ?? UIScreen.main.bounds)
        frame = full
        videoView.frame = full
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
                guard let self, gen == self.playGeneration, self.engine == .vlc,
                      let vv = self.videoView else { return }
                let f = self.bounds.width > 0 ? self.bounds : full
                vv.frame = f
                for sub in vv.subviews {
                    sub.frame = vv.bounds
                    sub.autoresizingMask = [.flexibleWidth, .flexibleHeight]
                }
                self.lastAppliedAspectMode = nil
                self.applyAspectMode()
                vv.frame = f
                self.setNeedsLayout(); self.layoutIfNeeded()
            }
        }
    }

    private func selectEngine(_ url: URL) -> EngineKind {
        let mode = UserDefaults.standard.string(forKey: "coreMode") ?? "auto"
        switch mode {
        case "av": return .av
        case "vlc", "me": return .vlc  // "me" 为 0.2.0 旧值（FFmpeg），迁移为 VLCKit
        default:
            return url.absoluteString.lowercased().contains(".m3u8") ? .av : .vlc
        }
    }

    private func teardownEngines() {
        vlcPlayer?.stop(); vlcPlayer = nil
        previousVLC = nil
        videoView?.removeFromSuperview(); videoView = nil
        avPlayer?.pause(); avPlayer?.replaceCurrentItem(with: nil)
        avPlayer = nil; avItem = nil
        avLayer?.removeFromSuperlayer(); avLayer = nil
    }

    private func vlcMedia(_ url: URL) -> VLCMedia? {
        guard let m = VLCMedia(url: url) else { return nil }
        var opts: [String: Any] = ["network-caching": 250, "live-caching": 250, "file-caching": 250,
                      "avcodec-hw": "videotoolbox", "skip-frames": 1,
                      "clock-jitter": 0, "clock-synchro": 0,
                      "deinterlace": enhanceFrame ? 1 : 0,
                      "deinterlace-mode": "yadif"]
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
        if targetURL == url && (vlcPlayer != nil || avPlayer != nil) { return }
        targetURL = url
        playGeneration += 1
        let gen = playGeneration
        stallNotified = false
        isPausedByUser = false
        switchTimer?.invalidate(); switchTimer = nil
        watchdogTimer?.invalidate(); watchdogTimer = nil
        engine = selectEngine(url)
        switch engine {
        case .vlc:
            // 停 AV 侧；VLC 整组替换（旧 player 保留到首帧后释放防 dealloc 时序问题）
            avPlayer?.pause(); avPlayer?.replaceCurrentItem(with: nil)
            avPlayer = nil; avItem = nil
            avLayer?.removeFromSuperlayer(); avLayer = nil
            vlcPlayer?.stop()
            previousVLC = vlcPlayer
            let newView = UIView()
            newView.backgroundColor = .black
            newView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            newView.contentMode = .scaleAspectFit
            newView.frame = bounds
            videoView?.removeFromSuperview()
            videoView = newView
            addSubview(newView)
            let p = VLCMediaPlayer()
            p.drawable = newView
            vlcPlayer = p
            lastAppliedAspectMode = nil
            applyAspectMode()
            newView.frame = bounds
            p.media = vlcMedia(url)
            p.play()
        case .av:
            vlcPlayer?.stop(); vlcPlayer = nil; previousVLC = nil
            videoView?.removeFromSuperview(); videoView = nil
            avLayer?.removeFromSuperlayer()
            let item = AVPlayerItem(url: url)
            item.preferredForwardBufferDuration = 1.0
            let p = AVPlayer(playerItem: item)
            p.automaticallyWaitsToMinimizeStalling = true
            let layer = AVPlayerLayer(player: p)
            layer.frame = bounds
            layer.backgroundColor = UIColor.black.cgColor
            self.layer.addSublayer(layer)
            avPlayer = p; avItem = item; avLayer = layer
            applyAspectMode()
            p.play()
        }
        startSwitchTimer(url, gen: gen)
    }

    private func isPlayingNow() -> (playing: Bool, size: CGSize, failed: Bool) {
        switch engine {
        case .vlc:
            guard let p = vlcPlayer else { return (false, .zero, false) }
            return (p.isPlaying, p.videoSize, p.state == .error || p.state == .stopped)
        case .av:
            guard let p = avPlayer, let item = avItem else { return (false, .zero, false) }
            return (p.timeControlStatus == .playing, item.presentationSize, item.status == .failed)
        }
    }

    private func startSwitchTimer(_ url: URL, gen: Int) {
        var waited = 0.0
        var errorWaited = 0.0
        var firstFrameHits = 0
        switchTimer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] t in
            guard let self, self.targetURL == url, self.playGeneration == gen else { t.invalidate(); return }
            waited += 0.05
            let s = self.isPlayingNow()
            // 首帧防假阳性：至少 0.35s 且连续 3 次采样 playing+有尺寸
            if waited >= 0.35 && s.playing && s.size.width > 0 { firstFrameHits += 1 } else { firstFrameHits = 0 }
            if firstFrameHits >= 3 {
                t.invalidate(); self.switchTimer = nil
                self.firstFrameGen = gen
                self.previousVLC = nil
                self.forceGeometryReassert(gen: gen)
                self.onFirstFrame?(url)
                self.startWatchdog(url, gen: gen)
                return
            }
            if s.failed { errorWaited += 0.05 } else { errorWaited = 0 }
            let connectTimeout = url.absoluteString.contains(":8086/") ? 2.5 : 4.0
            if (waited > connectTimeout || errorWaited > 1.0) && !self.stallNotified {
                self.stallNotified = true
                t.invalidate(); self.switchTimer = nil
                self.onStalled?(url)
            }
        }
    }

    // 断流看门狗（设计参考 Telly-johnpc）：首帧后持续采样活性，
    // 连续约 6s 无 playing+尺寸判定断流，交上层备源/退避重试。
    private func startWatchdog(_ url: URL, gen: Int) {
        watchdogTimer?.invalidate()
        var badWaited = 0.0
        watchdogTimer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] t in
            guard let self, self.targetURL == url, self.playGeneration == gen else { t.invalidate(); return }
            if self.isPausedByUser { t.invalidate(); return }
            let s = self.isPlayingNow()
            if s.playing && s.size.width > 0 { badWaited = 0; return }
            badWaited += 0.5
            if badWaited > 6.0 && !self.stallNotified {
                self.stallNotified = true
                t.invalidate(); self.watchdogTimer = nil
                self.onStalled?(url)
            }
        }
    }

    // 相邻预热：只预热服务端 GOP 缓存，不解码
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
    func forceReplay(_ url: URL) { targetURL = nil; play(url) }
    func stop() {
        playGeneration += 1
        switchTimer?.invalidate(); switchTimer = nil
        watchdogTimer?.invalidate(); watchdogTimer = nil
        targetURL = nil; isPausedByUser = false
        lastAppliedAspectMode = nil
        teardownEngines()
    }
    func setPaused(_ paused: Bool) {
        isPausedByUser = paused
        if paused {
            watchdogTimer?.invalidate(); watchdogTimer = nil
            vlcPlayer?.pause(); avPlayer?.pause()
        } else {
            vlcPlayer?.play(); avPlayer?.play()
            if let url = targetURL { stallNotified = false; startWatchdog(url, gen: playGeneration) }
        }
    }
    func togglePause() { setPaused(!isPausedByUser) }
    func seek(_ seconds: Double) {
        switch engine {
        case .vlc:
            if seconds >= 0 { vlcPlayer?.jumpForward(seconds) } else { vlcPlayer?.jumpBackward(-seconds) }
        case .av:
            guard let p = avPlayer else { return }
            let cur = CMTimeGetSeconds(p.currentTime())
            guard cur.isFinite else { return }
            p.seek(to: CMTime(seconds: max(0, cur + seconds), preferredTimescale: 600))
        }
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
    @State var lastFrameURL: URL?
    @State var bufferingStreak = 0
    @State var stallRetryTask: Task<Void, Never>?
    @State var seekHintTask: Task<Void, Never>?
    @State var osdHideTask: Task<Void, Never>?
    @State var showZap = false
    @State var zapTask: Task<Void, Never>?
    @State var connectingSince = Date()
    @State var connectingTick = 0
    @State var sameSourceRetried = false
    @StateObject var vlcHolder = VLCHolder()
    @AppStorage("enhanceQualityV2") var enhanceQuality = false  // 2.1.0 S2：adjust 默认关（破坏 VideoToolbox 零拷贝），换 key 使旧默认开失效，用户可手动开
    @AppStorage("enhanceFrameV2") var enhanceFrame = false
    @AppStorage("aspectMode") var aspectModeRaw = AspectMode.original.rawValue
    var aspectMode: AspectMode { AspectMode(rawValue: aspectModeRaw) ?? .original }
    @FocusState var focus: String?
    @Environment(\.scenePhase) var scenePhase

    final class VLCHolder: ObservableObject { let view = VLCView() }

    var currentURL: URL { replayItem?.url ?? channel.sources[min(sourceIndex, channel.sources.count - 1)].url }
    var sourceLabel: String {
        replayItem != nil ? "回看" : channel.sources[min(sourceIndex, channel.sources.count - 1)].label
    }
    var guideCh: Channel { guideChannel ?? channel }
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

            // v19 最后一帧遮黑：单播放器切台 stop 后黑屏，用上一台/当前台最新截图全屏垫底
            if connecting, let frame = lastFrameURL ?? channel.snapshotURL(bucket: Int(Date().timeIntervalSince1970 / 60)) {
                AsyncImage(url: frame) { phase in
                    if let img = phase.image { img.resizable().scaledToFill() } else { Color.clear }
                }.ignoresSafeArea()  // 0.2.0 快照未到不盖黑底遮住已出画面
            }
            // 2.0 zap 横幅（移植 Nuvio PlayerLiveZapBanner）：换台按键瞬间弹
            // 目标台，停留 3.5s 淡出；底部 OSD 保留给 select 唤出。
            if showZap && panel == .none && replayItem == nil { zapBanner }
            // 首帧未到：连接提示而非纯黑屏。2.0 缓冲提示 1.25s 门槛
            // （借鉴 Nuvio 分级延迟上屏），短暂抖动不弹提示打扰观看。
            if connecting && panel == .none && Date().timeIntervalSince(connectingSince) > 0.8 {
                VStack(spacing: 24) {
                    LogoView(logo: channel.logo, name: channel.name, w: 168, h: 96)
                    ProgressView().scaleEffect(1.4).tint(.white)
                    Text("正在连接 \(channel.name)")
                        .font(.title3.weight(.semibold)).foregroundStyle(TVTheme.primary)
                    if stallCount > 0 {
                        Text("线路无响应，正在自动切换备源…")
                            .font(.callout.weight(.medium)).foregroundStyle(TVTheme.secondary)
                    }
                }
                .padding(40)
                .background(.thinMaterial.opacity(0.92))
                .background(.black.opacity(0.62))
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
                    // 焦点恢复（借鉴 Nuvio）：打开面板焦点落当前频道
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { focus = "ch:\(channel.name)" }
                case .right: withAnimation(.spring(response: 0.38, dampingFraction: 0.86)) { panel = .sources }
                @unknown default: break
                }
            }
        }
        .onPlayPauseCommand {
            vlcHolder.view.togglePause(); paused.toggle(); flashOSD()
        }
        .onExitCommand {
            if panel != .none { withAnimation(.spring(response: 0.32, dampingFraction: 0.88)) { panel = .none }; focus = "player" }
            else if replayItem != nil { replayItem = nil; paused = false; flashOSD() }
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
        .task {
            var n = 0
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 500_000_000)
                n += 1
                if vlcHolder.view.hasFirstFrame && connecting { connecting = false }
                if connecting { connectingTick += 1 }  // 驱动 1.25s 门槛到时上屏
                if n % 4 == 0, (panel == .none && showOSD) || panel == .info { updateStats() }
            }
        }
        .onAppear {
            vlcHolder.view.enhanceQuality = enhanceQuality
            vlcHolder.view.enhanceFrame = enhanceFrame
            vlcHolder.view.aspectMode = aspectMode
            vlcHolder.view.applyAspectMode()
            vlcHolder.view.onFirstFrame = { url in
                DispatchQueue.main.async { guard url == currentURL else { return }; connecting = false; stallCount = 0; sameSourceRetried = false; bufferingStreak = 0; lastFrameURL = channel.snapshotURL(bucket: Int(Date().timeIntervalSince1970 / 60)); if showZap { flashZap() } }
            }
            vlcHolder.view.onStalled = { url in
                DispatchQueue.main.async { guard url == currentURL else { return }; handleStall() }
            }
            if vlcHolder.view.hasFirstFrame { connecting = false }
            focus = "player"; flashOSD(); preloadNeighbors()
        }
        .onDisappear {
            stallRetryTask?.cancel(); stallRetryTask = nil
            seekHintTask?.cancel(); seekHintTask = nil
            osdHideTask?.cancel(); osdHideTask = nil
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
        // v15 hotfix: 重试上限 4 次（争议项定版），超限停重试防状态机紧循环闪退
        if stallCount > 4 {
            connecting = false; flashOSD()
            stats = "线路无响应，已停止自动重试"
            return
        }
        connecting = !vlcHolder.view.hasFirstFrame  // 旧画面还在时不弹连接卡遮黑
        // 2.0 同源先重试一次（借鉴 Nuvio）：组播瞬时抖动常见，
        // 直接降级浪费 GOP 快切；重试仍败再走降级/备源。退避保留防打爆 PVE。
        // 2.1.0 S3：8086 无首帧直接降级 8081（下方分支），不再先同源重试，
        // 使降级实际耗时≈2.5s 而非重试一轮后约 5s。非 8086 源保留同源重试一次。
        if replayItem == nil && !sameSourceRetried && !currentURL.absoluteString.contains(":8086/") {
            sameSourceRetried = true
            vlcHolder.view.forceReplay(currentURL)
            return
        }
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
    func playLive(_ ch: Channel) {
        channel = ch; sourceIndex = 0; replayItem = nil; paused = false
        panel = .none; focus = "player"; flashOSD(); connecting = true
    }

    // MARK: OSD
    var osd: some View {
        VStack {
            HStack {
                Spacer()
                Text(Date.now, format: .dateTime.hour().minute())
                    .font(.title3.weight(.semibold).monospacedDigit())
                    .foregroundStyle(TVTheme.primary).padding(14)
                    .background(.ultraThinMaterial.opacity(0.45))
                    .background(.black.opacity(0.38))
                    .clipShape(RoundedRectangle(cornerRadius: 12))
            }.padding(36)
            Spacer()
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
    }

    // MARK: 节目单三栏（分类 / 频道 / 节目）
    // 90% 透明保留；按钮内文字用 primary/secondary 语义色，焦点卡片变亮时自动反色可读
    // （v7 硬编码白色次要字在焦点白卡上会消失）。
    var guidePanel: some View {
        let g = guideGroup ?? channel.group
        let chans = store.groups.first(where: { $0.0 == g })?.1 ?? store.channels
        // 2.0.7 子菜单协调（CCTV4K/5/5+ 实测）：节目单含 0 时长条目
        // （13:11-13:11 宣传片等）与同起止重复条目，逐行占位使行距忽大忽小、
        // 与频道列不对齐。过滤 <60 秒非直播条目并按起止+节目名去重，
        // 三栏行高改固定值（分类64/频道96/节目52），不再 minHeight+padding 叠加漂移。
        var seenItemKeys = Set<String>()
        let allItems = store.sortedReplay(for: guideCh).filter { item in
            if let a = item.start, let b = item.end, b.timeIntervalSince(a) < 60, !item.isLive { return false }
            let k = "\(item.start?.timeIntervalSince1970 ?? 0)|\(item.end?.timeIntervalSince1970 ?? 0)|\(item.program)"
            return seenItemKeys.insert(k).inserted
        }
        // 1.2.6 节目单正序：旧版 reversed() 倒序，服务端补了未来1天后
        // 明天节目顶最前全标未播。改正序并以直播节目为中心开窗：
        // 前40条回看 + 直播中 + 后24条未播，打开即定位直播行。
        let liveIdx = allItems.firstIndex(where: \.isLive)
            ?? allItems.firstIndex(where: { !$0.isPast }) ?? max(allItems.count - 1, 0)
        let items: [ReplayItem] = allItems.isEmpty ? [] :
            Array(allItems[max(0, liveIdx - 40)..<min(allItems.count, liveIdx + 25)])
        let liveID = allItems.indices.contains(liveIdx) ? allItems[liveIdx].id : nil
        return ZStack {
            Color.clear.background(.ultraThinMaterial.opacity(0.10)).background(.black.opacity(0.08)).ignoresSafeArea()  // 2.0.3 恢复2.0.0玻璃透明（2.0.1压暗系误改，用户未要求），只保留贴边放大
          HStack(spacing: 16) {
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
            // 节目
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("\(guideCh.name) 节目单").font(.title3.bold()).foregroundStyle(TVTheme.primary).padding(.horizontal,16).padding(.vertical,6).background(Color.black.opacity(0.5)).clipShape(Capsule())
                    Spacer()
                    Button("换源") { channel = guideCh; withAnimation(.spring(response: 0.38, dampingFraction: 0.86)) { panel = .sources } }.buttonStyle(RowButtonStyle())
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
                                        channel = guideCh; replayItem = item; paused = false
                                        panel = .none; focus = "player"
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
                                    }.frame(maxWidth: .infinity).frame(height: 52).padding(.horizontal, 20).background(rowGlass("rp:\(item.id)")).clipShape(RoundedRectangle(cornerRadius: 14))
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
          // 1.2.6 排版修复：内容收进安全区（旧版 ignoresSafeArea 贴边溢出、
          // 焦点框出界、右列贴边），背景单独全屏。
          .padding(.horizontal, 16).padding(.vertical, 16)  // 2.0.1 边距约1/3贴边+整体放大（用户19:50定调）：弃安全区叠加（原有效边距约90+），显式24贴边且不裁切
          .frame(maxWidth: .infinity, maxHeight: .infinity)
          .ignoresSafeArea()
          .transaction { $0.animation = nil }  // 2.0.1 关隐式动画：滚动/焦点移动时行位移动画与直播字幕错位叠字
        }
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
    func sourceShortLabel(_ label: String) -> String {
        switch label {
        case "GOP快切": return "快切"
        case "默认", "HD", "4K": return "高清"
        case "HD·备": return "高清备"
        case "SD": return "标清"
        case "直连原始": return "直连"
        default: return label
        }
    }
    var sourcePanel: some View {
        VStack {
            HStack {
                Spacer()
                VStack(alignment: .leading, spacing: 16) {
                    Text("换源 · \(channel.name)")
                        .font(.title3.bold()).foregroundStyle(TVTheme.primary)
                        .padding(.horizontal, 16).padding(.vertical, 6)
                        .background(Color.black.opacity(0.5)).clipShape(Capsule())
                    // 2.0.7 整组弹出：弃 LazyVGrid（胶囊逐个物化、直接出现不协调），
                    // 改急切 HStack 分行，整块面板作为一个整体从右上角缩放弹出。
                    VStack(spacing: 12) {
                      ForEach(Array(stride(from: 0, to: channel.sources.count, by: 3)), id: \.self) { rowStart in
                        HStack(spacing: 12) {
                        ForEach(Array(channel.sources.enumerated().dropFirst(rowStart).prefix(3)), id: \.offset) { i, src in
                            Button {
                                sourceIndex = i; replayItem = nil
                                withAnimation(.spring(response: 0.32, dampingFraction: 0.88)) { panel = .none }
                                focus = "player"
                            } label: {
                                HStack(spacing: 8) {
                                    Text(sourceShortLabel(src.label))
                                        .font(.callout.weight(.semibold))
                                        .foregroundStyle(rowFG("src:\(i)")).lineLimit(1)
                                    if i == sourceIndex && replayItem == nil {
                                        Image(systemName: "checkmark.circle.fill").foregroundStyle(TVTheme.accent)
                                    }
                                }
                                .frame(width: 197, height: 52)  // 2.0.7 胶囊等宽，末行不拉伸
                                .padding(.horizontal, 6)
                                .background(rowGlass("src:\(i)"))
                                .clipShape(Capsule())
                            }.buttonStyle(RowButtonStyle()).focused($focus, equals: "src:\(i)")
                        }
                        }
                      }
                    }
                    Divider()
                    // 2.0.8 画面比例四档：原始（黑边）/拉伸全屏/裁剪填充/16:9，
                    // 即时生效不重播；标清 4:3 台（如 CCTV11）选拉伸或裁剪可全屏。
                    VStack(alignment: .leading, spacing: 10) {
                        Text("画面比例").font(.callout.weight(.semibold)).foregroundStyle(TVTheme.primary)
                        HStack(spacing: 12) {
                            ForEach(AspectMode.allCases, id: \.rawValue) { mode in
                                Button {
                                    aspectModeRaw = mode.rawValue
                                    vlcHolder.view.aspectMode = mode
                                    vlcHolder.view.applyAspectMode()
                                } label: {
                                    HStack(spacing: 6) {
                                        Text(mode.label).font(.callout.weight(.semibold))
                                            .foregroundStyle(rowFG("asp:\(mode.rawValue)")).lineLimit(1)
                                        if aspectMode == mode {
                                            Image(systemName: "checkmark.circle.fill").foregroundStyle(TVTheme.accent)
                                        }
                                    }
                                    .frame(width: 143, height: 52)
                                    .background(rowGlass("asp:\(mode.rawValue)"))
                                    .clipShape(Capsule())
                                }.buttonStyle(RowButtonStyle()).focused($focus, equals: "asp:\(mode.rawValue)")
                            }
                        }
                    }
                    coreModePicker
                    enhanceToggle("画质增强", "对比 · 饱和", $enhanceQuality)
                    enhanceToggle("帧率增强", "去隔行", $enhanceFrame)
                }
                .padding(22).frame(width: 660)
                .background(.ultraThinMaterial.opacity(0.45)).background(.black.opacity(0.55))
                .clipShape(RoundedRectangle(cornerRadius: 24))
                .overlay(RoundedRectangle(cornerRadius: 24).strokeBorder(.white.opacity(0.18), lineWidth: 1))
                .shadow(color: .black.opacity(0.45), radius: 24, y: 10)
            }
            Spacer()
        }
        .padding(.horizontal, 36).padding(.top, 36).ignoresSafeArea()
        .transition(.scale(scale: 0.90, anchor: .topTrailing).combined(with: .opacity))
    }

    @AppStorage("coreMode") var coreModeRaw = "auto"
    var coreModePicker: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("播放内核").font(.callout.weight(.semibold)).foregroundStyle(TVTheme.primary)
            HStack(spacing: 12) {
                ForEach([("auto","自动"),("vlc","VLCKit"),("av","原生")], id: \.0) { mode, label in
                    Button { coreModeRaw = mode; vlcHolder.view.forceReplay(currentURL) } label: {
                        HStack(spacing: 6) {
                            Text(label).font(.callout.weight(.semibold)).foregroundStyle(rowFG("core:\(mode)")).lineLimit(1)
                            if coreModeRaw == mode { Image(systemName: "checkmark.circle.fill").foregroundStyle(TVTheme.accent) }
                        }.frame(width: 170, height: 52).background(rowGlass("core:\(mode)")).clipShape(Capsule())
                    }.buttonStyle(RowButtonStyle()).focused($focus, equals: "core:\(mode)")
                }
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
                    Text(title).font(.callout.weight(.semibold)).foregroundStyle(rowFG("tog:\(title)"))
                    Text(desc).font(.callout.weight(.medium)).foregroundStyle(rowFG2("tog:\(title)"))
                }
                Spacer()
                Text(binding.wrappedValue ? "开" : "关").font(.callout.weight(.semibold))
                    .padding(.horizontal, 18).padding(.vertical, 6)
                    .background(binding.wrappedValue ? TVTheme.accent : Color.white.opacity(0.25))
                    .foregroundStyle(TVTheme.primary).clipShape(Capsule())
            }.frame(maxWidth: .infinity).padding(.horizontal, 22).padding(.vertical, 10).background(rowBG("tog:\(title)")).clipShape(RoundedRectangle(cornerRadius: 14))
        }.buttonStyle(RowButtonStyle()).focused($focus, equals: "tog:\(title)")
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
        }.padding(.horizontal,18).padding(.vertical,10).background(Color.black.opacity(0.45)).clipShape(RoundedRectangle(cornerRadius: 14))
    }

    func preloadNeighbors() {
        let all = store.channels
        guard let i = all.firstIndex(where: { $0.name == channel.name }), all.count > 2 else { return }
        let urls = [all[(i + 1) % all.count], all[(i - 1 + all.count) % all.count]]
            .compactMap { $0.sources.first?.url }.filter { $0.absoluteString.contains(":8086/") }  // 只预热GOP，网络源预热无收益
        vlcHolder.view.preload(urls)
    }
    // zap 横幅：顶部居中最大宽 680、圆角 24、黑45%+玻璃（Nuvio 数值）
    var zapBanner: some View {
        VStack {
            HStack(spacing: 18) {
                LogoView(logo: channel.logo, name: channel.name, w: 96, h: 64)
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 14) {
                        Text(channel.name).font(.system(size: 30, weight: .bold))
                            .foregroundStyle(TVTheme.primary).lineLimit(1)
                        if LibraryStore.shared.isFavorite(channel.name) {
                            Image(systemName: "star.fill").foregroundStyle(.yellow)
                        }
                    }
                    if let cur = store.currentProgram(for: channel) {
                        Text("\(cur.program)  \(cur.timeRange)")
                            .font(.system(size: 22, weight: .medium))
                            .foregroundStyle(TVTheme.secondary).lineLimit(1)
                        if let p = cur.progress { ProgressBar(value: p).frame(width: 340) }
                    }
                    if let nxt = store.nextProgram(for: channel) {
                        Text("接下来 \(nxt.program) \(ReplayItem.fmt2.string(from: nxt.start ?? Date()))")
                            .font(.system(size: 19)).foregroundStyle(TVTheme.tertiary).lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(24).frame(maxWidth: 680)
            .background(.ultraThinMaterial.opacity(0.55))
            .background(.black.opacity(0.45))
            .clipShape(RoundedRectangle(cornerRadius: TVTheme.Radius.hud))
            .overlay(RoundedRectangle(cornerRadius: TVTheme.Radius.hud)
                .strokeBorder(.white.opacity(0.20), lineWidth: 1))
            Spacer()
        }.padding(.top, 44)
        .transition(.opacity)
    }
    func flashZap() {
        withAnimation(.easeOut(duration: 0.18)) { showZap = true }
        zapTask?.cancel()
        zapTask = Task {
            try? await Task.sleep(nanoseconds: 3_500_000_000)
            if !Task.isCancelled { withAnimation(.easeOut(duration: 0.25)) { showZap = false } }
        }
    }
    func switchChannel(_ delta: Int) {
        let all = store.channels
        guard let i = all.firstIndex(where: { $0.name == channel.name }), !all.isEmpty else { return }
        channel = all[(i + delta + all.count) % all.count]
        sourceIndex = 0; replayItem = nil; paused = false; osdPinned = false
        stallCount = 0; sameSourceRetried = false; connecting = true
        connectingSince = Date(); bufferingStreak = 0
        flashZap()  // 按键瞬间反馈目标台，不等首帧/OSD
    }
}
