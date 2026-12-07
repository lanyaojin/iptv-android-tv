package com.ying.iptv.vod;

import java.util.List;

/**
 * EPG / VOD 数据接口契约 —— <b>接口定义先行</b>。
 *
 * <p>本轮（P1）只定义 App 侧需要的能力边界，<b>不实现任何真实请求</b>。原因见任务简报 P0：
 * <ul>
 *   <li>EPG 门户认证依赖机顶盒浏览器内置对象 {@code GetAuthInfo(seed)}，算法未公开，
 *       且需要业务密码；本 App 不实现、不猜测、不暴力破解。</li>
 *   <li>EPG JSON API（8082 端口）只对机顶盒 PPPoE 私网开放，外部/局域网不可达，
 *       真实目录接口与返回结构尚未抓包确认。</li>
 *   <li>VOD 视频流已确认加密（非明文 TS、无 HTTP/GET、私有握手），播放地址解析与解密
 *       属于 P3，待方案突破后再填实现。</li>
 * </ul>
 *
 * <p>因此本接口不含、也不允许实现类写入任何真实 EPG 地址、业务账号、序列号、MAC、
 * 密码、token 或解密密钥。真实接口拿到后，只需提供一个新实现类并通过
 * {@link VodCatalog#setApi(VodApi)} 注入，UI 层无需改动。
 */
public interface VodApi {

    /** 回调：成功返回结果，或明确给出「尚未接入」的原因（不抛异常、不吞错误）。 */
    interface Callback<T> {
        void onSuccess(T result);

        void onUnavailable(String reason);
    }

    /** 点播分类（例如「电影」「电视剧」「少儿」）。 */
    final class Category {
        public final String id;
        public final String title;
        public final int itemCount;

        public Category(String id, String title, int itemCount) {
            this.id = id == null ? "" : id;
            this.title = title == null ? "" : title;
            this.itemCount = Math.max(0, itemCount);
        }
    }

    /** 点播目录：列出可用分类。真实接口待抓包确认。 */
    void listCategories(Callback<List<Category>> callback);

    /** 某个分类下的点播条目。真实接口待抓包确认。 */
    void listItems(String categoryId, Callback<List<VodItem>> callback);

    /**
     * 把 {@link VodItem} 解析成可交给播放器的地址。
     * 真实实现依赖 EPG 会话与（可能的）解密方案，属于 P3；本轮一律返回「未接入」。
     */
    void resolvePlayUrl(VodItem item, Callback<String> callback);

    /** 当前接入状态的中文短描述，供占位 UI 显示；不为空。 */
    String status();
}
