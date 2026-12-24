import SwiftUI

// 2.2.0 备用源自动接管决策器（借鉴 APL-TV 行为，不抄代码）：
// 每个源在一次接管会话中只试一次（tried 集合），用户选台/换台时重置。
// 全部试完后退避重试，首帧成功即清空 tried 恢复健康状态。
// 纯逻辑 ObservableObject，可单测。
@MainActor
final class SourceFailoverCoordinator: ObservableObject {
    @Published private(set) var tried: Set<String> = []
    @Published private(set) var switchMessage: String?

    /// 用户选台/换台时重置接管状态
    func reset() {
        tried.removeAll()
        switchMessage = nil
    }

    /// 标记当前源为已试
    func markTried(_ url: URL) {
        tried.insert(url.absoluteString)
    }

    /// 从已排序的源列表中挑下一个未试过的候选（跳过当前索引）
    /// - Returns: 候选源索引，无可用候选返回 nil
    func nextCandidate(from sources: [Source], currentIndex: Int) -> Int? {
        for (i, src) in sources.enumerated() {
            if i != currentIndex && !tried.contains(src.url.absoluteString) {
                return i
            }
        }
        return nil
    }

    /// 首帧成功后清空 tried，恢复健康状态
    func onSuccess() {
        tried.removeAll()
        switchMessage = nil
    }

    /// 设置切换提示文案
    func notifySwitch(to label: String) {
        switchMessage = "已自动切换至 \(label)"
    }
}
