package com.ying.iptv.player;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SeekPolicyTest {

    @Test
    public void seekStepsThirtySeconds() {
        assertEquals(90_000L, SeekPolicy.target(60_000L, 1, 3_000_000L));
        assertEquals(30_000L, SeekPolicy.target(60_000L, -1, 3_000_000L));
    }

    @Test
    public void clampsToProgramRange() {
        assertEquals(0L, SeekPolicy.target(10_000L, -1, 3_000_000L));
        assertEquals(2_998_000L, SeekPolicy.target(2_990_000L, 1, 3_000_000L));
        assertEquals(40_000L, SeekPolicy.target(10_000L, 1, 0L));
    }

    @Test
    public void progressAndClock() {
        assertEquals(500, SeekPolicy.progressPermille(1_500_000L, 3_000_000L));
        assertEquals(0, SeekPolicy.progressPermille(10L, 0L));
        assertEquals("00:26:11", SeekPolicy.clock(1_571_000L));
        assertEquals("00:49:11", SeekPolicy.clock(2_951_000L));
    }
}
