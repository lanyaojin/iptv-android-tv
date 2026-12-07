package com.ying.iptv.nas;

import java.util.Locale;

/** .strm 解析：文件内容是一行 URL 文本，可能带 BOM、空白行或换行。 */
public final class StrmParser {

    private StrmParser() {}

    /**
     * 从 .strm 文本中取出第一条可用的播放地址。
     * 规则：去掉 BOM 与首尾空白后按行拆分，返回第一条以 http/https/rtsp/rtmp/ftp 开头的非空行。
     * 找不到返回 null。
     */
    public static String parseUrl(String text) {
        if (text == null) return null;
        String cleaned = stripBom(text);
        String[] lines = cleaned.split("\\r?\\n");
        for (String line : lines) {
            String t = line == null ? "" : line.trim();
            if (t.isEmpty()) continue;
            // 支持注释行（# 开头）跳过，取第一条真实地址
            if (t.startsWith("#")) continue;
            if (looksLikeUrl(t)) return t;
        }
        return null;
    }

    /** 去除 UTF-8 BOM 及常见全角/半角空白。 */
    public static String stripBom(String text) {
        if (text == null) return "";
        String s = text;
        if (!s.isEmpty() && s.charAt(0) == '﻿') s = s.substring(1);
        return s;
    }

    public static boolean looksLikeUrl(String t) {
        if (t == null) return false;
        String lower = t.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("rtsp://") || lower.startsWith("rtmp://")
                || lower.startsWith("ftp://");
    }
}
