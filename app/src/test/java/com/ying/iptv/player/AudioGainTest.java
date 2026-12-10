package com.ying.iptv.player;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AudioGainTest {

    @Test
    public void pcm16ScalesAndClamps() {
        assertEquals((short) 2000, AudioGain.scalePcm16((short) 1000, 2.0f));
        // 软限幅：大信号不硬削波到满格，峰值渐近但不超限
        short loud = AudioGain.scalePcm16((short) 20000, 3.0f);
        org.junit.Assert.assertTrue(loud > 30000 && loud < Short.MAX_VALUE);
        short loudNeg = AudioGain.scalePcm16((short) -20000, 3.0f);
        org.junit.Assert.assertTrue(loudNeg < -30000 && loudNeg > Short.MIN_VALUE);
    }

    @Test
    public void floatPcmScalesAndClamps() {
        assertEquals(0.5f, AudioGain.scalePcmFloat(0.25f, 2.0f), 0.0001f);
        float loud = AudioGain.scalePcmFloat(0.8f, 3.0f);
        org.junit.Assert.assertTrue(loud > 0.99f && loud < 1.0f);
        float loudNeg = AudioGain.scalePcmFloat(-0.8f, 3.0f);
        org.junit.Assert.assertTrue(loudNeg < -0.99f && loudNeg > -1.0f);
        // 膝下保持线性：直通默认 3 倍对小信号等同原 volume=3.0
        assertEquals(0.3f, AudioGain.scalePcmFloat(0.1f, 3.0f), 0.0001f);
    }

    @Test
    public void gainIsClampedToSafeRange() {
        assertEquals(1.0f, AudioGain.clampGain(0.2f), 0.0001f);
        assertEquals(3.0f, AudioGain.clampGain(9.0f), 0.0001f);
        assertEquals(2.0f, AudioGain.clampGain(2.0f), 0.0001f);
    }
}
