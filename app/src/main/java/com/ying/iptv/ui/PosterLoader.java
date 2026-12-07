package com.ying.iptv.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import com.ying.iptv.nas.NasBrowser;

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

    private PosterLoader() {}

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
