package com.ying.iptv.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 极简频道图标加载器：内存 LRU + 线程池 + 采样解码，避免低配电视 OOM。 */
public final class ImageLoader {

    private static final int MAX_HEIGHT = 96;
    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(8 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };

    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    /** 加载失败的 URL（台标库无此频道等），避免列表滚动时反复请求 404。 */
    private static final Set<String> FAILED =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ImageLoader() {
    }

    public static void load(ImageView view, String url) {
        load(view, url, null);
    }

    /** 优先加载 primary（如电信透明台标），失败/不存在时回退 fallback（源站 logo）。 */
    public static void load(ImageView view, String primary, String fallback) {
        String url = primary;
        if (url == null || url.isEmpty() || FAILED.contains(url)) url = fallback;
        if (url == null || url.isEmpty()) {
            view.setTag(null);
            view.setImageDrawable(null);
            return;
        }
        Bitmap cached = CACHE.get(url);
        if (cached != null) {
            view.setTag(url);
            view.setImageBitmap(cached);
            return;
        }
        final String target = url;
        final String backup = target.equals(fallback) ? null : fallback;
        view.setTag(target);
        view.setImageDrawable(null);
        POOL.execute(() -> {
            Bitmap bitmap = fetch(target);
            if (bitmap == null) {
                FAILED.add(target);
                if (backup != null && !backup.isEmpty()) {
                    MAIN.post(() -> {
                        if (target.equals(view.getTag())) load(view, backup, null);
                    });
                }
                return;
            }
            CACHE.put(target, bitmap);
            MAIN.post(() -> {
                if (target.equals(view.getTag())) view.setImageBitmap(bitmap);
            });
        });
    }

    private static Bitmap fetch(String address) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(address).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "IPTV/1.0 (Android TV)");
            conn.setInstanceFollowRedirects(true);
            byte[] data = readAll(conn.getInputStream());
            if (data.length == 0) return null;

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outHeight <= 0) return null;

            int sample = 1;
            while (bounds.outHeight / sample > MAX_HEIGHT * 2) sample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(16 * 1024);
        byte[] buf = new byte[8 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 2 * 1024 * 1024) break;
        }
        in.close();
        return out.toByteArray();
    }
}
