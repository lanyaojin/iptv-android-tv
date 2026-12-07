package com.ying.iptv.player;

/** PCM 增益纯函数，便于 JVM 单测。 */
public final class AudioGain {

    private AudioGain() {
    }

    public static float clampGain(float gain) {
        if (Float.isNaN(gain)) return 1.0f;
        return Math.max(1.0f, Math.min(3.0f, gain));
    }

    public static short scalePcm16(short sample, float gain) {
        float value = sample * clampGain(gain);
        if (value > Short.MAX_VALUE) return Short.MAX_VALUE;
        if (value < Short.MIN_VALUE) return Short.MIN_VALUE;
        return (short) value;
    }

    public static float scalePcmFloat(float sample, float gain) {
        float value = sample * clampGain(gain);
        if (value > 1.0f) return 1.0f;
        if (value < -1.0f) return -1.0f;
        return value;
    }
}
