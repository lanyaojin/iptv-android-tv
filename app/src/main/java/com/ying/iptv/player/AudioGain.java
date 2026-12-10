package com.ying.iptv.player;

/**
 * PCM 增益纯函数，便于 JVM 单测。
 * 直通 MP2 时默认 3.0 倍（约 +9.5dB，等同原服务端 volume=3.0）；
 * 0.7 以上软膝限幅防硬削波破音，峰值渐近 1.0 不超限。
 */
public final class AudioGain {

    private AudioGain() {
    }

    public static float clampGain(float gain) {
        if (Float.isNaN(gain)) return 1.0f;
        return Math.max(1.0f, Math.min(3.0f, gain));
    }

    private static final float KNEE = 0.7f;

    /** 软限幅：膝下线性，膝上指数渐近 1.0，避免硬削波。 */
    public static float softLimit(float value) {
        float a = Math.abs(value);
        if (a <= KNEE) return value;
        float limited = KNEE + (1.0f - KNEE) * (1.0f - (float) Math.exp(-(a - KNEE) / (1.0f - KNEE)));
        return value < 0 ? -limited : limited;
    }

    public static short scalePcm16(short sample, float gain) {
        float value = softLimit(sample / 32768.0f * clampGain(gain)) * 32767.0f;
        if (value > Short.MAX_VALUE) return Short.MAX_VALUE;
        if (value < Short.MIN_VALUE) return Short.MIN_VALUE;
        return (short) value;
    }

    public static float scalePcmFloat(float sample, float gain) {
        return softLimit(sample * clampGain(gain));
    }
}
