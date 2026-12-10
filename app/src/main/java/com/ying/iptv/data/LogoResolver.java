package com.ying.iptv.data;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 网络版台标映射：源站 logo 自带深色不透明底，在半透明卡片上是一块黑块；
 * 电信台标库（PVE /opt/iptv/logos，经 8080/logos 提供）是透明底，
 * 按频道名映射优先用它，映射不到/加载失败再回退源站 logo。
 * 台标文件命名：CCTV1.png、CCTV5+.png、湖南卫视.png、安徽卫视.png 等。
 */
public final class LogoResolver {

    private static final String BASE = com.ying.iptv.BuildConfig.LOGO_BASE_URL;
    private static final Pattern CCTV_NUM = Pattern.compile("^CCTV(\\d+)(\\+)?");
    private static final Pattern CETV_NUM = Pattern.compile("^CETV(\\d+)");

    private LogoResolver() {
    }

    /** 返回电信透明台标 URL；无映射返回 null（用源站 logo）。 */
    public static String telecomLogoUrl(String channelName) {
        return telecomLogoUrl(channelName, BASE);
    }

    static String telecomLogoUrl(String channelName, String base) {
        if (channelName == null || base == null || base.isEmpty()) return null;
        // 先去尾部清晰度标记再去空格，否则「CCTV16 4K」会拼成 CCTV164K 误匹配。
        String name = channelName.trim()
                .replaceAll("(?i)[ 　]*(HD|4K|高清|标清)$", "")
                .replace(" ", "").replace("　", "");
        if (name.isEmpty()) return null;

        String file = null;
        Matcher m = CCTV_NUM.matcher(name);
        if (name.startsWith("CCTV4K")) {
            file = "CCTV4K";
        } else if (name.startsWith("CCTV8K")) {
            return null; // 台标库无 8K 台标，用源站
        } else if (m.find()) {
            file = "CCTV" + m.group(1) + (m.group(2) == null ? "" : "+");
        } else if (name.startsWith("CGTN")) {
            file = "CGTN";
        } else if ((m = CETV_NUM.matcher(name)).find()) {
            file = "CETV" + m.group(1);
        } else {
            // 卫视/省级台等：去清晰度后缀后按全名匹配台标文件，
            // 库里没有的会在加载失败时回退源站 logo。
            String stripped = name.replaceAll("(?i)(HD|4K|高清|标清)$", "");
            if (stripped.length() <= 12 && stripped.matches("[\\u4e00-\\u9fa5A-Za-z0-9+]+")) {
                file = stripped;
            }
        }
        if (file == null) return null;
        try {
            return base + URLEncoder.encode(file, "UTF-8").replace("+", "%20") + ".png";
        } catch (UnsupportedEncodingException e) {
            return null;
        }
    }
}
