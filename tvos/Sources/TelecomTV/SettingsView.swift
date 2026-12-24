import SwiftUI

// 2.1.2 独立设置界面（界面布局仿 APTV 设置页，代码自研；APTV 为闭源软件，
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
    @AppStorage("subtitleMode") var subtitleMode = "auto"
    @AppStorage("showPreview") var showPreview = true
    @AppStorage("showGroupLabel") var showGroupLabel = true
        @AppStorage("showDelay") var showDelay = true
    @AppStorage("previewAnim") var previewAnim = true
    @AppStorage("appLogo") var appLogo = true
    @AppStorage("autoEPG") var autoEPG = true
    @AppStorage("showSourceAddress") var showSourceAddress = false
    @AppStorage("showQualityBadge") var showQualityBadge = true  // 2.2.0 清晰度徽标开关
    @AppStorage("gridColumns") var gridColumns = 5
    @State var cacheText = ""
    @State var cleared = false
    @State var refreshed = false
    @State var showColumnPicker = false
    @State var pickerFocusTask: Task<Void, Never>?

    var version: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "2.2.1"
    }
    func rowFG(_ id: String) -> Color { Color(red: 0.13, green: 0.18, blue: 0.27) }
    func rowFG2(_ id: String) -> Color { Color(red: 0.13, green: 0.18, blue: 0.27).opacity(0.6) }

    @ViewBuilder func toggleRow(_ id: String, _ title: String, _ desc: String, _ binding: Binding<Bool>) -> some View {
        Button { binding.wrappedValue.toggle() } label: {
            HStack(spacing: 16) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(title).font(.system(size: 27, weight: .semibold)).foregroundStyle(rowFG(id))
                    if !desc.isEmpty {
                        Text(desc).font(.system(size: 22)).foregroundStyle(rowFG2(id)).lineLimit(1)
                    }
                }
                Spacer()
                Capsule().fill(binding.wrappedValue ? Color.red : Color(red:0.55,green:0.62,blue:0.72))
                    .frame(width: 68, height: 38)
                    .overlay(alignment: binding.wrappedValue ? .trailing : .leading) {
                        Circle().fill(.white).frame(width: 32, height: 32).padding(3)
                    }
            }
            .padding(.horizontal, 26).frame(height: 72)
            .background(focus == id ? Color.white.opacity(0.96) : Color.white.opacity(0.45))
            .clipShape(RoundedRectangle(cornerRadius: 18))
        }.buttonStyle(RowButtonStyle()).focused($focus, equals: id)
    }

    @ViewBuilder func cycleRow(_ id: String, _ title: String, _ value: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 16) {
                Text(title).font(.system(size: 27, weight: .semibold)).foregroundStyle(rowFG(id))
                Spacer()
                Text(value).font(.system(size: 26, weight: .medium)).foregroundStyle(rowFG2(id))
                Image(systemName: "chevron.left.chevron.right").foregroundStyle(rowFG2(id))
            }
            .padding(.horizontal, 26).frame(height: 72)
            .background(focus == id ? Color.white.opacity(0.96) : Color.white.opacity(0.45))
            .clipShape(RoundedRectangle(cornerRadius: 18))
        }.buttonStyle(RowButtonStyle()).focused($focus, equals: id)
    }

    @ViewBuilder func infoRow(_ title: String, _ value: String) -> some View {
        HStack(spacing: 16) {
            Text(title).font(.system(size: 27, weight: .semibold)).foregroundStyle(rowFG(title))
            Spacer()
            Text(value).font(.system(size: 26, weight: .medium)).foregroundStyle(rowFG2(title)).lineLimit(1)
        }
        .padding(.horizontal, 26).frame(height: 72)
        .background(Color.white.opacity(0.45))
        .clipShape(RoundedRectangle(cornerRadius: 18))
    }

    @ViewBuilder func sectionTitle(_ t: String) -> some View {
        Text(t).font(.system(size: 31, weight: .bold)).foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27))
            .padding(.top, 22).padding(.bottom, 2)
    }

    // 2.1.5 缓存主动清理:垫底图内存缓存(上限50MB)+URL缓存一键清
    func refreshCacheText() {
        cacheText = "垫底图 " + FrameImageCache.shared.usageText
    }
    func closeColumnPicker() {
        pickerFocusTask?.cancel(); pickerFocusTask = nil
        showColumnPicker = false
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { focus = "columns" }
    }
    var body: some View {
        ZStack {
            settingsRoot.disabled(showColumnPicker)
            if showColumnPicker { columnPicker }
        }
        .animation(.easeOut(duration: 0.2), value: showColumnPicker)
        .onExitCommand { if showColumnPicker { closeColumnPicker() } }
        .onChange(of: showColumnPicker) { _, open in
            pickerFocusTask?.cancel(); pickerFocusTask = nil
            if open {
                let target = "col:\(min(6, max(3, gridColumns)))"
                pickerFocusTask = Task {
                    try? await Task.sleep(nanoseconds: 50_000_000)
                    if !Task.isCancelled { focus = target }
                }
            }
        }
        .onDisappear { pickerFocusTask?.cancel(); pickerFocusTask = nil }
        .onAppear { refreshCacheText() }
    }


    @ViewBuilder var columnPicker: some View {
        ZStack {
            Color.black.opacity(0.45).ignoresSafeArea()
            VStack(spacing: 16) {
                Text("首屏列数").font(.system(size: 34, weight: .bold))
                    .foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27))
                ForEach(3...6, id: \.self) { n in
                    columnButton(n)
                }
                Button { closeColumnPicker() } label: {
                    Text("取消").font(.system(size: 28, weight: .medium))
                        .foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27))
                        .frame(width: 420, height: 68)
                        .background(Color.white.opacity(0.55)).clipShape(Capsule())
                }.buttonStyle(RowButtonStyle()).focused($focus, equals: "col:cancel")
            }
            .padding(36)
            .background(Color(red: 0.86, green: 0.91, blue: 0.98))
            .clipShape(RoundedRectangle(cornerRadius: 32))
            .shadow(color: .black.opacity(0.35), radius: 30, y: 12)
        }
        .transition(.opacity)
    }

    var settingsRoot: some View {
        HStack(alignment: .top, spacing: 44) {
            settingsLeftColumn

            settingsScrollColumn
        }
    }
    // CI type-check 拆分:左栏/列表/列数按钮各自子视图,布局/焦点不变
    var settingsLeftColumn: some View {
            VStack(alignment: .leading, spacing: 16) {
                Text("设置").font(.system(size: 60, weight: .black)).foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27))
                Image(systemName: "tv.fill").font(.system(size: 96)).foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27).opacity(0.8))
                Text("电信TV \(version)").font(.system(size: 32, weight: .bold)).foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27))
                Text("当前网络类型 IPv4").font(.system(size: 25)).foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27).opacity(0.65))
                Text("界面布局借鉴 APTV，代码自研").font(.system(size: 21)).foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27).opacity(0.5))
                Spacer()
            }.frame(width: 360, alignment: .leading).padding(.leading, 56).padding(.top, 26)
    }
    var settingsScrollColumn: some View {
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
                .padding(.horizontal, 8).padding(.trailing, 56).padding(.bottom, 60)
            }
    }
    func columnButton(_ n: Int) -> some View {
                    Button {
                        gridColumns = n; closeColumnPicker()
                    } label: {
                        HStack {
                            Text("\(n) 列").font(.system(size: 28, weight: .semibold))
                            Spacer()
                            if gridColumns == n { Image(systemName: "checkmark") }
                        }
                        .foregroundStyle(Color(red: 0.13, green: 0.18, blue: 0.27))
                        .padding(.horizontal, 30).frame(width: 420, height: 68)
                        .background(focus == "col:\(n)" || gridColumns == n ? Color.white : Color.white.opacity(0.55))
                        .clipShape(Capsule())
                    }.buttonStyle(RowButtonStyle()).focused($focus, equals: "col:\(n)")
    }

    @ViewBuilder var generalSection: some View {
                sectionTitle("通用")
                infoRow("语言", "简体中文")
                cycleRow("columns", "首屏列数", "\(min(6, max(3, gridColumns))) 列") { showColumnPicker = true }
                cycleRow("cache", "缓存", cleared ? "已清理" : cacheText) {
                    FrameImageCache.shared.clear()
                    URLCache.shared.removeAllCachedResponses()
                    cleared = true; cacheText = "垫底图 0 / 50 MB"
                }
    }

    @ViewBuilder var videoSection: some View {
                sectionTitle("视频")
                infoRow("首选播放器", "VLCKit")
                toggleRow("autoNext", "自动下一频道", "线路全部无响应时自动切下一台", $autoNextChannel)
                toggleRow("infoCard", "频道信息卡片", "下方信息长条", $showInfoCard)
                toggleRow("record", "记录播放进度", "记录最近播放", $recordProgress)
                toggleRow("blackZap", "换台时黑屏", "关=旧画面垫底无缝换台", $blackOnZap)
                cycleRow("aspect", "默认纵横比", (AspectMode(rawValue: aspectModeRaw) ?? .original).label) {
                    let all = AspectMode.allCases
                    let i = all.firstIndex(where: { $0.rawValue == aspectModeRaw }) ?? 0
                    aspectModeRaw = all[(i + 1) % all.count].rawValue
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
                toggleRow("preview", "显示预览图", "首页频道预览截图", $showPreview)
                toggleRow("groupLabel", "显示分组", "卡片右下分组名", $showGroupLabel)
                toggleRow("previewAnim", "预览图加载动画", "预览图淡入", $previewAnim)
                toggleRow("appLogo", "App 台标", "卡片显示台标", $appLogo)
                toggleRow("qualityBadge", "清晰度徽标", "信息长条频道名旁显示清晰度", $showQualityBadge)
    }

    @ViewBuilder var guideSection: some View {
                sectionTitle("节目单")
                toggleRow("autoEPG", "自动加载 EPG", "后台刷新节目单", $autoEPG)
                infoRow("默认 EPG", "192.168.6.2:8082")
    }

    @ViewBuilder var configSection: some View {
                sectionTitle("配置")
                infoRow("电信TV", "订阅 · \(store.channels.count) 频道 · \(store.groups.count) 分组 · 使用中")
                infoRow("1905 网络源", "备源 · 同名台合并为备选线路 · 使用中")
                cycleRow("refreshCfg", "刷新配置", refreshed ? "已刷新" : "") {
                    refreshed = true
                    Task { await store.load() }
                }
    }

    @ViewBuilder var advancedSection: some View {
                sectionTitle("高级设置")
                toggleRow("srcAddr", "显示源地址", "备选线路面板显示完整地址", $showSourceAddress)
                infoRow("iCloud 同步", "侧载签名不支持")
                infoRow("HomePod 模式", "不支持")
                infoRow("关于", "电信TV \(version) · VLCKit 内核")
    }
}

