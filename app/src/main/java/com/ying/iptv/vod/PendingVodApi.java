package com.ying.iptv.vod;

import java.util.List;

/**
 * 占位的 EPG / VOD 客户端实现 —— <b>不发起任何网络请求</b>。
 *
 * <p>所有方法只回「尚未接入」，用于让点播栏目 UI 在真实接口/解密方案落地前也能
 * 完整呈现、可导航、可测试。此处刻意不写任何服务器地址、账号、序列号、MAC、
 * 业务密码、token 或解密密钥：这些要么未知、要么属于 P3 突破范围，简报明确要求
 * 不猜测、不暴力破解、不碰运营商服务器。
 */
public final class PendingVodApi implements VodApi {

    private static final String REASON =
            "EPG/VOD 真实接口尚未抓包确认，认证与流加密方案未突破（P3）";

    @Override
    public void listCategories(Callback<List<Category>> callback) {
        callback.onUnavailable(REASON);
    }

    @Override
    public void listItems(String categoryId, Callback<List<VodItem>> callback) {
        callback.onUnavailable(REASON);
    }

    @Override
    public void resolvePlayUrl(VodItem item, Callback<String> callback) {
        callback.onUnavailable(REASON);
    }

    @Override
    public String status() {
        return "点播栏目已就绪 · 目录接口待抓包 · 播放待解密突破";
    }
}
