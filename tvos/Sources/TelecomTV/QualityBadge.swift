import SwiftUI

// 2.2.0 清晰度枚举（统一 ChannelGrouping.quality 与 ChannelStore.qualityScore）
// 色阶：8K=紫 / 4K=蓝 / FHD=青 / HD=绿 / SD=灰 / 普通=灰
enum TVQuality: Int, CaseIterable, Hashable {
    case sd = 0, normal = 1, hd = 2, fhd = 3, uhd4k = 4, uhd8k = 5

    var text: String {
        switch self {
        case .sd: return "SD"
        case .normal: return "普通"
        case .hd: return "HD"
        case .fhd: return "FHD"
        case .uhd4k: return "4K"
        case .uhd8k: return "8K"
        }
    }

    var color: Color {
        switch self {
        case .sd: return Color(red: 0.55, green: 0.55, blue: 0.58)
        case .normal: return Color(red: 0.50, green: 0.52, blue: 0.55)
        case .hd: return Color(red: 0.20, green: 0.78, blue: 0.45)
        case .fhd: return Color(red: 0.10, green: 0.70, blue: 0.72)
        case .uhd4k: return Color(red: 0.18, green: 0.42, blue: 0.90)
        case .uhd8k: return Color(red: 0.58, green: 0.30, blue: 0.85)
        }
    }
}

// 从台名/分组推断清晰度（单一实现，ChannelGrouping.quality 与 ChannelStore.qualityScore 共用）
func tvQuality(for name: String, group: String) -> TVQuality {
    let t = (name + " " + group).uppercased()
    if t.contains("8K") { return .uhd8k }
    if t.contains("4K") || t.contains("UHD") || t.contains("超高清") { return .uhd4k }
    if t.contains("FHD") { return .fhd }
    if t.contains("HD") || t.contains("高清") { return .hd }
    if t.contains("SD") || t.contains("标清") || t.contains("普通") { return .sd }
    return .normal
}

// 清晰度徽标：胶囊小视图，信息长条频道名旁/首页卡片/源面板通用
struct QualityBadge: View {
    let quality: TVQuality
    var active: Bool = true  // false=非当前生效源，灰显
    var body: some View {
        Text(quality.text)
            .font(.system(size: 18, weight: .bold))
            .foregroundStyle(active ? .white : .white.opacity(0.5))
            .padding(.horizontal, 8).padding(.vertical, 2)
            .background(quality.color.opacity(active ? 0.85 : 0.25))
            .clipShape(Capsule())
    }
}

// 实测分辨率档位（从 VLCKit videoSize 推断，与标称徽标并列）
func actualResolutionTier(width: Int, height: Int) -> TVQuality? {
    guard width > 0, height > 0 else { return nil }
    if height >= 2160 { return .uhd4k }
    if height >= 1080 { return .hd }
    if height >= 720 { return .hd }
    return .sd
}
