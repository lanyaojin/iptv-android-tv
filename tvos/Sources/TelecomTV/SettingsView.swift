import SwiftUI

// 2.3.0 独立设置界面（界面布局仿 APTV 设置页，代码自研；APTV 为闭源软件，
// 本项目仅借鉴其界面布局与交互逻辑，不复制其代码与素材）。
// 原则：只放真能生效的开关；iCloud/HomePod 侧载免费签名不支持，灰显说明不做假开关。
struct SettingsView: View {
    @ObservedObject var store: ChannelStore
    @FocusState var focus: String?
    @AppStorage("enhanceQualityV2") var enhanceQuality = false
    @AppStorage("enhanceFrame") var enhanceFrame = true
    @AppStorage("aspectMode") var aspectModeRaw = AspectMode.original.rawValue
    @AppStorage("showInfoCard") var showInfoCard = true
    @AppStorage("blackOnZap") var blackOnZap = false
    @AppStorage("autoNextChannel") var autoNextChannel = false
    @AppStorage("recordProgress") var recordProgress = true
    @AppStorage("preferredQuality") var preferredQuality = "hd"
    @AppStorage("subtitleMode") var subtitleMode = "auto"
    @AppStorage("showPreview") var showPreview = true
    @AppStorage("showGroupLabel") var showGroupLabel = true
    @AppStorage("showResolution") var showResolution = true
    @AppStorage("showDelay") var showDelay = true
    @AppStorage("previewAnim") var previewAnim = true
    @AppStorage("appLogo") var appLogo = true
    @AppStorage("autoEPG") var autoEPG = true
    @AppStorage("showSourceAddress") var showSourceAddress = false
    @AppStorage("gridColumns") var gridColumns = 4
    @AppStorage("lightHome") var lightHome = false
    @State var cacheText = ""
    @State var cleared = false

    var version: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "2.3.0"
    }
    func rowFG(_ id: String) -> Color { focus == id ? .black : .white }
    func rowFG2(_ id: String) -> Color { focus == id ? Color.black.opacity(0.6) : Color.white.opacity(0.65) }

    @ViewBuilder func toggleRow(_ id: String, _ title: String, _ desc: String, _ binding: Binding<Bool>) -> some View {
        Button { binding.wrappedValue.toggle() } label: {
            HStack(spacing: 16) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(title).font(.title3.weight(.semibold)).foregroundStyle(rowFG(id))
                    if !desc.isEmpty {
                        Text(desc).font(.callout).foregroundStyle(rowFG2(id)).lineLimit(1)
                    }
                }
                Spacer()
                Capsule().fill(binding.wrappedValue ? Color.red : Color.white.opacity(0.25))
                    .frame(width: 76, height: 42)
                    .overlay(alignment: binding.wrappedValue ? .trailing : .leading) {
                        Circle().fill(.white).frame(width: 36, height: 36).padding(3)
                    }
            }
            .padding(.horizontal, 28).frame(height: 84)
            .background(focus == id ? Color.white.opacity(0.95) : Color.white.opacity(0.08))
            .clipShape(RoundedRectangle(cornerRadius: 18))
        }.buttonStyle(RowButtonStyle()).focused($focus, equals: id)
    }

    @ViewBuilder func cycleRow(_ id: String, _ title: String, _ value: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 16) {
                Text(title).font(.title3.weight(.semibold)).foregroundStyle(rowFG(id))
                Spacer()
                Text(value).font(.title3.weight(.medium)).foregroundStyle(rowFG2(id))
                Image(systemName: "chevron.left.chevron.right").foregroundStyle(rowFG2(id))
            }
            .padding(.horizontal, 28).frame(height: 84)
            .background(focus == id ? Color.white.opacity(0.95) : Color.white.opacity(0.08))
            .clipShape(RoundedRectangle(cornerRadius: 18))
        }.buttonStyle(RowButtonStyle()).focused($focus, equals: id)
    }

    @ViewBuilder func infoRow(_ title: String, _ value: String) -> some View {
        HStack(spacing: 16) {
            Text(title).font(.title3.weight(.semibold)).foregroundStyle(Color.white.opacity(0.55))
            Spacer()
            Text(value).font(.title3.weight(.medium)).foregroundStyle(Color.white.opacity(0.45)).lineLimit(1)
        }
        .padding(.horizontal, 28).frame(height: 84)
        .background(Color.white.opacity(0.05))
        .clipShape(RoundedRectangle(cornerRadius: 18))
    }

    @ViewBuilder func sectionTitle(_ t: String) -> some View {
        Text(t).font(.title2.bold()).foregroundStyle(.white)
            .padding(.top, 26).padding(.bottom, 4)
    }

    var body: some View {
        HStack(alignment: .top, spacing: 48) {
            VStack(alignment: .leading, spacing: 22) {
                Text("设置").font(.system(size: 84, weight: .black)).foregroundStyle(.white)
                Image(systemName: "tv.fill").font(.system(size: 150)).foregroundStyle(Color.white.opacity(0.85))
                Text("电信TV \(version)").font(.title2.bold()).foregroundStyle(.white)
                Text("当前网络类型 IPv4").font(.title3).foregroundStyle(Color.white.opacity(0.65))
                Text("界面布局借鉴 APTV，代码自研").font(.callout).foregroundStyle(Color.white.opacity(0.45))
                Spacer()
            }.frame(width: 420, alignment: .leading).padding(.leading, 40).padding(.top, 30)

            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    generalSection
                    videoSection
                    videoSection2
                    channelSection
                    guideSection
                    configSection
                    advancedSection
                }
                .padding(.horizontal, 8).padding(.bottom, 60)
            }
        }
        .onAppear {
            let mb = Double(URLCache.shared.currentDiskUsage) / 1048576.0
            cacheText = String(format: "%.2f MB", mb)
        }
    }

    @ViewBuilder var generalSection: some View {
                sectionTitle("通用")
                infoRow("语言", "简体中文")
                toggleRow("lightHome", "个性化", "浅色首页背景", $lightHome)
                cycleRow("grid", "首屏样式", "\(gridColumns) 列网格") {
                    gridColumns = gridColumns == 4 ? 5 : 4
                }
                cycleRow("cache", "缓存", cleared ? "已清理" : cacheText) {
                    URLCache.shared.removeAllCachedResponses()
                    cleared = true; cacheText = "0 MB"
                }
    }

    @ViewBuilder var videoSection: some View {
                sectionTitle("视频")
                infoRow("首选播放器", "VLCKit")
                toggleRow("autoNext", "自动下一频道", "线路全部无响应时自动切下一台", $autoNextChannel)
                toggleRow("infoCard", "频道信息卡片", "进台右上信息卡", $showInfoCard)
                toggleRow("record", "记录播放进度", "记录最近播放", $recordProgress)
                toggleRow("blackZap", "换台时黑屏", "关=旧画面垫底无缝换台", $blackOnZap)
                cycleRow("aspect", "默认纵横比", (AspectMode(rawValue: aspectModeRaw) ?? .original).label) {
                    let all = AspectMode.allCases
                    let i = all.firstIndex(where: { $0.rawValue == aspectModeRaw }) ?? 0
                    aspectModeRaw = all[(i + 1) % all.count].rawValue
                }
                cycleRow("quality", "首选清晰度", preferredQuality == "hd" ? "高清优先" : "标清优先") {
                    preferredQuality = preferredQuality == "hd" ? "sd" : "hd"
                }
                cycleRow("subtitle", "字幕选择", subtitleMode == "auto" ? "自动" : "关闭") {
                    subtitleMode = subtitleMode == "auto" ? "off" : "auto"
                }
    }
    @ViewBuilder var videoSection2: some View {
                toggleRow("enhanceQ", "画面增强", "对比 · 饱和（下次进台生效）", $enhanceQuality)
                toggleRow("enhanceF", "帧率增强", "去隔行（下次进台生效）", $enhanceFrame)
    }

    @ViewBuilder var channelSection: some View {
                sectionTitle("频道")
                toggleRow("delay", "显示延迟", "节目进度条", $showDelay)
                toggleRow("resolution", "显示分辨率和帧率", "信息卡显示分辨率", $showResolution)
                toggleRow("preview", "显示预览图", "首页频道预览截图", $showPreview)
                toggleRow("groupLabel", "显示分组", "卡片右下分组名", $showGroupLabel)
                toggleRow("previewAnim", "预览图加载动画", "预览图淡入", $previewAnim)
                toggleRow("appLogo", "App 台标", "卡片显示台标", $appLogo)
    }

    @ViewBuilder var guideSection: some View {
                sectionTitle("节目单")
                toggleRow("autoEPG", "自动加载 EPG", "后台刷新节目单", $autoEPG)
                infoRow("默认 EPG", "192.168.6.2:8082")
    }

    @ViewBuilder var configSection: some View {
                sectionTitle("配置")
                infoRow("电信源", "\(store.channels.count) 个频道 · \(store.groups.count) 个分组")
                infoRow("1905 源", UserDefaults.standard.string(forKey: "net1905URL") ?? "192.168.6.4:1905")
    }

    @ViewBuilder var advancedSection: some View {
                sectionTitle("高级设置")
                toggleRow("srcAddr", "显示源地址", "备选线路面板显示完整地址", $showSourceAddress)
                infoRow("iCloud 同步", "侧载签名不支持")
                infoRow("HomePod 模式", "不支持")
                infoRow("关于", "电信TV \(version) · VLCKit 内核")
    }
}

// 配置中心（只读展示 + 手动刷新，防误改订阅）
struct ConfigView: View {
    @ObservedObject var store: ChannelStore
    @FocusState var focus: String?
    @State var refreshed = false
    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            Text("配置中心").font(.system(size: 56, weight: .black)).foregroundStyle(.white)
            Text("共 2 项配置").font(.title3).foregroundStyle(Color.white.opacity(0.65))
            configCard(id: "telecom", name: "电信TV", detail: "#1 订阅配置 · \(store.channels.count) 个频道 · 共 \(store.groups.count) 个分组",
                       addr: "192.168.6.2:8080/aptv.m3u", using: true)
            configCard(id: "net1905", name: "1905 网络源", detail: "#2 备源 · 同名台合并为备选线路",
                       addr: UserDefaults.standard.string(forKey: "net1905URL") ?? "http://192.168.6.4:1905/interface.m3u", using: true)
            Button {
                refreshed = true
                Task { await store.load() }
            } label: {
                HStack(spacing: 14) {
                    Image(systemName: "arrow.clockwise")
                    Text(refreshed ? "已刷新" : "刷新配置").font(.title3.weight(.semibold))
                    Spacer()
                }
                .foregroundStyle(focus == "refresh" ? .black : .white)
                .padding(.horizontal, 28).frame(height: 84)
                .background(focus == "refresh" ? Color.white.opacity(0.95) : Color.white.opacity(0.08))
                .clipShape(RoundedRectangle(cornerRadius: 18))
            }.buttonStyle(RowButtonStyle()).focused($focus, equals: "refresh")
            Spacer()
        }.padding(.horizontal, 60).padding(.top, 20)
    }
    @ViewBuilder func configCard(id: String, name: String, detail: String, addr: String, using: Bool) -> some View {
        HStack(spacing: 20) {
            Image(systemName: "tv.fill").font(.system(size: 44)).foregroundStyle(.white)
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 14) {
                    Text(name).font(.title2.bold()).foregroundStyle(.white)
                    if using {
                        Text("使用中").font(.callout.bold()).foregroundStyle(.white)
                            .padding(.horizontal, 14).padding(.vertical, 4)
                            .background(Color.green.opacity(0.8)).clipShape(Capsule())
                    }
                }
                Text(detail).font(.title3).foregroundStyle(Color.white.opacity(0.7))
                Text(addr).font(.callout).foregroundStyle(Color.white.opacity(0.5)).lineLimit(1)
            }
            Spacer()
            Image(systemName: "checkmark.circle.fill").font(.system(size: 44)).foregroundStyle(.green)
        }
        .padding(28)
        .background(Color.white.opacity(0.08))
        .clipShape(RoundedRectangle(cornerRadius: 20))
    }
}
