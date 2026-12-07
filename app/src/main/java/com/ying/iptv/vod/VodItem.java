package com.ying.iptv.vod;

/**
 * 点播（VOD）条目数据模型 —— 架构预留，播放能力待 P3「解密突破」后再接入。
 *
 * <p>字段按本轮任务简报预留：ContentID、标题、海报、播放地址、加密标记。
 * 另加分类 / 简介 / 时长，便于将来接 EPG/VOD 目录接口时无需改模型。
 *
 * <p><b>边界</b>：这里只描述数据，不包含任何认证算法、账号、序列号、MAC、
 * 运营商地址或解密逻辑；{@code playUrl} 允许为空（表示需要目录/播放地址接口解析），
 * {@code encrypted=true} 只作标记，本轮不做任何解密尝试。
 */
public final class VodItem {

    /** 内容唯一标识（ContentID），由 VOD 目录接口给出。 */
    public final String contentId;
    /** 影片标题。 */
    public final String title;
    /** 海报地址，可为空。 */
    public final String posterUrl;
    /** 播放地址，可为空（尚未解析 / 需 P3 解密突破）。 */
    public final String playUrl;
    /** 流是否加密。true 时本 App 暂不播放。 */
    public final boolean encrypted;
    /** 所属点播分类。 */
    public final String category;
    /** 简介。 */
    public final String description;
    /** 时长（毫秒），未知为 0。 */
    public final long durationMs;

    public VodItem(
            String contentId,
            String title,
            String posterUrl,
            String playUrl,
            boolean encrypted,
            String category,
            String description,
            long durationMs) {
        this.contentId = contentId == null ? "" : contentId;
        this.title = title == null ? "" : title;
        this.posterUrl = posterUrl == null ? "" : posterUrl;
        this.playUrl = playUrl == null ? "" : playUrl;
        this.encrypted = encrypted;
        this.category = category == null ? "" : category;
        this.description = description == null ? "" : description;
        this.durationMs = Math.max(0L, durationMs);
    }

    /** 便捷构造：仅给内容 ID 与标题，其余留空、默认标记为加密（占位安全值）。 */
    public static VodItem placeholder(String contentId, String title) {
        return new VodItem(contentId, title, "", "", true, "占位", "", 0L);
    }

    /** 只有「有地址且未加密」才允许交给播放器；加密流必须等 P3 方案。 */
    public boolean isPlayable() {
        return !playUrl.isEmpty() && !encrypted;
    }

    /** 列表副标题：分类 + 状态徽标文字（UI 用）。 */
    public String metaLabel() {
        String state = encrypted ? "加密 · 待接入" : (isPlayable() ? "可播放" : "地址待解析");
        return category.isEmpty() ? state : category + " · " + state;
    }
}
