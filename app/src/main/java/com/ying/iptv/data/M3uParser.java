package com.ying.iptv.data;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 容错的 M3U / M3U8 频道列表解析器。
 *
 * 支持 #EXTINF 属性（tvg-id / tvg-name / tvg-logo / group-title）、#EXTGRP 分组、
 * 带引号内含逗号的频道名、CRLF、BOM；忽略 #EXTVLCOPT、#KODIPROP 等指令。
 */
public final class M3uParser {

    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*\"([^\"]*)\"");

    private M3uParser() {
    }

    public static Playlist parse(String text) {
        return parse(text, GroupRules.builtIn());
    }

    /** 使用指定规则解析（服务端后台规则由 PlaylistRepository 拉取后传入）。 */
    public static Playlist parse(String text, GroupRules rules) {
        List<Channel> channels = new ArrayList<>();
        if (text == null) return new Playlist(channels);
        if (text.startsWith("\uFEFF")) text = text.substring(1);

        String pendingGroup = null;
        String pendingLogo = null;
        String pendingTvgId = null;
        String pendingName = null;
        boolean awaitingUrl = false;

        for (String raw : text.split("\r?\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;

            if (line.startsWith("#EXTM3U")) continue;

            if (line.startsWith("#EXTINF")) {
                ExtInfo info = parseExtInf(line);
                pendingName = info.name;
                pendingLogo = info.logo;
                pendingTvgId = info.tvgId;
                // #EXTGRP 已经给出的分组优先保留，除非 #EXTINF 显式声明了 group-title
                if (info.group != null) pendingGroup = info.group;
                awaitingUrl = true;
                continue;
            }

            if (line.startsWith("#EXTGRP:")) {
                String g = line.substring(8).trim();
                pendingGroup = g.isEmpty() ? null : g;
                continue;
            }

            if (line.startsWith("#")) continue; // 其它指令忽略

            if (!awaitingUrl) {
                // 没有 #EXTINF 的裸地址也当作频道，避免整份源丢失
                if (isPlayable(line)) {
                    Channel.Line source = new Channel.Line(null, line, ChannelQuality.UNKNOWN);
                    channels.add(new Channel(channels.size() + 1,
                            "频道 " + (channels.size() + 1),
                            java.util.Collections.singletonList(source), null, null, null));
                }
                continue;
            }

            if (isPlayable(line)) {
                String name = (pendingName == null || pendingName.isEmpty())
                        ? "频道 " + (channels.size() + 1)
                        : pendingName;
                // 清晰度可能写在频道名后缀（CCTV1HD），也可能只写在 group-title
                // （本地电信源 group-title="HD"/"SD"，频道名同为 CCTV7）。
                // 只看频道名会让两条线都成 UNKNOWN：bestLineIndex 退化为首条、
                // 清晰度记忆失效、旧的 SD 稳定线会一直压过 HD 默认源。
                ChannelQuality quality = ChannelQuality.fromName(name);
                if (quality == ChannelQuality.UNKNOWN) {
                    quality = ChannelQuality.fromName(pendingGroup);
                }
                Channel.Line source = new Channel.Line(pendingGroup, line, quality);
                channels.add(new Channel(channels.size() + 1, name,
                        java.util.Collections.singletonList(source),
                        pendingGroup, pendingLogo, pendingTvgId));
            }

            awaitingUrl = false;
            pendingName = null;
            pendingLogo = null;
            pendingTvgId = null;
            pendingGroup = null;
        }

        return new Playlist(applyRules(mergeDuplicates(channels),
                rules == null ? GroupRules.builtIn() : rules));
    }

    /**
     * 应用分组规则：只改分组归属，线路 label 保留源站原始分组名，
     * 这样线路选择器里「央视频 / 央视」两条线仍可区分。
     */
    private static List<Channel> applyRules(List<Channel> channels, GroupRules rules) {
        List<Channel> out = new ArrayList<>(channels.size());
        for (Channel c : channels) {
            String target = rules.classify(c.name, c.group);
            if (target != null && !target.equals(c.group)) {
                out.add(new Channel(c.number, c.name, c.lines, target, c.logo, c.tvgId));
            } else {
                out.add(c);
            }
        }
        return out;
    }

    /**
     * 按 tvg-id（无 tvg-id 时按归一化频道名）合并同一频道的多条线路。
     * 合并后取首次出现的 number、name、logo、group；lines 按首次出现顺序，
     * label 取该条的 group（group 为空时用"线路"+序号）；同组内 label 重复时，
     * 后出现的 label 追加"（"+该条 name+"）"以区分（仅当该条 name 与合并后 name 不同）。
     * 合并后重编号，保证 number 从 1 起连续。
     */
    private static List<Channel> mergeDuplicates(List<Channel> channels) {
        // 只按完全相同名称归并。CCTV1 与 CCTV1HD 是两个独立频道，不归并；
        // 两个同名 CCTV1（标清/高清源）才归并为一个频道、0 键切源。
        java.util.Set<String> qualityBases = new java.util.HashSet<>();

        List<Channel> merged = new ArrayList<>();
        java.util.LinkedHashMap<String, Integer> indexByKey = new java.util.LinkedHashMap<>();
        for (Channel c : channels) {
            String key = mergeKey(c, qualityBases);
            Integer idx = indexByKey.get(key);
            if (idx == null) {
                indexByKey.put(key, merged.size());
                merged.add(c);
                continue;
            }
            Channel first = merged.get(idx);
            List<Channel.Line> lines = new ArrayList<>(first.lines);
            // 首条 label 若为空（无分组），先规范为"线路1"，避免后续显示空 label
            if (lines.get(0).label == null || lines.get(0).label.isEmpty()) {
                Channel.Line old = lines.get(0);
                lines.set(0, new Channel.Line("线路1", old.url, old.quality));
            }
            String label = (c.group == null || c.group.isEmpty())
                    ? "线路" + (lines.size() + 1) : c.group;
            if (labelTaken(lines, label) && !c.name.equals(first.name)) {
                label = label + "（" + c.name + "）";
            }
            lines.add(new Channel.Line(label, c.url, c.lineQuality(0)));
            String mergedName = mergedDisplayName(first, c);
            merged.set(idx, new Channel(first.number, mergedName, lines,
                    first.group, first.logo, first.tvgId));
        }

        // 同一频道出现 HD/4K 时，无后缀源按 SD 处理，供源选择器显示。
        List<Channel> out = new ArrayList<>(merged.size());
        for (int i = 0; i < merged.size(); i++) {
            Channel c = merged.get(i);
            boolean hasExplicitQuality = false;
            for (Channel.Line line : c.lines) {
                if (line.quality != ChannelQuality.UNKNOWN) hasExplicitQuality = true;
            }
            if (hasExplicitQuality) {
                List<Channel.Line> lines = new ArrayList<>(c.lines.size());
                for (Channel.Line line : c.lines) {
                    lines.add(line.quality == ChannelQuality.UNKNOWN
                            ? new Channel.Line(line.label, line.url, ChannelQuality.SD)
                            : line);
                }
                c = new Channel(i + 1, c.name, lines, c.group, c.logo, c.tvgId);
            } else {
                c = new Channel(i + 1, c.name, c.lines, c.group, c.logo, c.tvgId);
            }
            out.add(c);
        }
        return out;
    }

    private static String mergedDisplayName(Channel first, Channel incoming) {
        String firstBase = ChannelQuality.normalizeBaseKey(first.name);
        String incomingBase = ChannelQuality.normalizeBaseKey(incoming.name);
        if (!firstBase.equals(incomingBase)) return first.name;
        boolean firstMarked = first.lineQuality(0) != ChannelQuality.UNKNOWN;
        boolean incomingMarked = incoming.lineQuality(0) != ChannelQuality.UNKNOWN;
        if (!firstMarked && !incomingMarked) return first.name;
        String source = !firstMarked ? first.name : incoming.name;
        return ChannelQuality.baseName(source);
    }

    /**
     * 归并键：清晰度基名优先于 tvg-id。CCTV1 与 CCTV1HD 即使源站写了不同的 tvg-id
     * 也必须归并；没有清晰度后缀时才按 tvg-id 归并，且必须同时校验基名，
     * 防止源站把同一个 tvg-id 复用给两个不同频道时误合并。
     */
    private static String mergeKey(Channel c, java.util.Set<String> qualityBases) {
        String base = ChannelQuality.normalizeBaseKey(c.name);
        if (qualityBases.contains(base)) return "base:" + base;
        if (c.tvgId != null && !c.tvgId.isEmpty()) return "id:" + c.tvgId + "|base:" + base;
        String name = c.name == null ? "" : c.name.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
        return "name:" + name;
    }

    private static boolean labelTaken(List<Channel.Line> lines, String label) {
        for (Channel.Line l : lines) {
            if (label.equals(l.label)) return true;
        }
        return false;
    }

    private static boolean isPlayable(String line) {
        if (line.startsWith("#")) return false;
        String lower = line.toLowerCase();
        return lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("rtsp://")
                || lower.startsWith("rtmp://")
                || lower.startsWith("udp://")
                || lower.startsWith("rtp://")
                || lower.startsWith("file://");
    }

    private static ExtInfo parseExtInf(String line) {
        int comma = firstCommaOutsideQuotes(line);
        String meta = comma > 0 ? line.substring(0, comma) : line;
        String name = comma > 0 ? line.substring(comma + 1).trim() : "";

        String group = null, logo = null, tvgId = null, tvgName = null;
        Matcher m = ATTR.matcher(meta);
        while (m.find()) {
            String key = m.group(1).toLowerCase();
            String value = m.group(2).trim();
            if (value.isEmpty()) continue;
            switch (key) {
                case "group-title":
                    group = value;
                    break;
                case "tvg-logo":
                    logo = value;
                    break;
                case "tvg-id":
                    tvgId = value;
                    break;
                case "tvg-name":
                    tvgName = value;
                    break;
                default:
                    break;
            }
        }
        if (name.isEmpty()) name = tvgName != null ? tvgName : "";
        return new ExtInfo(name, group, logo, tvgId);
    }

    /** 找到引号外的第一个逗号：属性区与频道名的分隔符（频道名可再含逗号）。 */
    private static int firstCommaOutsideQuotes(String line) {
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') inQuotes = !inQuotes;
            else if (c == ',' && !inQuotes) return i;
        }
        return -1;
    }

    private static final class ExtInfo {
        final String name, group, logo, tvgId;

        ExtInfo(String name, String group, String logo, String tvgId) {
            this.name = name;
            this.group = group;
            this.logo = logo;
            this.tvgId = tvgId;
        }
    }
}
