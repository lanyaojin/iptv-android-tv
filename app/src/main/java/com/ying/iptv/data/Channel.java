package com.ying.iptv.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 单个直播频道；同一频道可有多条线路（多源合并后）。 */
public class Channel {

    /** 一条播放线路：来源分组名 + 播放地址 + 清晰度 + 融合优先级。 */
    public static final class Line {
        /** 主力源（电信机顶盒源）；双源融合时永远排在补充源之前。 */
        public static final int ORIGIN_PRIMARY = 0;
        /** 补充源（1905 内网源）；只补频道/作备源，不抢主力。 */
        public static final int ORIGIN_SUPPLEMENT = 1;

        public final String label;
        public final String url;
        public final ChannelQuality quality;
        public final int origin;
        /** 连接速度等级，越大越快（同来源同清晰度时比较）。 */
        public final int speedRank;

        public Line(String label, String url) {
            this(label, url, ChannelQuality.UNKNOWN);
        }

        public Line(String label, String url, ChannelQuality quality) {
            this(label, url, quality, ORIGIN_PRIMARY, 0);
        }

        public Line(String label, String url, ChannelQuality quality, int origin, int speedRank) {
            this.label = label;
            this.url = url;
            this.quality = quality == null ? ChannelQuality.UNKNOWN : quality;
            this.origin = origin;
            this.speedRank = speedRank;
        }

        public boolean isSupplement() {
            return origin == ORIGIN_SUPPLEMENT;
        }

        public String displayLabel() {
            String qualityLabel = quality == ChannelQuality.UNKNOWN ? "默认" : quality.label;
            if (label == null || label.isEmpty() || label.matches("线路\\d+")
                    || label.equals(qualityLabel)) {
                return qualityLabel;
            }
            return qualityLabel + " · " + label;
        }
    }

    public final int number;
    public final String name;
    /** 首条线路的 URL（保持现有代码用 channel.url 不变）。 */
    public final String url;
    /** 首条线路的分组（保持现有代码用 channel.group 不变）。 */
    public final String group;
    public final String logo;
    public final String tvgId;
    /** 全部线路，按首次出现顺序；不可变。 */
    public final List<Line> lines;

    public Channel(int number, String name, String url, String group, String logo, String tvgId) {
        this(number, name, Collections.singletonList(new Line(group, url)), group, logo, tvgId);
    }

    /**
     * 多线路构造器。lines 放在第 3 位：与旧构造器的第 3 位（String url）类型不同，
     * 调用点传 null 字面量时也不会产生重载歧义。
     */
    public Channel(int number, String name, List<Line> lines, String group, String logo, String tvgId) {
        this.number = number;
        this.name = name;
        this.group = group;
        this.logo = logo;
        this.tvgId = tvgId;
        List<Line> copy = new ArrayList<>(lines);
        this.lines = Collections.unmodifiableList(copy);
        this.url = copy.isEmpty() ? null : copy.get(0).url;
    }

    public boolean hasMultipleLines() {
        return lines.size() > 1;
    }

    public int lineCount() {
        return lines.size();
    }

    public String lineLabel(int index) {
        if (index < 0 || index >= lines.size()) return null;
        return lines.get(index).label;
    }

    public String lineDisplayLabel(int index) {
        if (index < 0 || index >= lines.size()) return null;
        String label = lines.get(index).displayLabel();
        for (int i = 0; i < lines.size(); i++) {
            if (i != index && label.equals(lines.get(i).displayLabel())) {
                return label + "（源" + (index + 1) + "）";
            }
        }
        return label;
    }

    public ChannelQuality lineQuality(int index) {
        if (index < 0 || index >= lines.size()) return ChannelQuality.UNKNOWN;
        return lines.get(index).quality;
    }

    public String lineUrl(int index) {
        if (index < 0 || index >= lines.size()) return null;
        return lines.get(index).url;
    }

    public boolean hasPrimaryLine() {
        for (Line line : lines) if (!line.isSupplement()) return true;
        return false;
    }

    /** 融合排序比较：主力源 > 清晰度高 > 连接速度好；同级保持原顺序。 */
    public static int compareLines(Line a, Line b) {
        int c = Integer.compare(a.origin, b.origin);
        if (c != 0) return c;
        c = Integer.compare(b.quality.rank, a.quality.rank);
        if (c != 0) return c;
        return Integer.compare(b.speedRank, a.speedRank);
    }

    /** 最优线路：主力源优先，其次清晰度，再其次连接速度。 */
    public int bestLineIndex() {
        int best = 0;
        for (int i = 1; i < lines.size(); i++) {
            if (compareLines(lines.get(i), lines.get(best)) < 0) best = i;
        }
        return best;
    }

    /** 优先精确匹配用户记忆的清晰度；没有该档时回退到最高可用档。 */
    public int lineForQuality(ChannelQuality preferred) {
        // 双源融合频道：来源优先级高于清晰度记忆，补充源的高清不能抢主力源。
        boolean mixedOrigin = hasPrimaryLine()
                && lines.stream().anyMatch(Line::isSupplement);
        if (mixedOrigin) return bestLineIndex();
        if (preferred == null || preferred == ChannelQuality.UNKNOWN) return bestLineIndex();
        int best = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).quality == preferred
                    && (best < 0 || compareLines(lines.get(i), lines.get(best)) < 0)) best = i;
        }
        return best >= 0 ? best : bestLineIndex();
    }

    /** 返回该地址在线路中的下标，找不到返回 -1。 */
    public int lineIndexOfUrl(String url) {
        if (url == null) return -1;
        for (int i = 0; i < lines.size(); i++) {
            if (url.equals(lines.get(i).url)) return i;
        }
        return -1;
    }

    /** 收藏等场景的稳定标识，优先使用 tvg-id，其次使用地址。 */
    public String key() {
        if (tvgId != null && !tvgId.isEmpty()) return "id:" + tvgId;
        return "url:" + url;
    }

    public String displayNumber() {
        return String.format(java.util.Locale.US, "%03d", number);
    }
}
