package com.ying.iptv.player;

import android.content.Context;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;

import androidx.annotation.Nullable;
import androidx.media3.common.Format;
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 替换核心 MediaCodec 视频渲染器，仅在「流缺少色彩元数据」且「用户显式选择了范围」时，
 * 给解码器的 MediaFormat 补上 BT.709 的 color-standard / color-transfer / color-range。
 *
 * <p>调查结论（media3 1.5.1 源码）：{@code MediaCodecVideoRenderer.getMediaFormat()} 只调用
 * {@code MediaFormatUtil.maybeSetColorInfo(mediaFormat, format.colorInfo)}，而该方法在
 * {@code colorInfo == null} 时什么也不写。于是 H.264 组播流（ffprobe 显示 color_range /
 * color_space / color_transfer / color_primaries 全部缺失）交给解码器时 MediaFormat 不带任何
 * 色彩键，由 SoC decoder / SurfaceFlinger 自行猜 limited 还是 full；猜成 full 时 limited 电平的
 * 广播画面就会偏暗。{@code PlayerView} 默认 SurfaceView，也没有公开 API 指定默认色域。
 *
 * <p>这里不猜测：默认 {@link #MODE_AUTO} 完全沿用系统行为；只有用户在设置里显式选择
 * BT.709 limited / full 才写入色彩键。切换后 {@link PlayerController#setColorRangeMode(int)}
 * 会重建当前源，让解码器按新的 MediaFormat 重新初始化。
 */
public final class ColorInfoRenderersFactory extends DefaultRenderersFactory {

    /** 不覆盖任何色彩键，完全跟随设备默认行为（默认）。 */
    public static final int MODE_AUTO = 0;
    /** 显式声明 BT.709 / SDR / limited range（广播 H.264 通常应有的范围）。 */
    public static final int MODE_BT709_LIMITED = 1;
    /** 显式声明 BT.709 / SDR / full range。 */
    public static final int MODE_BT709_FULL = 2;

    /** 与 DefaultRenderersFactory 中的同名常量一致，只影响掉帧回调频率。 */
    private static final int MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY = 50;

    private final AtomicInteger modeRef;
    private final GainAudioProcessor gainProcessor;

    public ColorInfoRenderersFactory(Context context, AtomicInteger modeRef) {
        this(context, modeRef, new GainAudioProcessor());
    }

    public ColorInfoRenderersFactory(
            Context context, AtomicInteger modeRef, GainAudioProcessor gainProcessor) {
        super(context);
        this.modeRef = modeRef;
        this.gainProcessor = gainProcessor == null ? new GainAudioProcessor() : gainProcessor;
    }

    public GainAudioProcessor gainProcessor() {
        return gainProcessor;
    }

    @Override
    protected void buildAudioRenderers(
            Context context,
            int extensionRendererMode,
            MediaCodecSelector mediaCodecSelector,
            boolean enableDecoderFallback,
            AudioSink audioSink,
            Handler eventHandler,
            AudioRendererEventListener eventListener,
            ArrayList<Renderer> out) {
        super.buildAudioRenderers(
                context,
                extensionRendererMode,
                mediaCodecSelector,
                enableDecoderFallback,
                audioSink,
                eventHandler,
                eventListener,
                out);
        // DefaultRenderersFactory 用无参构造反射创建 FFmpeg 渲染器；这里替换为带
        // PCM 增益器的实例。MediaCodec/AAC 渲染器仍使用传入的 audioSink，不重复放大。
        AudioSink ffmpegSink =
                new DefaultAudioSink.Builder()
                        .setAudioProcessors(new androidx.media3.common.audio.AudioProcessor[] {gainProcessor})
                        .build();
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i) instanceof FfmpegAudioRenderer) {
                out.set(i, new FfmpegAudioRenderer(eventHandler, eventListener, ffmpegSink));
                break;
            }
        }
    }

    @Override
    protected void buildVideoRenderers(
            Context context,
            int extensionRendererMode,
            MediaCodecSelector mediaCodecSelector,
            boolean enableDecoderFallback,
            Handler eventHandler,
            VideoRendererEventListener eventListener,
            long allowedVideoJoiningTimeMs,
            ArrayList<Renderer> out) {
        // 先照常构建全部视频渲染器（含扩展），再把核心 MediaCodecVideoRenderer 换成
        // 带色彩元数据补偿的版本，其余渲染器顺序与解码能力完全不变。
        super.buildVideoRenderers(
                context,
                extensionRendererMode,
                mediaCodecSelector,
                enableDecoderFallback,
                eventHandler,
                eventListener,
                allowedVideoJoiningTimeMs,
                out);
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i) instanceof MediaCodecVideoRenderer) {
                out.set(
                        i,
                        new ColorInfoVideoRenderer(
                                context,
                                mediaCodecSelector,
                                allowedVideoJoiningTimeMs,
                                enableDecoderFallback,
                                eventHandler,
                                eventListener,
                                MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
                                modeRef));
                break;
            }
        }
    }

    private static final class ColorInfoVideoRenderer extends MediaCodecVideoRenderer {

        private final AtomicInteger modeRef;

        ColorInfoVideoRenderer(
                Context context,
                MediaCodecSelector mediaCodecSelector,
                long allowedJoiningTimeMs,
                boolean enableDecoderFallback,
                @Nullable Handler eventHandler,
                @Nullable VideoRendererEventListener eventListener,
                int maxDroppedFramesToNotify,
                AtomicInteger modeRef) {
            super(
                    context,
                    mediaCodecSelector,
                    allowedJoiningTimeMs,
                    enableDecoderFallback,
                    eventHandler,
                    eventListener,
                    maxDroppedFramesToNotify);
            this.modeRef = modeRef;
        }

        @Override
        protected MediaFormat getMediaFormat(
                Format format,
                String codecMimeType,
                CodecMaxValues codecMaxValues,
                float codecOperatingRate,
                boolean deviceNeedsNoPostProcessWorkaround,
                int tunnelingAudioSessionId) {
            MediaFormat mediaFormat =
                    super.getMediaFormat(
                            format,
                            codecMimeType,
                            codecMaxValues,
                            codecOperatingRate,
                            deviceNeedsNoPostProcessWorkaround,
                            tunnelingAudioSessionId);
            // MediaFormat 的这三个色彩键自 API 24 起才有，低版本直接跳过。
            // 流自带 colorInfo 时 media3 已经写好，绝不覆盖，避免破坏 HDR/正确标注的源。
            if (format.colorInfo == null && Build.VERSION.SDK_INT >= 24) {
                int mode = modeRef.get();
                if (mode == MODE_BT709_LIMITED || mode == MODE_BT709_FULL) {
                    mediaFormat.setInteger(
                            MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
                    mediaFormat.setInteger(
                            MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                    mediaFormat.setInteger(
                            MediaFormat.KEY_COLOR_RANGE,
                            mode == MODE_BT709_FULL
                                    ? MediaFormat.COLOR_RANGE_FULL
                                    : MediaFormat.COLOR_RANGE_LIMITED);
                }
            }
            return mediaFormat;
        }
    }
}
