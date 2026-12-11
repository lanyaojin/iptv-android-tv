package com.ying.iptv.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.ying.iptv.BuildConfig;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.MessageDigest;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 直播源加载：优先本地缓存，必要时下载并缓存。 */
public final class PlaylistRepository {

    public interface Callback {
        /** 开始加载；fromNetwork 表示需要联网下载。 */
        void onLoading(boolean fromNetwork);

        void onSuccess(Playlist playlist, boolean fromCache);

        void onError(String message);
    }

    private static final String UA = "IPTV/1.0 (Android TV)";
    private static final long CACHE_TTL_MS = 6L * 60 * 60 * 1000; // 6 小时
    private static final int MAX_BYTES = 32 * 1024 * 1024;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private PlaylistRepository() {
    }

    public static void load(Context context, String url, boolean forceRefresh, Callback callback) {
        Context app = context.getApplicationContext();
        boolean hasCache = cacheFile(app, url).isFile();
        MAIN.post(() -> callback.onLoading(forceRefresh || !hasCache));

        EXECUTOR.execute(() -> {
            Playlist primary;
            try {
                primary = loadOne(app, url, forceRefresh, true);
            } catch (Exception e) {
                MAIN.post(() -> callback.onError(describe(e)));
                return;
            }
            // 电信源先上屏：双源融合绝不拖慢主力源启动与换台。
            MAIN.post(() -> callback.onSuccess(primary, !forceRefresh));
            String supplementUrl = Prefs.get(app).getSupplementUrl();
            if (!shouldFuse(url, supplementUrl)) return;
            try {
                Playlist supplement = loadOne(app, supplementUrl,
                        forceRefresh, false);
                Playlist merged = PlaylistFusion.merge(primary, supplement);
                // 无新增频道也要回送融合结果：同频道多了 1905 备源。
                if (merged != null) {
                    MAIN.post(() -> callback.onSuccess(merged, !forceRefresh));
                }
            } catch (Exception ignored) {
                // 1905 补充源失败静默：电信主力源照常看，不弹错不打断。
            }
        });
    }

    /** 仅电信版默认机顶盒源做双源融合；用户手动切的其它源不混入。 */
    private static boolean shouldFuse(String url, String supplementUrl) {
        // 补充源地址只认用户手动填写的值；未填写则不融合，绝不预置。
        return !BuildConfig.NETWORK_FLAVOR
                && supplementUrl != null
                && !supplementUrl.isEmpty()
                && BuildConfig.DEFAULT_SOURCE_URL.equals(url);
    }

    private static Playlist loadOne(Context app, String url, boolean forceRefresh,
                                    boolean fetchRules) throws Exception {
        File cache = cacheFile(app, url);
        File rulesCache = new File(cache.getAbsolutePath() + ".rules");
        boolean hasCache = cache.isFile();
        try {
            boolean fresh = hasCache && !forceRefresh
                    && System.currentTimeMillis() - cache.lastModified() < CACHE_TTL_MS;
            if (fresh) {
                String remote = fetchRules && rulesCache.isFile() ? readFile(rulesCache) : null;
                Playlist playlist = M3uParser.parse(readFile(cache),
                        GroupRules.withServerJson(remote));
                if (!playlist.isEmpty()) return playlist;
            }

            String text = download(url);
            // 同源后台的自定义分组规则：用户在 admin 里改，刷新订阅即同步到客户端。
            // 接口不存在/超时/返回异常时静默退化成内置规则，绝不影响频道加载。
            String remote = fetchRules ? fetchGroupRules(url) : null;
            GroupRules rules = GroupRules.withServerJson(remote);
            Playlist playlist = M3uParser.parse(text, rules);
            if (playlist.isEmpty()) throw new IOException("该地址未解析到直播频道");
            writeFile(cache, text);
            if (fetchRules) {
                // 写空规则表示"服务端没有规则"，避免删除规则后仍沿用上次的缓存
                writeFile(rulesCache, remote == null ? "{\"success\":true,\"data\":[]}" : remote);
            }
            return playlist;
        } catch (Exception e) {
            // 网络失败时退回旧缓存，保证电视上仍有台可看
            if (hasCache) {
                try {
                    String remote = fetchRules && rulesCache.isFile()
                            ? readFile(rulesCache) : null;
                    Playlist playlist = M3uParser.parse(readFile(cache),
                            GroupRules.withServerJson(remote));
                    if (!playlist.isEmpty()) return playlist;
                } catch (Exception ignored) {
                }
            }
            throw e;
        }
    }


    /** 读取同源 admin 后台的「关键字自动分组规则」；失败返回 null。 */
    private static String fetchGroupRules(String playlistUrl) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(playlistUrl);
            String scheme = u.getProtocol();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return null;
            URL api = new URL(scheme + "://" + u.getAuthority() + "/api/group-keyword-rules");
            conn = (HttpURLConnection) api.openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream()) {
                String body = new String(readAll(in), Charset.forName("UTF-8"));
                return body.contains("\"data\"") ? body : null;
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 清空某个源的缓存，供切换源/刷新使用。 */
    public static void invalidate(Context context, String url) {
        File f = cacheFile(context.getApplicationContext(), url);
        if (f.isFile()) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    private static String download(String address) throws IOException {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(address);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            try (InputStream in = conn.getInputStream()) {
                byte[] bytes = readAll(in);
                if (bytes.length == 0) throw new IOException("内容为空");
                return decode(bytes);
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("文件过大");
        }
        return out.toByteArray();
    }

    /** 优先 UTF-8；出现替换字符时按 GBK 重解，兼容老式源。 */
    private static String decode(byte[] bytes) {
        int offset = (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) ? 3 : 0;
        String utf8 = new String(bytes, offset, bytes.length - offset, Charset.forName("UTF-8"));
        if (utf8.indexOf('\uFFFD') < 0) return utf8;
        try {
            String gbk = new String(bytes, offset, bytes.length - offset, Charset.forName("GBK"));
            if (gbk.indexOf('\uFFFD') < 0) return gbk;
        } catch (Exception ignored) {
        }
        return utf8;
    }

    private static String describe(Exception e) {
        if (e instanceof java.net.SocketTimeoutException) return "连接超时";
        if (e instanceof java.net.UnknownHostException) return "无法解析域名";
        if (e instanceof java.net.ConnectException) return "无法连接服务器";
        String msg = e.getMessage();
        return (msg == null || msg.isEmpty()) ? e.getClass().getSimpleName() : msg;
    }

    private static File cacheFile(Context context, String url) {
        return new File(context.getCacheDir(), "playlist_v116_" + md5(url) + ".m3u");
    }

    private static String md5(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(text.getBytes(Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(text.hashCode());
        }
    }

    private static String readFile(File file) throws IOException {
        try (InputStream in = new java.io.FileInputStream(file)) {
            return decode(readAll(in));
        }
    }

    private static void writeFile(File file, String text) {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(Charset.forName("UTF-8")));
        } catch (IOException ignored) {
        }
    }

    /** 便捷方法：返回当前源地址；未配置源时返回 null。 */
    public static String currentUrl(Context context) {
        Source source = Prefs.get(context).currentSource();
        return source != null ? source.url : null;
    }
}
