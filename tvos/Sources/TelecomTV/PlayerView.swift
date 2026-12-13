import SwiftUI
import UIKit
import VLCKitSPM

final class VLCView: UIView {
    // 双播放器：旧台不停播，新台首帧就绪再切（对标安卓电信TV）
    private var players: [VLCMediaPlayer] = []
    private var views: [UIView] = []
    private var active = 0
    private var pendingURL: URL?
    private var timer: Timer?
    var player: VLCMediaPlayer { players[active] }
    // 画质/帧率增强开关（对标 APTV，默认开）
    var enhanceQuality = true
    var enhanceFrame = true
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
        // 低缓冲：目标换台 1 秒内出画。8086 已是 AAC+音量x3，客户端不再叠增益防削波
        var opts: [String: Any] = ["network-caching": 300, "live-caching": 300,
                      "clock-jitter": 0, "clock-synchro": 0,
                      "deinterlace": 1,
                      // 帧率增强：yadif2x 倍帧去隔行（1080i50 -> 50p 插帧感）；关则普通 yadif
                      "deinterlace-mode": enhanceFrame ? "yadif2x" : "yadif"]
        if enhanceQuality {
            // 画质增强：锐化 + 对比/饱和/亮度微调（APTV 同类）
            opts["video-filter"] = "adjust:sharpen"
            opts["adjust-contrast"] = "1.08"
            opts["adjust-brightness"] = "1.02"
            opts["adjust-saturation"] = "1.10"
            opts["adjust-gamma"] = "0.95"
            opts["sharpen-sigma"] = "0.06"
        }
        m.addOptions(opts)
        return m
    }
    func play(_ url: URL) {
        if player.media?.url == url && player.isPlaying { return }
        let standby = 1 - active
        pendingURL = url
        players[standby].stop()
        players[standby].media = media(url)
        players[standby].audio?.volume = 100
        players[standby].play()
        players[standby].audio?.volume = 100
        timer?.invalidate()
        // 新台出首帧（playing 且有画面尺寸）才切，旧台继续播；2.5秒兜底强切
        var waited = 0.0
        timer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] t in
            guard let self, self.pendingURL == url else { t.invalidate(); return }
            waited += 0.05
            let pl = self.players[standby]
            if (pl.isPlaying && pl.videoSize.width > 0) || waited > 2.5 {
                t.invalidate()
                self.views[standby].isHidden = false
                self.bringSubviewToFront(self.views[standby])
                self.views[self.active].isHidden = true
                self.players[self.active].stop()
                self.active = standby
                self.pendingURL = nil
            }
        }
    }
    // 相邻台预热：拉一小段触发 8084 GOP 缓存，换台直接命中
    func preload(_ urls: [URL]) {
        for u in urls {
            var req = URLRequest(url: u); req.timeoutInterval = 3
            req.setValue("bytes=0-262143", forHTTPHeaderField: "Range")
            URLSession.shared.dataTask(with: req) { _, _, _ in }.resume()
        }
    }
    func forceReplay(_ url: URL) {
        timer?.invalidate(); players.forEach { $0.stop() }; pendingURL = nil
        views[1].isHidden = true; views[0].isHidden = false; active = 0
        play(url)
    }
    func stop() { timer?.invalidate(); players.forEach { $0.stop() } }
    func togglePause() { player.isPlaying ? player.pause() : player.play() }
    func seek(_ seconds: Double) {
        if seconds >= 0 { player.jumpForward(seconds) } else { player.jumpBackward(-seconds) }
    }
}

struct VLCPlayerView: UIViewRepresentable {
    let url: URL
    let viewRef: VLCView
    func makeUIView(context: Context) -> VLCView { viewRef.play(url); return viewRef }
    func updateUIView(_ v: VLCView, context: Context) {
        if v.player.media?.url != url { v.play(url) }
    }
    static func dismantleUIView(_ v: VLCView, coordinator: ()) { v.stop() }
}

enum Panel { case none, guide, sources, info }

struct PlayerView: View {
    @ObservedObject var store: ChannelStore
    @State var channel: Channel
    let onExit: () -> Void
    @State var sourceIndex = 0
    @State var panel: Panel = .none
    @State var showOSD = true
    @State var osdPinned = false
    @State var replayItem: ReplayItem?
    @State var paused = false
    @State var stats = ""
    @State var seekHint = ""
    @State var guideGroup: String?
    @State var guideChannel: Channel?
    @StateObject var vlcHolder = VLCHolder()
    @AppStorage("enhanceQuality") var enhanceQuality = true
    @AppStorage("enhanceFrame") var enhanceFrame = true
    @FocusState var focus: String?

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

            if showOSD && panel == .none { osd }
            if paused {
                Image(systemName: "pause.circle.fill").font(.system(size: 120))
                    .foregroundStyle(.white.opacity(0.85))
            }
            if !seekHint.isEmpty && panel == .none {
                Text(seekHint).font(.largeTitle.bold())
                    .padding(.horizontal, 36).padding(.vertical, 18)
                    .background(.ultraThinMaterial).clipShape(RoundedRectangle(cornerRadius: 20))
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
                    osdPinned.toggle(); showOSD = true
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
            vlcHolder.view.togglePause(); paused.toggle(); showOSD = true
        }
        .onExitCommand {
            if panel != .none { panel = .none; focus = "player" }
            else if replayItem != nil { replayItem = nil; paused = false; showOSD = true }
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
        .task(id: channel.id + sourceLabel + (replayItem?.id ?? "")) {
            showOSD = true
            try? await Task.sleep(nanoseconds: 7_500_000_000)
            if panel == .none && !osdPinned { showOSD = false }
        }
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                updateStats()
            }
        }
        .onAppear {
            vlcHolder.view.enhanceQuality = enhanceQuality
            vlcHolder.view.enhanceFrame = enhanceFrame
            focus = "player"; preloadNeighbors()
        }
        .onChange(of: channel.id) { _, _ in preloadNeighbors() }
    }

    func seek(_ s: Double) {
        vlcHolder.view.seek(s)
        seekHint = s > 0 ? "快进 30 秒" : "快退 30 秒"
        Task { try? await Task.sleep(nanoseconds: 1_200_000_000); seekHint = "" }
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
        stats = state + (size.width > 0 ? " · \(Int(size.width))×\(Int(size.height))" : "")
    }
    func playLive(_ ch: Channel) {
        channel = ch; sourceIndex = 0; replayItem = nil; paused = false
        panel = .none; focus = "player"
    }

    // MARK: OSD
    var osd: some View {
        VStack {
            HStack {
                Spacer()
                Text(Date.now, format: .dateTime.hour().minute())
                    .font(.title3.bold()).padding(14)
                    .background(.ultraThinMaterial).clipShape(RoundedRectangle(cornerRadius: 12))
            }
            Spacer()
            HStack(spacing: 18) {
                LogoView(logo: channel.logo, name: channel.name, w: 112, h: 64)
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 16) {
                        Text(replayItem.map { "\($0.program)" } ?? channel.name)
                            .font(.title.bold()).foregroundStyle(.white).lineLimit(1)
                        Text(sourceLabel).font(.callout.bold())
                            .padding(.horizontal, 12).padding(.vertical, 4)
                            .background(Color.red).clipShape(Capsule())
                        Text(stats).font(.title3).foregroundStyle(.white.opacity(0.8))
                    }
                    if replayItem == nil {
                        if let cur = store.currentProgram(for: channel) {
                            Text("正在播放  \(cur.program)").font(.body).foregroundStyle(.white).lineLimit(1)
                        }
                        if let nxt = store.nextProgram(for: channel) {
                            Text("即将播放  \(nxt.program)").font(.callout)
                                .foregroundStyle(.white.opacity(0.65)).lineLimit(1)
                        }
                    } else {
                        Text("\(channel.name) · 回看").font(.body).foregroundStyle(.white)
                    }
                    Text(replayItem != nil
                         ? "左右快退/快进30秒 · 上下换集 · 中间暂停 · Menu回直播"
                         : "上下换台 · 左节目单 · 右换源 · 中间信息 · Menu返回")
                        .font(.callout).foregroundStyle(.white.opacity(0.55))
                }
                Spacer()
                Button("播放信息") { panel = .info }.buttonStyle(.card).opacity(0.9)
            }
            .padding(22)
            .background(.ultraThinMaterial.opacity(0.85))
            .background(.black.opacity(0.28))
            .clipShape(RoundedRectangle(cornerRadius: 20))
            .overlay(RoundedRectangle(cornerRadius: 20).strokeBorder(.white.opacity(0.25), lineWidth: 1))
        }.padding(36)
    }

    // MARK: 节目单三栏（分类 / 频道 / 节目）
    var guidePanel: some View {
        let g = guideGroup ?? channel.group
        let chans = store.groups.first(where: { $0.0 == g })?.1 ?? store.channels
        let items = store.sortedReplay(for: guideCh)
        return HStack(spacing: 0) {
            // 分类
            VStack(alignment: .leading, spacing: 10) {
                Text("分类").font(.title2.bold()).foregroundStyle(.white.opacity(0.75))
                ForEach(store.groups, id: \.0) { name, list in
                    Button { guideGroup = name; guideChannel = list.first } label: {
                        HStack(spacing: 8) { Text(name).font(.title3.bold()).padding(.leading, 16)
                            Spacer(minLength: 4)
                            Text("\(list.count)").foregroundStyle(.white.opacity(0.75)).padding(.trailing, 18) }
                        .frame(maxWidth: .infinity).padding(.vertical, 6)
                    }.buttonStyle(.card).focused($focus, equals: "grp:\(name)")
                }
                Spacer()
                Text("Menu 关闭").font(.callout).foregroundStyle(.white.opacity(0.75))
            }.padding(20).frame(width: 232)
            // 频道
            VStack(alignment: .leading, spacing: 10) {
                Text(g).font(.title2.bold()).foregroundStyle(.white.opacity(0.75))
                ScrollView {
                    VStack(spacing: 8) {
                        ForEach(chans) { ch in
                            Button { playLive(ch) } label: {
                                HStack(spacing: 14) {
                                    LogoView(logo: ch.logo, name: ch.name, w: 72, h: 42)
                                    Text(ch.name).font(.title3.bold()).lineLimit(1)
                                    if ch.name == channel.name && replayItem == nil {
                                        Image(systemName: "play.fill").foregroundStyle(.red)
                                    }
                                    Spacer()
                                }.frame(maxWidth: .infinity).padding(.vertical, 2)
                            }.buttonStyle(.card).focused($focus, equals: "ch:\(ch.name)")
                        }
                    }
                }
            }.padding(24).frame(width: 430)
            // 节目
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("\(guideCh.name) 节目单").font(.title2.bold()).foregroundStyle(.white.opacity(0.75))
                    Spacer()
                    Button("换源") { channel = guideCh; panel = .sources }.buttonStyle(.card)
                }
                Button { playLive(guideCh) } label: {
                    HStack {
                        Image(systemName: "dot.radiowaves.left.and.right").foregroundStyle(.red)
                        Text("直播中\(store.currentProgram(for: guideCh).map { " · \($0.program)" } ?? "")")
                            .font(.title3.bold()).lineLimit(1)
                        Spacer()
                    }.frame(maxWidth: .infinity).padding(.vertical, 6)
                }.buttonStyle(.card)
                if items.isEmpty {
                    Text("该频道暂无回看节目").foregroundStyle(.white.opacity(0.75)).padding(.top, 12)
                    Spacer()
                } else {
                    ScrollView {
                        VStack(spacing: 8) {
                            ForEach(items.reversed()) { item in
                                Button {
                                    if item.isLive { playLive(guideCh) }
                                    else if item.isPast {
                                        channel = guideCh; replayItem = item; paused = false
                                        panel = .none; focus = "player"
                                    }
                                } label: {
                                    HStack(spacing: 14) {
                                        Text(item.title.split(separator: " ").prefix(2).joined(separator: " "))
                                            .font(.callout.monospacedDigit()).foregroundStyle(.white.opacity(0.75))
                                        Text(item.program).font(.title3).lineLimit(1)
                                        Spacer()
                                        if item.isLive {
                                            Text("直播中").font(.callout.bold()).foregroundStyle(.red)
                                        } else if !item.isPast {
                                            Text("未播").font(.callout).foregroundStyle(.white.opacity(0.75))
                                        } else {
                                            Text("回看").font(.callout).foregroundStyle(.white.opacity(0.75))
                                        }
                                    }.frame(maxWidth: .infinity).padding(.vertical, 4)
                                }.buttonStyle(.card)
                            }
                        }
                    }
                }
            }.padding(24).frame(maxWidth: .infinity)
        }
        .background(.ultraThinMaterial.opacity(0.72)).background(.black.opacity(0.34)).ignoresSafeArea()
    }

    func panelShell<Content: View>(title: String, @ViewBuilder content: () -> Content) -> some View {
        HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 14) {
                Text(title).font(.largeTitle.bold()).foregroundStyle(.white)
                content()
                Spacer()
                Text("Menu 关闭").font(.callout).foregroundStyle(.white.opacity(0.75))
            }
            .padding(32).frame(width: 620).frame(maxHeight: .infinity)
            .background(.ultraThinMaterial.opacity(0.72)).background(.black.opacity(0.36))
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
                            Text(s.label).font(.title3.bold())
                            if i == sourceIndex && replayItem == nil {
                                Image(systemName: "checkmark.circle.fill").foregroundStyle(.red)
                            }
                            Spacer()
                        }.frame(maxWidth: .infinity).padding(.vertical, 8)
                    }.buttonStyle(.card)
                }
                Text("默认=GOP快切8086(AAC增益) · 转码AAC=8081 · 直连原始=4022")
                    .font(.callout).foregroundStyle(.white.opacity(0.75))
                Divider().padding(.vertical, 8)
                enhanceToggle("画质增强", "锐化 · 对比 · 饱和", $enhanceQuality)
                enhanceToggle("帧率增强", "倍帧去隔行 50p", $enhanceFrame)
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
                    Text(title).font(.title3.bold())
                    Text(desc).font(.callout).foregroundStyle(.white.opacity(0.75))
                }
                Spacer()
                Text(binding.wrappedValue ? "开" : "关").font(.title3.bold())
                    .padding(.horizontal, 18).padding(.vertical, 6)
                    .background(binding.wrappedValue
                                ? Color(red: 0.08, green: 0.34, blue: 0.26) : Color.white.opacity(0.25))
                    .foregroundStyle(.white).clipShape(Capsule())
            }.frame(maxWidth: .infinity).padding(.vertical, 8)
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
                infoRow("画质增强", enhanceQuality ? "开（锐化/对比/饱和）" : "关")
                infoRow("帧率增强", enhanceFrame ? "开（倍帧去隔行50p）" : "关")
            }
        }
    }
    func infoRow(_ k: String, _ v: String) -> some View {
        HStack(alignment: .top, spacing: 18) {
            Text(k).foregroundStyle(.white.opacity(0.75)).frame(width: 130, alignment: .leading)
            Text(v).font(.title3).foregroundStyle(.white).lineLimit(3)
            Spacer()
        }
    }

    func preloadNeighbors() {
        let all = store.channels
        guard let i = all.firstIndex(where: { $0.name == channel.name }), all.count > 2 else { return }
        let urls = [all[(i + 1) % all.count], all[(i - 1 + all.count) % all.count]]
            .compactMap { $0.sources.first?.url }
        vlcHolder.view.preload(urls)
    }
    func switchChannel(_ delta: Int) {
        let all = store.channels
        guard let i = all.firstIndex(where: { $0.name == channel.name }), !all.isEmpty else { return }
        channel = all[(i + delta + all.count) % all.count]
        sourceIndex = 0; replayItem = nil; paused = false; osdPinned = false
    }
}
