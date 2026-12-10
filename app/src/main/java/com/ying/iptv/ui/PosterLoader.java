package com.ying.iptv.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import com.ying.iptv.nas.NasBrowser;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 从 NAS 加载海报小图：内存缓存 + 后台线程 + 采样解码，避免电视 OOM。 */
public final class PosterLoader {

    private static final int MAX_SIDE = 320;
    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(6 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final java.util.Map<String, Long> SCRAPE_FAILED = new ConcurrentHashMap<>();
    private static final Set<String> SCRAPE_QUEUED = ConcurrentHashMap.newKeySet();
    private static final Object RATE_LOCK = new Object();
    private static long lastScrapeAt;
    private static volatile File cacheDir;

    private PosterLoader() {}

    /** 应用启动时注入磁盘缓存目录（海报刮削结果跨重启复用）。 */
    public static void init(android.content.Context context) {
        cacheDir = new File(context.getCacheDir(), "posters");
    }

    /**
     * NAS 无 poster/nfo 时按片名在线刮削海报（豆瓣搜索建议接口，无需 key）：
     * 优先标题全等匹配，其次首条；结果落磁盘缓存，失败记负缓存不再重试。
     * 分类文件夹名（电影/电视剧等）不刮，避免错图。
     */
    public static void loadScraped(ImageView view, android.view.View placeholder, String title) {
        if (view == null || title == null || title.trim().isEmpty()
                || isCategoryName(title) || recentlyFailed(title)) {
            if (view != null) view.setImageDrawable(null);
            return;
        }
        String key = "scrape:" + title;
        Bitmap cached = CACHE.get(key);
        if (cached != null) {
            view.setTag(key);
            view.setImageBitmap(cached);
            if (placeholder != null) placeholder.setVisibility(android.view.View.GONE);
            return;
        }
        view.setTag(key);
        view.setImageDrawable(null);
        if (!SCRAPE_QUEUED.add(title)) return;
        POOL.execute(() -> {
            Bitmap bitmap = scrape(title);
            if (bitmap == null) {
                try { Thread.sleep(900); } catch (InterruptedException ignored) {}
                bitmap = scrape(title);
            }
            SCRAPE_QUEUED.remove(title);
            if (bitmap == null) {
                SCRAPE_FAILED.put(title, System.currentTimeMillis());
                return;
            }
            final Bitmap result = bitmap;
            CACHE.put(key, result);
            MAIN.post(() -> {
                if (key.equals(view.getTag())) {
                    view.setImageBitmap(result);
                    if (placeholder != null) {
                        placeholder.setVisibility(android.view.View.GONE);
                    }
                }
            });
        });
    }

    private static boolean recentlyFailed(String title) {
        Long at = SCRAPE_FAILED.get(title);
        return at != null && System.currentTimeMillis() - at < 5 * 60 * 1000L;
    }

    /** 豆瓣接口限流：全局串行节流，避免整墙并发触发反爬。 */
    private static void throttle() {
        synchronized (RATE_LOCK) {
            long wait = lastScrapeAt + 400 - System.currentTimeMillis();
            if (wait > 0) {
                try { Thread.sleep(wait); } catch (InterruptedException ignored) {}
            }
            lastScrapeAt = System.currentTimeMillis();
        }
    }

    private static boolean isCategoryName(String title) {
        switch (title.trim()) {
            case "test": case "华语电影": case "奈飞": case "好莱坞": case "学习":
            case "电影": case "电视剧": case "纪录片": case "综艺": case "韩剧":
                return true;
            default:
                return false;
        }
    }

    private static Bitmap scrape(String title) {
        try {
            File cachedFile = cacheFile(title);
            if (cachedFile != null && cachedFile.isFile() && cachedFile.length() > 0) {
                try (InputStream in = new FileInputStream(cachedFile)) {
                    return decodeBytes(readAll(in));
                }
            }
            String query = cleanQuery(title);
            String api = "https://movie.douban.com/j/subject_suggest?q="
                    + URLEncoder.encode(query, "UTF-8");
            throttle();
            String json = httpText(api);
            if (json == null) return null;
            JSONArray array = new JSONArray(json);
            String img = null;
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                String candidate = item.optString("img");
                if (candidate.isEmpty()) continue;
                if (img == null) img = candidate;
                if (query.equals(item.optString("title"))) {
                    img = candidate;
                    break;
                }
            }
            if (img == null) return null;
            byte[] data = httpBytes(img);
            if (data == null) return null;
            if (cachedFile != null) {
                try {
                    cachedFile.getParentFile().mkdirs();
                    try (FileOutputStream out = new FileOutputStream(cachedFile)) {
                        out.write(data);
                    }
                } catch (Exception ignored) {
                }
            }
            return decodeBytes(data);
        } catch (Exception e) {
            return null;
        }
    }

    /** 去掉片名尾部年份括号，提高豆瓣匹配率。 */
    private static String cleanQuery(String title) {
        return title.trim().replaceAll("[（(]\\d{4}[）)]\\s*$", "").trim();
    }

    private static File cacheFile(String title) {
        if (cacheDir == null) return null;
        return new File(cacheDir, Integer.toHexString(title.hashCode()) + ".jpg");
    }

    private static String httpText(String url) throws Exception {
        byte[] data = httpBytes(url);
        return data == null ? null : new String(data, StandardCharsets.UTF_8);
    }

    private static byte[] httpBytes(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 9; TV) AppleWebKit/537.36 Chrome/120 Safari/537.36");
        conn.setRequestProperty("Referer", "https://movie.douban.com/");
        try (InputStream in = conn.getInputStream()) {
            return readAll(in);
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n, total = 0;
        while ((n = in.read(buf)) >= 0) {
            bos.write(buf, 0, n);
            total += n;
            if (total > 4 * 1024 * 1024) break;
        }
        return bos.toByteArray();
    }

    private static Bitmap decodeBytes(byte[] data) {
        if (data == null || data.length == 0) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    public static void load(ImageView view, NasBrowser browser, String path) {
        if (view == null || browser == null || path == null || path.isEmpty()) {
            if (view != null) view.setImageDrawable(null);
            return;
        }
        Bitmap cached = CACHE.get(path);
        if (cached != null) {
            view.setTag(path);
            view.setImageBitmap(cached);
            return;
        }
        view.setTag(path);
        view.setImageDrawable(null);
        POOL.execute(() -> {
            Bitmap bitmap = decode(browser, path);
            if (bitmap == null) return;
            CACHE.put(path, bitmap);
            MAIN.post(() -> {
                if (path.equals(view.getTag())) view.setImageBitmap(bitmap);
            });
        });
    }

    private static Bitmap decode(NasBrowser browser, String path) {
        InputStream in = null;
        try {
            in = browser.openRead(path);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) >= 0) {
                bos.write(buf, 0, n);
                total += n;
                if (total > 4 * 1024 * 1024) break; // 限制异常大图
            }
            byte[] data = bos.toByteArray();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
