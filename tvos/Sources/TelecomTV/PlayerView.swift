import SwiftUI
import UIKit
import VLCKitSPM

final class VLCView: UIView {
    let player = VLCMediaPlayer()
    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        player.drawable = self
    }
    required init?(coder: NSCoder) { fatalError() }
    func play(_ url: URL) {
        player.stop()
        guard let media = VLCMedia(url: url) else { return }
        media.addOptions(["network-caching": 800, "clock-jitter": 0])
        player.media = media
        player.play()
    }
    func stop() { player.stop() }
    func togglePause() { player.isPlaying ? player.pause() : player.play() }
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

enum Panel { case none, groups, channels, menu, sources, replay, info }

struct PlayerView: View {
    @ObservedObject var store: ChannelStore
    @State var channel: Channel
    let onExit: () -> Void
    @State var sourceIndex = 0
    @State var panel: Panel = .none
    @State var showOSD = true
    @State var replayURL: URL?
    @State var replayTitle = ""
    @State var paused = false
    @State var stats = ""
    @State var panelGroup: String?
    @StateObject var vlcHolder = VLCHolder()
    @FocusState var focus: String?

    final class VLCHolder: ObservableObject { let view = VLCView() }

    var currentURL: URL { replayURL ?? channel.sources[min(sourceIndex, channel.sources.count - 1)].url }
    var sourceLabel: String {
        replayURL != nil ? "回看" : channel.sources[min(sourceIndex, channel.sources.count - 1)].label
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            VLCPlayerView(url: currentURL, viewRef: vlcHolder.view).ignoresSafeArea()
                .focusable(panel == .none)
                .focused($focus, equals: "player")

            if showOSD && panel == .none { osd }
            if paused {
                Image(systemName: "pause.circle.fill").font(.system(size: 120))
                    .foregroundStyle(.white.opacity(0.85))
            }
            switch panel {
            case .groups: groupPanel
            case .channels: channelPanel
            case .menu: menuPanel
            case .sources: sourcePanel
            case .replay: replayPanel
            case .info: infoPanel
            case .none: EmptyView()
            }
        }
        .onMoveCommand { dir in
            guard panel == .none else { return }
            switch dir {
            case .up: switchChannel(-1)
            case .down: switchChannel(1)
            case .left: panel = .groups
            case .right: panel = .channels
            @unknown default: break
            }
        }
        .onPlayPauseCommand {
            vlcHolder.view.togglePause(); paused.toggle(); flashOSD()
        }
        .onExitCommand {
            if panel != .none { panel = .none; focus = "player" }
            else if replayURL != nil { replayURL = nil; flashOSD() }
            else { onExit() }
        }
        .onTapGesture { // 中间键在 tvOS 以 select 形式到达焦点按钮；无面板时由隐藏按钮承接
        }
        .background {
            // 中间键：无面板时打开功能菜单（换源/回看/信息）
            if panel == .none {
                Button("") { panel = .menu }
                    .opacity(0.01).focused($focus, equals: "player")
            }
        }
        .task(id: channel.id + sourceLabel + (replayURL?.absoluteString ?? "")) {
            flashOSD()
            try? await Task.sleep(nanoseconds: 7_500_000_000)
            if panel == .none { showOSD = false }
        }
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                updateStats()
            }
        }
        .onAppear { focus = "player" }
    }

    func flashOSD() { showOSD = true }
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
        stats = "\(state)" + (size.width > 0 ? " · \(Int(size.width))×\(Int(size.height))" : "")
    }

    // MARK: OSD
    var osd: some View {
        VStack {
            HStack {
                Spacer()
                Text(Date.now, format: .dateTime.hour().minute())
                    .font(.title3.bold()).padding(14)
                    .background(.black.opacity(0.5)).clipShape(RoundedRectangle(cornerRadius: 12))
            }
            Spacer()
            HStack(spacing: 24) {
                LogoView(logo: channel.logo, name: channel.name, w: 150, h: 84)
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 16) {
                        Text(replayURL != nil ? replayTitle : channel.name)
                            .font(.largeTitle.bold()).lineLimit(1)
                        Text(sourceLabel).font(.callout.bold())
                            .padding(.horizontal, 12).padding(.vertical, 4)
                            .background(Color.red).clipShape(Capsule())
                    }
                    Text("\(channel.group) · \(stats) · \(channel.sources.count) 源" +
                         (store.replay(for: channel).isEmpty ? "" : " · 可回看"))
                        .font(.title3).foregroundStyle(.white.opacity(0.85))
                    if replayURL == nil, let prog = store.currentProgram(for: channel) {
                        Text(prog).font(.callout).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
                    }
                    Text("上下换台 · 左分组 · 右频道 · 中间菜单(换源/回看/信息) · Menu返回")
                        .font(.callout).foregroundStyle(.white.opacity(0.55))
                }
                Spacer()
            }
            .padding(34)
            .background(.black.opacity(0.55))
            .clipShape(RoundedRectangle(cornerRadius: 24))
        }.padding(46)
    }

    // MARK: Panels
    func panelShell<Content: View>(title: String, @ViewBuilder content: () -> Content) -> some View {
        HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 14) {
                Text(title).font(.largeTitle.bold())
                content()
                Spacer()
                Text("Menu 关闭").font(.callout).foregroundStyle(.secondary)
            }
            .padding(44)
            .frame(width: 720)
            .frame(maxHeight: .infinity)
            .background(.black.opacity(0.82))
            Spacer()
        }.ignoresSafeArea()
    }

    var groupPanel: some View {
        panelShell(title: "分组") {
            ScrollView {
                VStack(spacing: 10) {
                    ForEach(store.groups, id: \.0) { g, chans in
                        Button {
                            panelGroup = g; panel = .channels
                        } label: {
                            HStack { Text(g).font(.title3.bold()); Spacer()
                                Text("\(chans.count)").foregroundStyle(.secondary) }
                            .frame(maxWidth: .infinity).padding(.vertical, 8)
                        }.buttonStyle(.card)
                    }
                }
            }
        }
    }

    var channelPanel: some View {
        let g = panelGroup ?? channel.group
        let chans = store.groups.first(where: { $0.0 == g })?.1 ?? store.channels
        return panelShell(title: g) {
            ScrollView {
                VStack(spacing: 10) {
                    ForEach(chans) { ch in
                        Button {
                            channel = ch; sourceIndex = 0; replayURL = nil
                            panel = .none; focus = "player"
                        } label: {
                            HStack(spacing: 16) {
                                LogoView(logo: ch.logo, name: ch.name, w: 88, h: 50)
                                Text(ch.name).font(.title3.bold())
                                if ch.name == channel.name {
                                    Image(systemName: "play.fill").foregroundStyle(.red)
                                }
                                Spacer()
                                Text("\(ch.sources.count)源").foregroundStyle(.secondary)
                            }.frame(maxWidth: .infinity).padding(.vertical, 4)
                        }.buttonStyle(.card)
                    }
                }
            }
        }
    }

    var menuPanel: some View {
        panelShell(title: channel.name) {
            VStack(spacing: 14) {
                Button("换源（当前：\(sourceLabel)，共\(channel.sources.count)源）") { panel = .sources }
                    .buttonStyle(.card)
                Button("回看（\(store.replay(for: channel).count) 条节目）") { panel = .replay }
                    .buttonStyle(.card)
                Button("播放信息") { panel = .info }.buttonStyle(.card)
                if replayURL != nil {
                    Button("回到直播") { replayURL = nil; panel = .none; focus = "player" }
                        .buttonStyle(.card)
                }
                Button(paused ? "继续播放" : "暂停") {
                    vlcHolder.view.togglePause(); paused.toggle(); panel = .none; focus = "player"
                }.buttonStyle(.card)
            }
        }
    }

    var sourcePanel: some View {
        panelShell(title: "换源") {
            VStack(spacing: 12) {
                ForEach(Array(channel.sources.enumerated()), id: \.offset) { i, s in
                    Button {
                        sourceIndex = i; replayURL = nil; panel = .none; focus = "player"
                    } label: {
                        HStack {
                            Text(s.label).font(.title3.bold())
                            if i == sourceIndex && replayURL == nil {
                                Image(systemName: "checkmark.circle.fill").foregroundStyle(.red)
                            }
                            Spacer()
                        }.frame(maxWidth: .infinity).padding(.vertical, 8)
                    }.buttonStyle(.card)
                }
                Text("默认=转码AAC · GOP快切=8084缓存 · 直连原始=4022")
                    .font(.callout).foregroundStyle(.secondary)
            }
        }
    }

    var replayPanel: some View {
        let items = Array(store.replay(for: channel).reversed())
        return panelShell(title: "回看 · \(channel.name)") {
            if items.isEmpty {
                Text("该频道暂无回看节目（回看源 8082 覆盖 14 频道）")
                    .foregroundStyle(.secondary)
            } else {
                ScrollView {
                    VStack(spacing: 10) {
                        ForEach(items) { item in
                            Button {
                                replayURL = item.url; replayTitle = item.title
                                panel = .none; focus = "player"
                            } label: {
                                Text(item.title).font(.title3)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding(.vertical, 6)
                            }.buttonStyle(.card)
                        }
                    }
                }
            }
        }
    }

    var infoPanel: some View {
        panelShell(title: "播放信息") {
            VStack(alignment: .leading, spacing: 16) {
                infoRow("频道", channel.name)
                infoRow("分组", channel.group)
                infoRow("线路", sourceLabel)
                infoRow("状态", stats)
                infoRow("源地址", currentURL.absoluteString)
                infoRow("可用源", channel.sources.map(\.label).joined(separator: " / "))
                infoRow("回看", "\(store.replay(for: channel).count) 条")
            }
        }
    }
    func infoRow(_ k: String, _ v: String) -> some View {
        HStack(alignment: .top, spacing: 18) {
            Text(k).foregroundStyle(.secondary).frame(width: 130, alignment: .leading)
            Text(v).font(.title3).lineLimit(3)
            Spacer()
        }
    }

    func switchChannel(_ delta: Int) {
        let all = store.channels
        guard let i = all.firstIndex(where: { $0.name == channel.name }), !all.isEmpty else { return }
        channel = all[(i + delta + all.count) % all.count]
        sourceIndex = 0; replayURL = nil; paused = false
    }
}
