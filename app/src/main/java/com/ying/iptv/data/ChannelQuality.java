package com.ying.iptv.data;

import java.util.Locale;

/** 直播源清晰度。只做名称识别与优先级比较，不修改播放地址。 */
public enum ChannelQuality {
    UNKNOWN("默认", 0),
    SD("SD", 1),
    HD("HD", 2),
    UHD_4K("4K", 3),
    UHD_8K("8K", 4);

    public final String label;
    public final int rank;

    ChannelQuality(String label, int rank) {
        this.label = label;
        this.rank = rank;
    }

    public static ChannelQuality fromName(String name) {
        if (name == null) return UNKNOWN;
        String compact = name.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (compact.endsWith("8K") || compact.endsWith("4320P")
                || compact.contains("8K超高清")) {
            return UHD_8K;
        }
        if (compact.endsWith("4K") || compact.endsWith("UHD")
                || compact.endsWith("2160P") || compact.contains("4K超高清")) {
            return UHD_4K;
        }
        if (compact.endsWith("HD") || compact.endsWith("高清")) {
            return HD;
        }
        if (compact.endsWith("SD") || compact.endsWith("标清")) {
            return SD;
        }
        return UNKNOWN;
    }

    /**
     * 去掉名称末尾的清晰度后缀，供 SD/HD/4K 同名归并使用。
     * CCTV4K 是独立频道名，不能误裁成 CCTV；只有基名含数字或中文时才裁 4K。
     */
    public static String baseName(String name) {
        if (name == null) return "";
        String value = name.trim();
        String compact = value.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        String candidate = null;
        if (compact.endsWith("8K") || compact.endsWith("4320P")
                || compact.endsWith("8K超高清")) {
            candidate = value.replaceFirst("(?i)\\s*(?:8K|4320P?)(?:超高清)?\\s*$", "");
        } else if (compact.endsWith("4K") || compact.endsWith("UHD")
                || compact.endsWith("2160P") || compact.endsWith("4K超高清")) {
            candidate = value.replaceFirst("(?i)\\s*(?:4K|UHD|2160P?)(?:超高清)?\\s*$", "");
        } else if (compact.endsWith("HD") || compact.endsWith("高清")) {
            candidate = value.replaceFirst("(?i)\\s*(?:HD|高清)\\s*$", "");
        } else if (compact.endsWith("SD") || compact.endsWith("标清")) {
            candidate = value.replaceFirst("(?i)\\s*(?:SD|标清)\\s*$", "");
        }
        if (candidate == null) return value;
        candidate = candidate.trim();
        if (candidate.isEmpty()) return value;
        boolean hasDigit = candidate.matches(".*\\d.*");
        boolean hasCjk = candidate.matches(".*[\\u3400-\\u9fff].*");
        if ((compact.contains("4K") || compact.contains("8K") || compact.endsWith("UHD")
                || compact.endsWith("2160P") || compact.endsWith("4320P")) && !hasDigit && !hasCjk) {
            return value;
        }
        return candidate;
    }

    /** 归并键使用：忽略大小写、空白和连字符，CCTV-3 与 CCTV3 可匹配。 */
    public static String normalizeBaseKey(String name) {
        return baseName(name)
                .replaceAll("\\s+", "")
                .replace("-", "")
                .toUpperCase(Locale.ROOT);
    }
}
