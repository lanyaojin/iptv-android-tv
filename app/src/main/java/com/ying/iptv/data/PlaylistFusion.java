package com.ying.iptv.data;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 电信TV双源融合：机顶盒电信源为主力，1905 内网源只补充。
 *
 * 规则（用户定版）：
 * 1. 电信频道顺序、频道号、名称、分组、台标全部保留，日常换台路径不变；
 * 2. 同一频道多源排序：电信源 &gt; 清晰度高 &gt; 连接速度好，1905 线只作备源；
 * 3. 电信没有的频道（如 CCTV8K）由 1905 补入，追加在电信频道之后，
 *    不挤占电信频道号；分类仍按原分组（央视/卫视/影视…）可达；
 * 4. 1905 线不参与 GOP 预热（预热只认电信 8081/8084 地址，见 MainActivity）。
 */
public final class PlaylistFusion {

    // 4K/8K 必须先于数字匹配，且数字后不能紧跟 K，否则 CCTV8K 会误配 CCTV8。
    private static final Pattern CCTV_NUMBER =
            Pattern.compile("^CCTV(4K|8K|\\d+\\+?)(?![0-9K+])(?:[^0-9+].*)?$");
    private static final Pattern MiguNumeric = Pattern.compile("/\\d{6,}(?:\\?.*)?$");

    private PlaylistFusion() {
    }

    public static Playlist merge(Playlist primary, Playlist supplement) {
        if (primary == null || primary.isEmpty()) return supplement;
        if (supplement == null || supplement.isEmpty()) return primary;

        List<Channel> out = new ArrayList<>();
        Map<String, Integer> indexByKey = new HashMap<>();
        for (Channel c : primary.channels) {
            List<Channel.Line> lines = new ArrayList<>();
            for (Channel.Line line : c.lines) lines.add(tagPrimary(line));
            sortLines(lines);
            indexByKey.put(canonicalKey(c.name), out.size());
            out.add(new Channel(c.number, c.name, lines, c.group, c.logo, c.tvgId));
        }

        List<Channel> supplementOnly = new ArrayList<>();
        for (Channel c : supplement.channels) {
            String key = canonicalKey(c.name);
            Integer idx = indexByKey.get(key);
            List<Channel.Line> supplementLines = new ArrayList<>();
            for (Channel.Line line : c.lines) supplementLines.add(tagSupplement(c, line));
            sortLines(supplementLines);
            if (idx == null) {
                supplementOnly.add(new Channel(0, displayName(c.name), supplementLines,
                        mapGroup(c.group), c.logo, c.tvgId));
                continue;
            }
            Channel first = out.get(idx);
            List<Channel.Line> lines = new ArrayList<>(first.lines);
            Set<String> urls = new HashSet<>();
            for (Channel.Line line : lines) urls.add(line.url);
            for (Channel.Line line : supplementLines) {
                if (urls.add(line.url)) lines.add(line);
            }
            sortLines(lines);
            String logo = first.logo != null && !first.logo.isEmpty() ? first.logo : c.logo;
            out.set(idx, new Channel(first.number, first.name, lines,
                    first.group, logo, first.tvgId));
        }

        // 超高清补充台（CCTV8K 等）排补充区最前，紧跟电信区 127 号起，易找。
        supplementOnly.sort((a, b) -> Integer.compare(
                maxQuality(b), maxQuality(a)));
        // 补充频道追加在电信频道之后并连续编号，电信频道号一个不动。
        for (Channel c : supplementOnly) {
            out.add(new Channel(out.size() + 1, c.name, c.lines, c.group, c.logo, c.tvgId));
        }
        return new Playlist(out);
    }

    private static int maxQuality(Channel c) {
        int max = 0;
        for (Channel.Line l : c.lines) {
            if (l.quality != null) max = Math.max(max, l.quality.rank);
        }
        return max;
    }

    /** 1905 分组映射到电信分类，央视频→央视，否则 8K 在央视分类里找不到。 */
    private static String mapGroup(String group) {
        if (group == null) return null;
        if ("央视频".equals(group) || "央视".equals(group)) return "央视";
        return group;
    }

    private static void sortLines(List<Channel.Line> lines) {
        // List.sort 稳定：同来源同清晰度同速度时保持源站顺序。
        lines.sort(Channel::compareLines);
    }

    private static Channel.Line tagPrimary(Channel.Line line) {
        String label = line.label == null || line.label.isEmpty()
                ? "电信" : "电信·" + line.label;
        // 电信组播经 GOP 缓存起推，连接速度最高；其余电信线次之。
        int speed = line.url != null && line.url.contains("/rtp/") ? 100 : 90;
        return new Channel.Line(label, line.url, line.quality,
                Channel.Line.ORIGIN_PRIMARY, speed);
    }

    private static Channel.Line tagSupplement(Channel channel, Channel.Line line) {
        String group = line.label == null || line.label.isEmpty() ? "1905" : line.label;
        String label = "1905·" + group;
        ChannelQuality quality = line.quality;
        String url = line.url == null ? "" : line.url;
        boolean yangshipin = url.contains("ysp-") || "央视频".equals(group);
        boolean migu = MiguNumeric.matcher(url).find();
        if (quality == ChannelQuality.UNKNOWN) {
            // 央视频普通台为高清码率；咪咕数字代理约 720p。只用于同频道排序展示。
            if (yangshipin) quality = ChannelQuality.HD;
            else if (migu) quality = ChannelQuality.SD;
        }
        // 速度等级：内网直连/咪咕低码率起播快，央视频 cast 中转码率高但起播慢。
        int speed = migu ? 60 : yangshipin ? 40 : 50;
        return new Channel.Line(label, line.url, quality,
                Channel.Line.ORIGIN_SUPPLEMENT, speed);
    }

    /** 补充频道显示名去掉冗余后缀，CCTV8K超高清 → CCTV8K。 */
    static String displayName(String name) {
        if (name == null) return "";
        String value = name.trim();
        if (value.endsWith("超高清") && value.length() > 3) {
            return value.substring(0, value.length() - 3).trim();
        }
        return value;
    }

    /**
     * 跨源频道归一键：CCTV1 与 CCTV1综合、CCTV5+ 与 CCTV5+体育赛事、
     * CCTV4K 与 CCTV4K超高清视为同一频道；CCTV8K 独立，不与 CCTV8 混。
     */
    static String canonicalKey(String name) {
        if (name == null) return "";
        String compact = name.replaceAll("[\\s\\-·_]+", "").toUpperCase(Locale.ROOT);
        Matcher cctv = CCTV_NUMBER.matcher(compact);
        if (cctv.matches()) return "CCTV" + cctv.group(1);
        String base = ChannelQuality.normalizeBaseKey(displayName(name));
        // 去掉常见频道后缀差异：XX频道 / XX电视台 与 XX 视为同一频道。
        if (base.endsWith("频道") && base.length() > 2) base = base.substring(0, base.length() - 2);
        if (base.endsWith("电视台") && base.length() > 3) base = base.substring(0, base.length() - 3);
        return base;
    }
}
