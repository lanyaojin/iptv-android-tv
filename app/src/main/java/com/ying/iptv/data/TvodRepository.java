package com.ying.iptv.data;

import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 回看节目单：独立异步加载同主机 8082 回看服务 /tvod/list，
 * 不混入直播列表、不阻塞切台。失败静默（无回看标记）。
 */
public final class TvodRepository {

    public static final class Program {
        public final String channelName;
        public final String date;  // MM-dd, may be empty
        public final String start; // HH:mm
        public final String end;   // HH:mm
        public final String title; // program name, may be empty
        public final String url;

        Program(String channelName, String date, String start, String end, String title, String url) {
            this.channelName = channelName;
            this.date = date;
            this.start = start;
            this.end = end;
            this.title = title;
            this.url = url;
        }
    }

    public interface Callback {
        void onLoaded(Map<String, List<Program>> byChannel);
    }

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Pattern TVG_NAME = Pattern.compile("tvg-name=\"([^\"]*)\"");
    private static final Pattern TIME_RANGE = Pattern.compile("(?:(\\d{2}-\\d{2})\\s+)?(\\d{2}:\\d{2})-(\\d{2}:\\d{2})(?:\\s+(.*))?$");

    private TvodRepository() {
    }

    /** 频道名归一化：CCTV-1HD / CCTV1 / CCTV-1 统一为 CCTV1；去 HD/4K/空格/连字符。 */
    public static String normalize(String name) {
        if (name == null) return "";
        String n = name.trim().toUpperCase(Locale.ROOT)
                .replace("-", "").replace(" ", "").replace("＋", "+");
        if (n.endsWith("HD")) n = n.substring(0, n.length() - 2);
        if (n.endsWith("4K") && !n.equals("CCTV4K")) n = n.substring(0, n.length() - 2);
        return n;
    }

    public static void load(String playlistUrl, Callback callback) {
        EXECUTOR.execute(() -> {
            Map<String, List<Program>> result = new LinkedHashMap<>();
            try {
                URL u = new URL(playlistUrl);
                String host = u.getHost();
                boolean lan = host.startsWith("192.168.") || host.startsWith("10.")
                        || host.startsWith("172.");
                if (!lan) {
                    Map<String, List<Program>> empty = result;
                    MAIN.post(() -> callback.onLoaded(empty));
                    return;
                }
                String text = download(u.getProtocol() + "://" + host + ":8082/tvod/list");
                result = parse(text);
            } catch (Exception ignored) {
            }
            Map<String, List<Program>> out = result;
            MAIN.post(() -> callback.onLoaded(out));
        });
    }

    static Map<String, List<Program>> parse(String text) {
        Map<String, List<Program>> map = new LinkedHashMap<>();
        String name = null, date = "", start = null, end = null, title = "";
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXTINF")) {
                Matcher m = TVG_NAME.matcher(line);
                name = m.find() ? m.group(1) : null;
                Matcher t = TIME_RANGE.matcher(line);
                if (t.find()) {
                    date = t.group(1) != null ? t.group(1) : "";
                    start = t.group(2);
                    end = t.group(3);
                    title = t.group(4) != null ? t.group(4).trim() : "";
                } else {
                    start = end = null;
                }
            } else if (line.startsWith("http") && name != null && start != null) {
                List<Program> list = map.computeIfAbsent(normalize(name), k -> new ArrayList<>());
                boolean dup = false;
                for (Program existing : list) {
                    if (existing.date.equals(date) && existing.start.equals(start) && existing.end.equals(end)) { dup = true; break; }
                }
                if (!dup) list.add(new Program(name, date, start, end, title, line));
                name = start = end = null;
            }
        }
        return map;
    }

    private static String download(String address) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(address).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "IPTV/1.0 (Android TV)");
            if (conn.getResponseCode() != 200) throw new Exception("HTTP " + conn.getResponseCode());
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return new String(out.toByteArray(), Charset.forName("UTF-8"));
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
