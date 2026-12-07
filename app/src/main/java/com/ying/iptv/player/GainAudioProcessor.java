package com.ying.iptv.player;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/** 只挂在 FFmpeg 音频渲染器上的 PCM 增益器；AAC/MediaCodec 源不经过它。 */
public final class GainAudioProcessor extends BaseAudioProcessor {

    private volatile float gain = 1.0f;

    public GainAudioProcessor() {
    }

    public void setGain(float value) {
        gain = AudioGain.clampGain(value);
    }

    public float getGain() {
        return gain;
    }

    @Override
    protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat input)
            throws AudioProcessor.UnhandledAudioFormatException {
        if (input.encoding != C.ENCODING_PCM_16BIT
                && input.encoding != C.ENCODING_PCM_FLOAT) {
            throw new AudioProcessor.UnhandledAudioFormatException(input);
        }
        return input;
    }

    @Override
    public void queueInput(ByteBuffer input) {
        int size = input.remaining();
        ByteBuffer output = replaceOutputBuffer(size);
        output.order(ByteOrder.nativeOrder());
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            ShortBuffer source = input.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer();
            ShortBuffer target = output.asShortBuffer();
            while (source.hasRemaining()) {
                target.put(AudioGain.scalePcm16(source.get(), gain));
            }
        } else {
            FloatBuffer source = input.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer();
            FloatBuffer target = output.asFloatBuffer();
            while (source.hasRemaining()) {
                target.put(AudioGain.scalePcmFloat(source.get(), gain));
            }
        }
        output.position(size);
        output.flip();
        input.position(input.limit());
    }
}
