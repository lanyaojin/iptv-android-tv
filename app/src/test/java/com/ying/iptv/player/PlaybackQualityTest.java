package com.ying.iptv.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;

/**
 * P2 播放质量日志回归：只测纯计算与配置，不实例化 ExoPlayer。
 * 对应机顶盒 QM 上报里的「码率」字段，以及「不能每分片刷屏」的节流约束。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PlaybackQualityTest {

    @Test
    public void averageBitrateConvertsBytesPerWindowToKbps() {
        // 1 MB / 1 s = 8 Mbps = 8000 kbps
        assertEquals(8000L, PlayerController.averageKbps(1_000_000L, 1000L));
        // 125 KB / 1 s = 1 Mbps = 1000 kbps
        assertEquals(1000L, PlayerController.averageKbps(125_000L, 1000L));
        assertEquals(8000L, PlayerController.averageKbps(2_000_000L, 2000L));
        assertEquals(1L, PlayerController.averageKbps(125L, 1000L));
    }

    @Test
    public void averageBitrateHandlesEmptyAndZeroWindows() {
        assertEquals(0L, PlayerController.averageKbps(0L, 1000L));
        assertEquals(0L, PlayerController.averageKbps(100L, 0L));
        assertEquals(0L, PlayerController.averageKbps(-1L, 1000L));
        assertEquals(0L, PlayerController.averageKbps(100L, -5L));
    }

    @Test
    public void qualitySummaryIsThrottledNotPerSegment() throws Exception {
        Field f = PlayerController.class.getDeclaredField("QUALITY_SUMMARY_INTERVAL_MS");
        f.setAccessible(true);
        long interval = f.getLong(null);
        // 直播分片逐条回调，汇总间隔至少 5 秒，避免 logcat 刷屏。
        assertTrue("quality summary must be throttled", interval >= 5000L);
    }
}
