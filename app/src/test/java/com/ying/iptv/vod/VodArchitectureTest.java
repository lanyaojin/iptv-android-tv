package com.ying.iptv.vod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * P1 架构骨架回归：数据模型、占位 API 契约、注入点。
 * 纯 JUnit（无 Android 依赖），保证「接口定义先行」这部分可快速验证。
 */
public class VodArchitectureTest {

    @After
    public void restoreDefaultApi() {
        VodCatalog.setApi(null); // 还原为 PendingVodApi，避免测试间互相污染
    }

    @Test
    public void modelHoldsAllReservedFieldsAndNullSafe() {
        VodItem item = new VodItem(
                "CID-001", "神偷奶爸", "http://poster", "http://play", true,
                "电影", "简介", 5_400_000L);
        assertEquals("CID-001", item.contentId);
        assertEquals("神偷奶爸", item.title);
        assertEquals("http://poster", item.posterUrl);
        assertEquals("http://play", item.playUrl);
        assertTrue(item.encrypted);
        assertEquals("电影", item.category);
        assertEquals("简介", item.description);
        assertEquals(5_400_000L, item.durationMs);

        VodItem nulls = new VodItem(null, null, null, null, false, null, null, -1);
        assertEquals("", nulls.contentId);
        assertEquals("", nulls.title);
        assertEquals("", nulls.playUrl);
        assertEquals(0L, nulls.durationMs);
    }

    @Test
    public void encryptedOrMissingUrlIsNotPlayable() {
        // 加密流（简报：9090 单播已确认加密）绝不能被当成可播放
        assertFalse(new VodItem("c", "t", "", "http://x", true, "", "", 0).isPlayable());
        assertFalse(new VodItem("c", "t", "", "", false, "", "", 0).isPlayable());
        assertTrue(new VodItem("c", "t", "", "http://x", false, "", "", 0).isPlayable());
        assertTrue(VodItem.placeholder("p", "占位").encrypted);
        assertTrue(VodItem.placeholder("p", "占位").metaLabel().contains("待接入"));
    }

    @Test
    public void pendingApiNeverReturnsDataAndHasStatus() {
        VodApi api = new PendingVodApi();
        AtomicReference<String> categoriesReason = new AtomicReference<>();
        AtomicReference<String> itemsReason = new AtomicReference<>();
        AtomicReference<String> urlReason = new AtomicReference<>();

        api.listCategories(new VodApi.Callback<List<VodApi.Category>>() {
            @Override public void onSuccess(List<VodApi.Category> result) {
                throw new AssertionError("占位实现不应返回成功结果");
            }
            @Override public void onUnavailable(String reason) { categoriesReason.set(reason); }
        });
        api.listItems("movie", new VodApi.Callback<List<VodItem>>() {
            @Override public void onSuccess(List<VodItem> result) {
                throw new AssertionError("占位实现不应返回成功结果");
            }
            @Override public void onUnavailable(String reason) { itemsReason.set(reason); }
        });
        api.resolvePlayUrl(VodItem.placeholder("p", "x"), new VodApi.Callback<String>() {
            @Override public void onSuccess(String result) {
                throw new AssertionError("占位实现不应返回播放地址");
            }
            @Override public void onUnavailable(String reason) { urlReason.set(reason); }
        });

        assertNotNull(categoriesReason.get());
        assertNotNull(itemsReason.get());
        assertNotNull(urlReason.get());
        assertFalse(api.status().isEmpty());
    }

    @Test
    public void catalogDefaultsToPendingAndCanBeReplaced() {
        assertTrue(VodCatalog.api() instanceof PendingVodApi);
        assertFalse(VodCatalog.status().isEmpty());

        // 注入一个完全独立的 VodApi 实现，验证 setApi 接受任意实现（不依赖占位类可继承）。
        VodApi fake = new VodApi() {
            @Override public void listCategories(Callback<List<Category>> cb) {
                cb.onUnavailable("test");
            }
            @Override public void listItems(String id, Callback<List<VodItem>> cb) {
                cb.onUnavailable("test");
            }
            @Override public void resolvePlayUrl(VodItem item, Callback<String> cb) {
                cb.onUnavailable("test");
            }
            @Override public String status() { return "已注入测试实现"; }
        };
        VodCatalog.setApi(fake);
        assertEquals("已注入测试实现", VodCatalog.status());
        assertEquals(fake, VodCatalog.api());

        VodCatalog.setApi(null);
        assertTrue(VodCatalog.api() instanceof PendingVodApi);
    }

    @Test
    public void placeholdersAreClearlyMarkedAsExamples() {
        List<VodItem> items = VodCatalog.placeholderItems();
        assertFalse(items.isEmpty());
        for (VodItem item : items) {
            assertTrue(item.title.contains("示例占位"));
            assertTrue(item.encrypted); // 占位条目一律标记加密，杜绝误播
            assertFalse(item.isPlayable());
        }
    }
}
