package com.ying.iptv.vod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * VOD 数据门面（注入点）。UI 只依赖这里，不直接持有某个具体实现。
 *
 * <p>当前默认是 {@link PendingVodApi}（占位、不联网）。P3 拿到真实 EPG/VOD 接口、
 * 完成认证与解密方案后，只需实现一个 {@link VodApi} 并调用 {@link #setApi(VodApi)}，
 * 栏目 UI 与数据模型都不用改。
 */
public final class VodCatalog {

    private static VodApi api = new PendingVodApi();

    private VodCatalog() {}

    public static VodApi api() {
        return api;
    }

    public static void setApi(VodApi implementation) {
        api = implementation == null ? new PendingVodApi() : implementation;
    }

    /** 给占位 UI 用的当前接入状态说明。 */
    public static String status() {
        return api.status();
    }

    /**
     * 占位列表：<b>明确标注为示例，不是真实影片</b>。只用于让点播栏目在接口未接入时
     * 也能呈现可导航的网格，避免误以为已能播电信点播。
     */
    public static List<VodItem> placeholderItems() {
        List<VodItem> items = new ArrayList<>();
        items.add(VodItem.placeholder("placeholder-1", "示例占位 · 电影"));
        items.add(VodItem.placeholder("placeholder-2", "示例占位 · 连续剧"));
        items.add(VodItem.placeholder("placeholder-3", "示例占位 · 少儿"));
        items.add(VodItem.placeholder("placeholder-4", "示例占位 · 纪录"));
        return Collections.unmodifiableList(items);
    }
}
