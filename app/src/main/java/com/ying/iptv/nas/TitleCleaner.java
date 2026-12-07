package com.ying.iptv.nas;

/** 影片标题清洗：去掉扩展名、常见清晰度/版本标记，让海报墙显示干净的名字。 */
public final class TitleCleaner {

    private TitleCleaner() {}

    /** 去掉扩展名与尾部分组标签，返回用于展示的标题。 */
    public static String clean(String fileName) {
        if (fileName == null) return "";
        String name = fileName;
        // 去掉路径
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        // 去掉扩展名
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        // 去掉常见尾部标记：[...]、(...)、【...】（清晰度、音轨、组名）
        name = stripTrailingGroups(name);
        // 去掉分辨率/编码关键词
        name = name.replaceAll("(?i)\\b(2160p|1080p|720p|480p|4k|uhd|hdr10|hdr|bluray|blu-ray|"
                + "webrip|web-dl|webdl|hdtv|x264|x265|h264|h265|hevc|remux|dvdrip|"
                + "aac|dts|ac3|truehd|atmos|10bit|8bit)\\b", " ");
        // 压缩空白与分隔符
        name = name.replaceAll("[._]+", " ").replaceAll("\\s+", " ").trim();
        // 去掉首尾残留的分隔符
        name = name.replaceAll("^[\\s\\-–—·]+|[\\s\\-–—·]+$", "");
        return name;
    }

    private static String stripTrailingGroups(String s) {
        String result = s;
        boolean changed = true;
        while (changed) {
            changed = false;
            String t = result.trim();
            if (t.endsWith("]")) {
                int open = t.lastIndexOf('[');
                if (open >= 0) {
                    result = t.substring(0, open);
                    changed = true;
                }
            } else if (t.endsWith(")")) {
                int open = t.lastIndexOf('(');
                if (open >= 0) {
                    result = t.substring(0, open);
                    changed = true;
                }
            } else if (t.endsWith("】")) {
                int open = t.lastIndexOf('【');
                if (open >= 0) {
                    result = t.substring(0, open);
                    changed = true;
                }
            }
        }
        return result;
    }
}
