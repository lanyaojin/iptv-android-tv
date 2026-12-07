package com.ying.iptv.player;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AudioGainTest {

    @Test
    public void pcm16ScalesAndClamps() {
        assertEquals((short) 2000, AudioGain.scalePcm16((short) 1000, 2.0f));
        assertEquals(Short.MAX_VALUE, AudioGain.scalePcm16((short) 20000, 3.0f));
        assertEquals(Short.MIN_VALUE, AudioGain.scalePcm16((short) -20000, 3.0f));
    }

    @Test
    public void floatPcmScalesAndClamps() {
        assertEquals(0.5f, AudioGain.scalePcmFloat(0.25f, 2.0f), 0.0001f);
        assertEquals(1.0f, AudioGain.scalePcmFloat(0.8f, 3.0f), 0.0001f);
        assertEquals(-1.0f, AudioGain.scalePcmFloat(-0.8f, 3.0f), 0.0001f);
    }

    @Test
    public void gainIsClampedToSafeRange() {
        assertEquals(1.0f, AudioGain.clampGain(0.2f), 0.0001f);
        assertEquals(3.0f, AudioGain.clampGain(9.0f), 0.0001f);
        assertEquals(2.0f, AudioGain.clampGain(2.0f), 0.0001f);
    }
}
