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
        media.addOptions(["network-caching": 1000])
        player.media = media
        player.play()
    }
    func stop() { player.stop() }
}

struct VLCPlayerView: UIViewRepresentable {
    let url: URL
    func makeUIView(context: Context) -> VLCView {
        let v = VLCView()
        v.play(url)
        return v
    }
    func updateUIView(_ v: VLCView, context: Context) {
        if v.player.media?.url != url { v.play(url) }
    }
    static func dismantleUIView(_ v: VLCView, coordinator: ()) { v.stop() }
}

struct PlayerView: View {
    @State var channel: Channel
    let all: [Channel]
    let onExit: () -> Void
    @State var showOSD = true

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            VLCPlayerView(url: channel.url)
                .ignoresSafeArea()
            if showOSD {
                VStack(alignment: .leading, spacing: 8) {
                    Text(channel.name).font(.largeTitle.bold())
                    Text("\(channel.group) · 上下键换台 · Menu 返回")
                        .font(.title3).foregroundStyle(.secondary)
                }
                .padding(40)
                .background(.black.opacity(0.55))
                .clipShape(RoundedRectangle(cornerRadius: 20))
                .padding(40)
            }
        }
        .focusable()
        .onMoveCommand { dir in
            switch dir {
            case .up: switchChannel(-1)
            case .down: switchChannel(1)
            default: break
            }
        }
        .onExitCommand { onExit() }
        .task(id: channel.id) {
            showOSD = true
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            showOSD = false
        }
    }

    func switchChannel(_ delta: Int) {
        guard let i = all.firstIndex(of: channel), !all.isEmpty else { return }
        channel = all[(i + delta + all.count) % all.count]
    }
}
