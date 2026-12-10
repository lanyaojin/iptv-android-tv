package com.ying.iptv.player;

import java.util.Locale;

/** 回看快进/快退：左右键每按一次 seek 30 秒，连按累加，目标钳制在节目范围内。 */
public final class SeekPolicy {

    public static final long STEP_MS = 30_000L;

    private SeekPolicy() {
    }

    /** direction: +1 快进，-1 快退。durationMs<=0（未知）时只钳下限。 */
    public static long target(long positionMs, int direction, long durationMs) {
        long t = positionMs + (direction >= 0 ? STEP_MS : -STEP_MS);
        if (t < 0L) t = 0L;
        // 结尾留 2 秒，避免 seek 到片尾直接结束/黑屏。
        if (durationMs > 2000L && t > durationMs - 2000L) t = durationMs - 2000L;
        return t;
    }

    /** 进度条千分比 0..1000。 */
    public static int progressPermille(long positionMs, long durationMs) {
        if (durationMs <= 0L) return 0;
        long p = positionMs * 1000L / durationMs;
        return (int) Math.max(0L, Math.min(1000L, p));
    }

    /** HH:MM:SS（机顶盒进度条格式）。 */
    public static String clock(long ms) {
        long s = Math.max(0L, ms) / 1000L;
        return String.format(Locale.ROOT, "%02d:%02d:%02d",
                s / 3600L, (s % 3600L) / 60L, s % 60L);
    }
}
