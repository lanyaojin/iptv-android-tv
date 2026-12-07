package com.ying.iptv.nas;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** NAS 媒体文件类型识别。纯静态、无 Android 依赖，便于单测。 */
public final class MediaType {

    /** 可直接交给 ExoPlayer 播放的视频扩展名。 */
    private static final Set<String> VIDEO = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "mp4", "m4v", "mkv", "avi", "mov", "wmv", "flv", "webm",
            "ts", "m2ts", "mts", "mpg", "mpeg", "vob", "rmvb", "rm", "3gp")));

    /** .strm 文本文件：内容是一行 URL，不是视频本身。 */
    private static final String STRM = "strm";

    /** 常见的海报图片扩展名（与影片同名时用作封面）。 */
    private static final Set<String> IMAGE = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "jpg", "jpeg", "png", "webp", "bmp")));

    private MediaType() {}

    /** 取小写扩展名，不含点；无扩展名返回空串。 */
    public static String extensionOf(String name) {
        if (name == null) return "";
        String base = name;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) base = base.substring(slash + 1);
        int dot = base.lastIndexOf('.');
        if (dot < 0 || dot == base.length() - 1) return "";
        return base.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean isVideo(String name) {
        return VIDEO.contains(extensionOf(name));
    }

    public static boolean isStrm(String name) {
        return STRM.equals(extensionOf(name));
    }

    public static boolean isImage(String name) {
        return IMAGE.contains(extensionOf(name));
    }

    /** 可列入网格的条目：视频或 .strm。 */
    public static boolean isPlayable(String name) {
        return isVideo(name) || isStrm(name);
    }
}
