package com.ying.iptv.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class GainAudioProcessorTest {

    @Test
    public void processesPcm16BufferWithGain() throws Exception {
        GainAudioProcessor processor = new GainAudioProcessor();
        processor.setGain(2.0f);
        AudioProcessor.AudioFormat format =
                new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT);
        assertEquals(format, processor.configure(format));
        processor.flush();

        ByteBuffer input = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        input.putShort((short) 1000);
        input.putShort((short) -1000);
        input.flip();
        processor.queueInput(input);

        ByteBuffer output = processor.getOutput();
        assertTrue(output.hasRemaining());
        assertEquals((short) 2000, output.getShort());
        assertEquals((short) -2000, output.getShort());
    }
}
