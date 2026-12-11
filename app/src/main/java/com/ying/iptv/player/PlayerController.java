package com.ying.iptv.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import com.ying.iptv.BuildConfig;

import com.ying.iptv.nas.SmbConfig;
import com.ying.iptv.nas.SmbDataSource;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/** ExoPlayer 封装：负责建源、播放、断流自动重连。 */
public class PlayerController implements Player.Listener {

    public     interface Listener {
        void onReady();

        void onBuffering();

        /** 第 attempt 次自动重连。 */
        void onRetrying(int attempt);

        void onFailed(String message);

        /**
         * 待切台（新频道）失败，在播频道没有出错。上层应只提示，不能对在播台
         * 触发换线/重试——那会重启正在正常播放的旧台。默认退回旧行为以兼容其它实现。
         */
        default void onPendingFailed(String message) {
            onFailed(message);
        }
    }

    /**
     * 首帧真正上屏的回调。1.1.1 用它作为无缝切台的提交时机：旧台一直播到这一刻为止。
     */
    public interface FrameListener {
        void onFirstFrame();
    }

    private static final String UA = "IPTV/1.0 (Android TV)";
    private static final String TAG = "SwitchTiming";
    private static final String QUALITY_TAG = "PlaybackQuality";
    /**
     * 起播门槛保持上一轮的 500ms，换台速度不回退。
     *
     * <p>1.1.1 量测结论：电视上换台体感约 0.5s，瓶颈是 PAT/PMT + 下一个 I 帧（约半个
     * GOP）而不是 500ms 起播缓冲；把缓冲收紧到 300ms 只会提前放开音频、增加弱网重缓冲，
     * 不会让首帧更快。因此本轮不改数值，只补齐首帧/重缓冲打点，等真机数据再决定。
     */
    static final int BUFFER_FOR_PLAYBACK_MS = 500;
    /**
     * 播放中断流恢复门槛：上一轮为压换台时间降到 1000ms，偏激进，弱网/抖动源容易
     * 反复进入短缓冲，表现为「轻微卡顿」。恢复门槛只在已经起播后生效，不影响换台，
     * 调回 2000ms 给播放中多留 1 秒余量。
     */
    static final int BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2000;
    public static final int MAX_RETRY = 3;
    private static final long RETRY_STEP_MS = 800L;
    /** 连续稳定播放超过此时长后，重连额度才重新计满，避免抖动源无限重连。 */
    private static final long STABLE_PLAY_MS = 8000L;
    /**
     * 播放质量汇总的输出间隔：直播分片逐个回调，不能每片都打日志，
     * 因此累积成一个窗口再输出一行可读汇总，避免 logcat 刷屏。
     */
    private static final long QUALITY_SUMMARY_INTERVAL_MS = 10000L;

    private final ExoPlayer player;
    private final PlayerView playerView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** 播放质量计数器（参考机顶盒 QM 上报的码率 / 缓冲 / 丢包三类字段）。 */
    private final QualityStats quality = new QualityStats();
    /** 起播之后再缓冲的次数，用来衡量播放中途的卡顿。 */
    private int rebufferCount;
    private boolean playbackReady;
    /**
     * 缺失色彩元数据时的处理方式，渲染器每次初始化解码器都会读取，
     * 因此设置变更后重建一次源即可立即生效，无需重建播放器。
     */
    private final AtomicInteger colorRangeMode =
            new AtomicInteger(ColorInfoRenderersFactory.MODE_AUTO);
    private final GainAudioProcessor gainProcessor = new GainAudioProcessor();
    private int aspectMode = AspectRatioPolicy.MODE_AUTO;
    private int videoWidth;
    private int videoHeight;

    private String url;
    /** NAS 影片的起播位置；直播始终为 0，避免影响直播换台。 */
    private long startPositionMs;
    /** 当前 SMB 连接配置，null 表示不启用 SMB 数据源。 */
    private SmbConfig smbConfig;
    /** 复用的 SMB 数据源工厂（内含唯一账号会话）；配置变更或 release 时关闭。 */
    private SmbDataSource.Factory smbFactory;
    private int attempt;
    private long startedAt;
    private boolean failed;
    /** 多线路频道：首次可恢复错误立即交给上层换线，不空等 3 轮重连。 */
    private boolean fastFailover;
    /**
     * true 表示这条会话正在后台准备：建源/自动重试都必须保持静音且暂停，
     * 直到上层在首帧上屏后调用 startAudible()，杜绝「旧画面配新声音」。
     */
    private boolean backgroundMode;
    /** 网络版公网源：加大直播偏移抗清单刷新延迟；内网源/电信版为 false 不受影响。 */
    private boolean remoteLiveOffset;
    private boolean firstFrameRendered;
    private Listener listener;
    private FrameListener frameListener;
    /** 上层切台 generation 标签：首帧/失败回调据此做真校验，迟到回调可识别。 */
    private int sessionTag;
    private boolean hasBeenReady;
    private long lastPosition;
    private long lastAdvanceAt;
    /** 卡死看门狗：已起播但位置 7 秒不前进（GOP 僵尸只吐一截就饿死）判定卡死，
     *  交上层换源/降级，而不是无限缓冲。暂停/后台准备不计。 */
    private final Runnable stallWatchdog = new Runnable() {
        @Override public void run() {
            if (failed || url == null || isSmb(url)) return; // NAS 点播缓冲不判卡死
            long now = SystemClock.elapsedRealtime();
            long pos = 0;
            try { pos = player.getCurrentPosition(); } catch (Exception ignored) {}
            if (!player.getPlayWhenReady()) {
                lastPosition = pos; lastAdvanceAt = now;
            } else if (pos > lastPosition + 250 || pos < lastPosition - 1000) {
                lastPosition = pos; lastAdvanceAt = now;
            } else if (hasBeenReady && now - lastAdvanceAt > 7000L) {
                Log.w(TAG, "stall detected: position stuck at " + pos
                        + " for " + (now - lastAdvanceAt) + "ms: " + url);
                fail("播放卡死");
                return;
            } else if (!hasBeenReady && !backgroundMode && now - startedAt > 15000L
                    && !(BuildConfig.NETWORK_FLAVOR && remoteLiveOffset && firstFrameRendered)) {
                // 公网源首帧已上屏但缓冲未达ready门槛（央视频缓冲水位约1秒）：
                // 画面在播，不能按打开超时误杀；真卡死由上方位置不前进分支兜底。
                Log.w(TAG, "no-ready timeout 15s: " + url);
                fail("打开超时");
                return;
            }
            handler.postDelayed(this, 2000L);
        }
    };

    public void setSessionTag(int tag) { sessionTag = tag; }
    public void setRemoteLiveOffset(boolean remote) { remoteLiveOffset = remote; }
    public int sessionTag() { return sessionTag; }

    public PlayerController(Context context, PlayerView view) {
        Context app = context.getApplicationContext();
        // 源站直播窗口很短（分片 5~6s、约 4 片），默认 50s 缓冲目标不切实际。
        // 起播门槛保持 500ms 不动（上一轮电视实测换台已 <2s，不回退速度）；
        // 播放中断流恢复门槛从 1000ms 提到 2000ms，只作用于播放中的再缓冲，
        // 用 1 秒余量消除轻微卡顿。min/max 仍为 15s/30s，慢速频道可继续多缓冲。
        // 网络版央视频约15Mbps、分片约4秒且直播窗仅约4片，清单刷新也慢；
        // 加大缓冲目标与再缓冲门槛吸收抖动（手动选央视频时流畅优先）。
        // 电信版保持原参数，快切不受影响。
        // 网络版对齐 FongMi/影视的 Media3 默认缓冲（50s/50s/2.5s/5s）：
        // 起播门槛由 LoadControl 统一把关，不再在切台层叠加等待。
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                        BuildConfig.NETWORK_FLAVOR ? 50000 : 15000,
                        BuildConfig.NETWORK_FLAVOR ? 50000 : 30000,
                        BuildConfig.NETWORK_FLAVOR ? 2500 : BUFFER_FOR_PLAYBACK_MS,
                        BuildConfig.NETWORK_FLAVOR ? 5000 : BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
                .build();
        // 上一轮用 PREFER 让 FFmpeg 排在 MediaCodec 之前，H.264/HEVC 也走软解，
        // 是电视上轻微卡顿的主要来源。改为 ON：核心硬件解码器优先，FFmpeg 只在
        // MediaCodec 不支持时兜底（MP2/MPEG-1 Layer II 等），兼顾流畅与兼容。
        // 解码器初始化失败时允许回退到下一个可用解码器，避免个别机型硬解异常导致黑屏。
        // 用自定义工厂替换核心视频渲染器，以便对「无色彩元数据」的流显式指定色彩范围。
        ColorInfoRenderersFactory renderersFactory =
                new ColorInfoRenderersFactory(app, colorRangeMode, gainProcessor);
        renderersFactory
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true);
        this.player = new ExoPlayer.Builder(app)
                .setRenderersFactory(renderersFactory)
                .setLoadControl(loadControl)
                .build();
        if (BuildConfig.NETWORK_FLAVOR) {
            // 影视/FongMi 同款：强制最高支持码率，8K/央视频不做 ABR 上下抖动选轨。
            this.player.setTrackSelectionParameters(
                    this.player.getTrackSelectionParameters().buildUpon()
                            .setForceHighestSupportedBitrate(true).build());
        }
        // 只在 logcat 输出诊断信息，不改变播放行为，也不向任何运营商地址上报。
        // 电视上可用 `adb logcat -s SwitchTiming PlaybackQuality` 查看：换台/首帧耗时、
        // 码率估计与窗口平均码率、缓冲余量与再缓冲次数、掉帧 / 音频欠载 / 加载错误。
        // 说明：Media3 不暴露 UDP 组播或 TS 层的丢包计数，以上是可观测的代理指标，
        // 不虚构「丢包率」；组播丢包只能从再缓冲与加载错误间接反映。
        this.player.addAnalyticsListener(new AnalyticsListener() {
            @Override
            public void onAudioDecoderInitialized(AnalyticsListener.EventTime eventTime,
                    String decoderName, long initializedTimestampMs, long initializationDurationMs) {
                Log.i(QUALITY_TAG, "audio decoder: " + decoderName
                        + " (init " + initializationDurationMs + "ms)");
            }

            @Override
            public void onVideoDecoderInitialized(AnalyticsListener.EventTime eventTime,
                    String decoderName, long initializedTimestampMs, long initializationDurationMs) {
                Log.i(QUALITY_TAG, "video decoder: " + decoderName
                        + " (init " + initializationDurationMs + "ms)");
            }

            @Override
            public void onVideoInputFormatChanged(AnalyticsListener.EventTime eventTime,
                    Format format, DecoderReuseEvaluation evaluation) {
                Log.i(QUALITY_TAG, "video format: " + format.codecs
                        + " " + format.width + "x" + format.height
                        + " fps=" + format.frameRate + " declaredBitrate=" + format.bitrate);
            }

            @Override
            public void onVideoSizeChanged(AnalyticsListener.EventTime eventTime,
                    VideoSize videoSize) {
                videoWidth = videoSize.width;
                videoHeight = videoSize.height;
                applyAspectMode();
                Log.i(QUALITY_TAG, "video size: " + videoSize.width + "x" + videoSize.height
                        + " pixelRatio=" + videoSize.pixelWidthHeightRatio);
            }

            @Override
            public void onBandwidthEstimate(AnalyticsListener.EventTime eventTime,
                    int totalLoadTimeMs, long totalBytesLoaded, long bitrateEstimate) {
                quality.lastBitrateEstimate = bitrateEstimate;
                Log.i(QUALITY_TAG, "bandwidth estimate: " + bitrateEstimate / 1000
                        + " kbps (loaded " + totalBytesLoaded + "B / " + totalLoadTimeMs + "ms)");
            }

            @Override
            public void onLoadCompleted(AnalyticsListener.EventTime eventTime,
                    LoadEventInfo loadEventInfo, MediaLoadData mediaLoadData) {
                quality.loadedBytes += loadEventInfo.bytesLoaded;
                quality.loadCount++;
                if (loadEventInfo.loadDurationMs > quality.maxLoadMs) {
                    quality.maxLoadMs = loadEventInfo.loadDurationMs;
                }
                maybeLogQualitySummary();
            }

            @Override
            public void onLoadError(AnalyticsListener.EventTime eventTime,
                    LoadEventInfo loadEventInfo, MediaLoadData mediaLoadData,
                    IOException error, boolean wasCanceled) {
                if (!wasCanceled) {
                    quality.loadErrors++;
                    Log.w(QUALITY_TAG, "load error: " + error.getMessage());
                }
            }

            @Override
            public void onAudioUnderrun(AnalyticsListener.EventTime eventTime,
                    int bufferSize, long bufferSizeMs, long elapsedSinceLastFeedMs) {
                quality.audioUnderruns++;
                Log.w(QUALITY_TAG, "audio underrun: buffer=" + bufferSizeMs
                        + "ms sinceLastFeed=" + elapsedSinceLastFeedMs + "ms");
            }

            @Override
            public void onDroppedVideoFrames(AnalyticsListener.EventTime eventTime,
                    int droppedFrames, long elapsedMs) {
                if (droppedFrames > 0) {
                    quality.droppedFrames += droppedFrames;
                    Log.w(QUALITY_TAG, "dropped video frames: " + droppedFrames
                            + " / " + elapsedMs + "ms");
                }
            }

            @Override
            public void onVideoCodecError(AnalyticsListener.EventTime eventTime,
                    Exception videoCodecError) {
                quality.videoCodecErrors++;
                Log.w(QUALITY_TAG, "video codec error: " + videoCodecError.getMessage());
            }

            @Override
            public void onAudioCodecError(AnalyticsListener.EventTime eventTime,
                    Exception audioCodecError) {
                quality.audioCodecErrors++;
                Log.w(QUALITY_TAG, "audio codec error: " + audioCodecError.getMessage());
            }

            @Override
            public void onRenderedFirstFrame(AnalyticsListener.EventTime eventTime,
                    Object output, long renderTimeMs) {
                // 比 STATE_READY 更贴近用户感知：画面真正上屏的耗时。
                firstFrameRendered = true;
                Log.d(TAG, "first frame rendered in "
                        + (SystemClock.elapsedRealtime() - startedAt) + " ms: " + url);
                if (frameListener != null) frameListener.onFirstFrame();
                maybeLogQualitySummary();
            }
        });
        this.player.setWakeMode(C.WAKE_MODE_NETWORK);
        this.player.addListener(this);
        this.playerView = view;
        view.setPlayer(player);
        view.setUseController(false);
        view.setKeepScreenOn(true);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setFrameListener(FrameListener listener) {
        this.frameListener = listener;
    }

    /** 是否启用「快速换线」：多线路频道首轮失败直接回调 onFailed，由上层换下一条线路。 */
    public void setFastFailover(boolean enabled) {
        this.fastFailover = enabled;
    }

    /**
     * 设置「流缺少色彩元数据时」的处理方式（MODE_AUTO / BT.709 limited / BT.709 full）。
     * 自定义视频渲染器在每次解码器初始化时读取该值，因此切换后需要重建当前源，
     * 让新的 MediaFormat 色彩键立即生效；首次创建播放器时 url 为空，只记录不重播。
     */
    public void setColorRangeMode(int mode) {
        setColorRangeMode(mode, true);
    }

    /**
     * restart=false 用于后台待切换的播放器：只记下设置值，等下次 prepareOnly 建源时生效，
     * 绝不能因为用户在设置页改了色彩范围就把还没提交的频道提前放开播放。
     */
    public void setColorRangeMode(int mode, boolean restart) {
        int previous = colorRangeMode.getAndSet(mode);
        if (restart && previous != mode && url != null && !failed) {
            resetSession();
            start();
        }
    }

    /** FFmpeg 直连音频增益；AAC/MediaCodec 源不经过该处理器。 */
    public void setAudioGain(float gain) {
        gainProcessor.setGain(gain);
    }

    public float getAudioGain() {
        return gainProcessor.getGain();
    }

    /** 0=自动、1=原始、2=拉伸、3=裁剪；自动模式对 4:3 源裁剪填满。 */
    public void setAspectMode(int mode) {
        aspectMode = AspectRatioPolicy.normalizeMode(mode);
        applyAspectMode();
    }

    private void applyAspectMode() {
        if (playerView == null) return;
        int resize = AspectRatioPolicy.resizeMode(aspectMode, videoWidth, videoHeight);
        int media3Mode;
        switch (resize) {
            case AspectRatioPolicy.RESIZE_FILL:
                media3Mode = AspectRatioFrameLayout.RESIZE_MODE_FILL;
                break;
            case AspectRatioPolicy.RESIZE_ZOOM:
                media3Mode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM;
                break;
            case AspectRatioPolicy.RESIZE_FIT:
            default:
                media3Mode = AspectRatioFrameLayout.RESIZE_MODE_FIT;
                break;
        }
        playerView.setResizeMode(media3Mode);
    }

    public ExoPlayer player() {
        return player;
    }

    public boolean isPlaying() {
        return player.isPlaying();
    }

    /** stop() 之后播放器处于 IDLE，据此判断是否需要恢复播放。 */
    public boolean isIdle() {
        return player.getPlaybackState() == Player.STATE_IDLE;
    }

    public void play(String address) {
        play(address, 0L);
    }

    /** 指定起播位置（断点续播）；直播调用 play(String) 保持原行为。 */
    public void play(String address, long startPositionMs) {
        this.url = address;
        this.startPositionMs = Math.max(0L, startPositionMs);
        backgroundMode = false;
        resetSession();
        start();
    }

    /**
     * 后台准备一条流：静音且暂停，只让它解出并渲染首帧，不占用声音、不切走当前画面。
     *
     * <p>Media3 1.5.1 的 doSomeWork() 无论 playWhenReady 与否都会调用 renderer.render()，
     * 因此暂停态照样会触发 onRenderedFirstFrame；同时 media clock 不前进，所有渲染器
     * 都在同一起点待命，音频不会像 1.1.0 那样先跑到画面前面。首帧到达后由上层调用
     * {@link #startAudible()} 音画一起放开。
     */
    public void prepareOnly(String address, long positionMs) {
        this.url = address;
        this.startPositionMs = Math.max(0L, positionMs);
        backgroundMode = true;
        resetSession();
        handler.removeCallbacksAndMessages(null);
        try {
            player.setVolume(0f);
            player.stop();
            player.setMediaSource(buildSource(address));
            player.prepare();
            if (this.startPositionMs > 0L) player.seekTo(this.startPositionMs);
            player.setPlayWhenReady(false);
            handler.removeCallbacks(stallWatchdog);
            handler.postDelayed(stallWatchdog, 2000L);
        } catch (Exception e) {
            fail(friendly(e));
        }
    }

    /** 首帧已上屏且视图已切前台后调用：同一时刻放开音频与播放，音画同起。 */
    public void startAudible() {
        backgroundMode = false;
        lastAdvanceAt = SystemClock.elapsedRealtime();
        try { lastPosition = player.getCurrentPosition(); } catch (Exception ignored) {}
        player.setVolume(1f);
        player.setPlayWhenReady(true);
    }

    /**
     * 只改播放器输出音量（静音旧台 / 放开新台），不动 1.0.9 已定的 3.0× DSP 增益。
     */
    public void setOutputVolume(float volume) {
        player.setVolume(volume);
    }

    /** 网络版切台：冻结旧台画面并暂停，带宽全给新台（影视单播放器思路）。 */
    public void pauseForSwitch() {
        player.setVolume(0f);
        player.setPlayWhenReady(false);
    }

    /** 待切台失败时恢复旧台。 */
    public void resumeAfterSwitch() {
        lastAdvanceAt = SystemClock.elapsedRealtime();
        try { lastPosition = player.getCurrentPosition(); } catch (Exception ignored) {}
        player.setVolume(1f);
        player.setPlayWhenReady(true);
    }

    public void setSmbConfig(SmbConfig config) {
        if (sameSmbConfig(this.smbConfig, config)) {
            this.smbConfig = config; // 值没变则复用已建的会话，只更新引用
            return;
        }
        closeSmbFactory();
        this.smbConfig = config;
    }

    private static boolean sameSmbConfig(SmbConfig a, SmbConfig b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.host.equals(b.host) && a.share.equals(b.share) && a.path.equals(b.path)
                && a.user.equals(b.user) && a.pass.equals(b.pass) && a.domain.equals(b.domain);
    }

    /** 关闭并丢弃复用的 SMB 会话；数据源的 close() 只关文件，不会关它。 */
    private void closeSmbFactory() {
        if (smbFactory == null) return;
        try {
            smbFactory.close();
        } catch (Exception ignored) {
        }
        smbFactory = null;
    }

    /** 当前播放位置（毫秒）；未起播返回 0。 */
    public long currentPosition() {
        return player.getCurrentPosition();
    }

    /** 当前媒体时长（毫秒）；未知返回 0。 */
    public long duration() {
        long d = player.getDuration();
        return d == androidx.media3.common.C.TIME_UNSET ? 0L : d;
    }

    /** 手动重试（失败态按 OK 触发）。 */
    public void retry() {
        if (url == null) return;
        backgroundMode = false;
        resetSession();
        start();
    }

    /** 从后台返回时恢复播放（onStop 会 stop() 播放器）。 */
    public void resume() {
        if (url == null || !isIdle()) return;
        backgroundMode = false;
        resetSession();
        start();
    }

    private void resetSession() {
        attempt = 0;
        failed = false;
        startedAt = SystemClock.elapsedRealtime();
        // 换台 / 重连都是新会话：质量窗口与再缓冲计数归零，
        // 避免把上一个频道的卡顿数据混进当前频道。
        quality.reset(startedAt);
        rebufferCount = 0;
        playbackReady = false;
        hasBeenReady = false;
        firstFrameRendered = false;
        lastPosition = 0;
        lastAdvanceAt = startedAt;
    }

    private void start() {
        if (url == null || failed) return;
        // 每次重新建源前清掉旧的重连回调，避免换台后旧频道的重试覆盖新频道。
        handler.removeCallbacksAndMessages(null);
        try {
            // 后台准备（含它的自动重试）必须保持静音+暂停；前台起播才恢复音量。
            // 这一开关保证 pending 的重试不会在首帧之前把新台声音放出来。
            player.setVolume(backgroundMode ? 0f : 1f);
            player.stop();
            player.setMediaSource(buildSource(url));
            player.prepare();
            // 断点续播：起播前跳到上次位置。直播的 startPositionMs 始终为 0，
            // 因此这里不会影响 1.0.9 的换台速度。
            if (startPositionMs > 0L) player.seekTo(startPositionMs);
            player.setPlayWhenReady(!backgroundMode);
            handler.removeCallbacks(stallWatchdog);
            handler.postDelayed(stallWatchdog, 2000L);
        } catch (Exception e) {
            fail(friendly(e));
        }
    }

    public void stop() {
        handler.removeCallbacksAndMessages(null);
        // 置 failed 可让这条会话里尚未执行的重试链失效，避免旧台被后台重试重新唤醒。
        // 下一次 play()/prepareOnly()/resume() 都会 resetSession() 清掉它。
        failed = true;
        player.stop();
    }

    public void release() {
        handler.removeCallbacksAndMessages(null);
        closeSmbFactory();
        player.removeListener(this);
        player.release();
        playerView.setPlayer(null);
    }

    private MediaSource buildSource(String address) {
        // 网络版公网源（2026-12-11 实测）：分片直连 CDN 约94Mbps 非瓶颈，卡在公网
        // 播放列表经隧道刷新 1.5-2.3 秒、直播窗仅约15秒贴边易断粮。目标偏移加大到
        // 8 秒换抗抖动余量（12秒实测贴窗边不ready），代价画面晚几秒。内网源清单刷新约1ms、电信版快切，
        // 均不设偏移（remoteLiveOffset 仅公网源为 true）。
        MediaItem item;
        // 央视频 relay 直播窗仅约15秒，8/12秒偏移实测均贴窗边、缓冲约1秒不ready，
        // 故豁免偏移保持默认；其余公网 HLS 加大偏移抗清单刷新延迟。
        if (BuildConfig.NETWORK_FLAVOR && remoteLiveOffset && !isSmb(address)
                && looksLikeHls(address) && !address.contains("/relay/ysp-")) {
            item = new MediaItem.Builder()
                    .setUri(address)
                    .setLiveConfiguration(new MediaItem.LiveConfiguration.Builder()
                            .setTargetOffsetMs(8000L)
                            .setMinOffsetMs(5000L)
                            .setMaxOffsetMs(12000L)
                            .build())
                    .build();
            Log.i(TAG, "remote live offset 8000ms: " + address);
        } else {
            item = MediaItem.fromUri(address);
        }
        DataSource.Factory sourceFactory = dataSourceFactory(address);
        if (!isSmb(address) && looksLikeHls(address)) {
            HlsMediaSource.Factory factory = new HlsMediaSource.Factory(sourceFactory);
            factory.setAllowChunklessPreparation(true);
            return factory.createMediaSource(item);
        }
        return new ProgressiveMediaSource.Factory(sourceFactory).createMediaSource(item);
    }

    private static boolean isSmb(String address) {
        return address != null && address.toLowerCase(Locale.ROOT).startsWith("smb://");
    }

    /**
     * 判断是否为 HLS。除 .m3u8 外，覆盖 /relay/、/live/ 一类不带扩展名
     * 但实际返回 m3u8 播放列表的中转路径；明确的文件流扩展名优先排除。
     * 另覆盖咪咕数字代理（/1905/&lt;纯数字ID&gt;）等无扩展名中转地址：
     * 这类地址返回的也是 m3u8 清单，若按渐进式文件处理，ExoPlayer 会因
     * 无法识别 m3u8 文本而报 UnrecognizedInputFormatException。
     */
    private static boolean looksLikeHls(String address) {
        if (address == null) return false;
        String p = address.toLowerCase(Locale.ROOT).split("\\?")[0];
        if (p.endsWith(".mp4") || p.endsWith(".ts") || p.endsWith(".mkv")
                || p.endsWith(".mp3") || p.endsWith(".flv") || p.endsWith(".avi")) {
            return false;
        }
        if (p.contains(".m3u8")) return true;
        if (p.contains("/hls/") || p.contains("/live/")
                || p.contains("/relay/") || p.contains("/proxy/")) {
            return true;
        }
        int lastSlash = p.lastIndexOf('/');
        String last = lastSlash >= 0 ? p.substring(lastSlash + 1) : p;
        if (last.matches("\\d+")) return true; // /608807420 咪咕数字代理
        return !last.contains("."); // 路径末段无扩展名 → 按 HLS 处理
    }

    private DataSource.Factory dataSourceFactory(String address) {
        if (isSmb(address)) {
            if (smbConfig == null || !smbConfig.isComplete()) {
                throw new IllegalStateException("SMB 账号未配置，请在设置页填写 NAS 地址与账号");
            }
            // 每个播放器只建一个 Factory/会话，供换源和重试复用；释放时统一关闭。
            if (smbFactory == null) smbFactory = new SmbDataSource.Factory(smbConfig);
            return smbFactory;
        }
        DefaultHttpDataSource.Factory factory = new DefaultHttpDataSource.Factory();
        factory.setUserAgent(UA);
        factory.setConnectTimeoutMs(BuildConfig.NETWORK_FLAVOR ? 15000 : 8000);
        factory.setReadTimeoutMs(BuildConfig.NETWORK_FLAVOR ? 30000 : 12000); // 影视 OkHttp 30s，慢分片不误杀
        factory.setAllowCrossProtocolRedirects(true);
        return factory;
    }

    @Override
    public void onPlaybackStateChanged(int state) {
        if (state == Player.STATE_READY) {
            playbackReady = true;
            hasBeenReady = true;
            // 真机换台耗时打点：从 play()/retry()/resume() 到 STATE_READY。
            // 电视上可用 logcat -s SwitchTiming 查看，便于验证 <1s 目标。
            Log.d(TAG, "ready in " + (SystemClock.elapsedRealtime() - startedAt)
                    + " ms (buffer ahead " + bufferedAheadMs()
                    + " ms, rebuffers=" + rebufferCount + "): " + url);
            // 只有在稳定播放一段时间后成功就绪，才重置重连额度；
            // 抖动源反复 READY/BUFFERING 不会因此获得无限重试次数。
            if (SystemClock.elapsedRealtime() - startedAt > STABLE_PLAY_MS) {
                attempt = 0;
            }
            if (listener != null) listener.onReady();
        } else if (state == Player.STATE_BUFFERING) {
            // 与 ready in ... 配对，便于判断卡顿发生在换台阶段还是播放中途。
            // 只有起播成功之后的缓冲才计入「再缓冲」，用来衡量播放中途卡顿。
            if (playbackReady) {
                rebufferCount++;
                playbackReady = false;
            }
            Log.d(TAG, "buffering: " + url + " (buffer ahead " + bufferedAheadMs()
                    + " ms, rebuffers=" + rebufferCount + ")");
            if (listener != null) listener.onBuffering();
        } else if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) {
            playbackReady = false;
        }
    }

    @Override
    public void onPlayerError(PlaybackException error) {
        // 连续错误时先撤销尚未执行的重试，防止多条重试链叠加。
        handler.removeCallbacksAndMessages(null);

        String permanent = permanentReason(error);
        if (permanent == null && isUnrecognizedContent(error)) {
            // 中转接口返回 JSON/空内容、或 HLS 清单解析失败：重试同样解不出视频流。
            permanent = "源返回的不是可播放的视频流";
        }
        if (permanent != null) {
            // 确定性错误重试无意义，立即提示，避免干等 3 轮。
            fail(permanent);
            return;
        }
        if (fastFailover) {
            // 多线路频道首轮失败：换一条线路比反复重连同一条死链恢复更快。
            // 一圈线路都试完后由上层关闭此标志，再走完整重试兜底。
            fail("当前线路不可用");
            return;
        }
        if (attempt < MAX_RETRY) {
            attempt++;
            final int current = attempt;
            if (listener != null) listener.onRetrying(current);
            handler.postDelayed(this::start, RETRY_STEP_MS * current);
        } else {
            fail(friendly(error));
        }
    }

    /** 统一的失败出口：只通知一次，并停掉播放器，避免继续占用网络。 */
    private void fail(String message) {
        if (failed) return;
        failed = true;
        handler.removeCallbacksAndMessages(null);
        // 停播前留一份质量快照，便于在电视 logcat 里回看故障前的码率/缓冲/错误。
        logQualitySnapshot("failed: " + message);
        try {
            player.stop();
        } catch (Exception ignored) {
        }
        if (listener != null) listener.onFailed(message);
    }

    /** 遍历异常链，找出确定不可恢复的 HTTP 状态（403 可能是 CDN 瞬态封锁，仍保留重试）。 */
    private static String permanentReason(Throwable error) {
        Throwable t = error;
        while (t != null) {
            if (t instanceof HttpDataSource.InvalidResponseCodeException) {
                int code = ((HttpDataSource.InvalidResponseCodeException) t).responseCode;
                if (code == 400 || code == 401 || code == 403 || code == 404 || code == 410) {
                    return "源地址返回 HTTP " + code + "，该频道不可用";
                }
            }
            t = t.getCause();
        }
        return null;
    }

    /** 解析器无法识别返回内容时判定为确定性失败（含 HLS 清单被 JSON/错误页替代的情况）。 */
    private static boolean isUnrecognizedContent(Throwable error) {
        Throwable t = error;
        while (t != null) {
            if (t.getClass().getSimpleName().contains("UnrecognizedInputFormat")) return true;
            String msg = t.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("none of the available extractors")
                        || lower.contains("could not read the stream")
                        || lower.contains("unexpected end of stream")
                        || lower.contains("unexpected #extm3u")
                        || lower.contains("does not start with #extm3u")
                        || lower.contains("input does not start")
                        || lower.contains("invalid playlist")
                        || lower.contains("parser exception")) {
                    return true;
                }
            }
            t = t.getCause();
        }
        return false;
    }

    /** 将底层异常转成电视上可读的中文短句。 */
    private static String friendly(Throwable error) {
        Throwable t = error;
        String http = null;
        while (t != null) {
            if (http == null && t instanceof HttpDataSource.InvalidResponseCodeException) {
                http = "HTTP " + ((HttpDataSource.InvalidResponseCodeException) t).responseCode;
            }
            String msg = t.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("unable to resolve host") || lower.contains("unknownhost")) {
                    return "网络不可达或域名解析失败";
                }
                if (lower.contains("timeout") || lower.contains("timed out")) {
                    return "连接超时，源服务器无响应";
                }
                if (lower.contains("connection refused") || lower.contains("econnreset")) {
                    return "源服务器拒绝连接";
                }
                if (lower.contains("malformed") || lower.contains("invalid url")) {
                    return "源地址格式不正确";
                }
            }
            t = t.getCause();
        }
        if (http != null) return "源服务器返回 " + http;
        return "源不可用或已失效";
    }

    // ---------------- 播放质量诊断（仅本机 logcat，不向任何地址上报） ----------------

    /** 窗口内平均码率（kbps）：bytes * 8 位 / 窗口毫秒 = kbit/s。抽成纯函数便于单测。 */
    static long averageKbps(long bytes, long windowMs) {
        if (bytes <= 0 || windowMs <= 0) return 0;
        return bytes * 8 / windowMs;
    }

    /** 当前已缓冲但尚未播放的时长（ms），用于观测缓冲水位。 */
    public long bufferedAheadMs() {
        try {
            long buffered = player.getBufferedPosition();
            long position = player.getCurrentPosition();
            return buffered > position ? buffered - position : 0;
        } catch (Exception ignored) {
            return 0;
        }
    }

    /** 每 10 秒输出一行汇总，避免直播分片逐个回调导致 logcat 刷屏。 */
    private void maybeLogQualitySummary() {
        long now = SystemClock.elapsedRealtime();
        if (quality.windowStartMs <= 0) {
            quality.reset(now);
            return;
        }
        long windowMs = now - quality.windowStartMs;
        if (windowMs < QUALITY_SUMMARY_INTERVAL_MS) return;
        Log.i(QUALITY_TAG, qualityLine(windowMs));
        quality.reset(now);
    }

    /** 失败 / 重连前输出一次即时快照，不受节流限制。 */
    private void logQualitySnapshot(String reason) {
        long windowMs = Math.max(1, SystemClock.elapsedRealtime() - quality.windowStartMs);
        Log.w(QUALITY_TAG, reason + " | " + qualityLine(windowMs));
    }

    private String qualityLine(long windowMs) {
        return String.format(Locale.ROOT,
                "window=%ds avgBitrate=%dkbps estBitrate=%dkbps loads=%d maxLoad=%dms "
                        + "bufferAhead=%dms rebuffers=%d droppedFrames=%d "
                        + "audioUnderruns=%d loadErrors=%d codecErrors(v/a)=%d/%d url=%s",
                windowMs / 1000,
                averageKbps(quality.loadedBytes, windowMs),
                quality.lastBitrateEstimate / 1000,
                quality.loadCount,
                quality.maxLoadMs,
                bufferedAheadMs(),
                rebufferCount,
                quality.droppedFrames,
                quality.audioUnderruns,
                quality.loadErrors,
                quality.videoCodecErrors,
                quality.audioCodecErrors,
                url);
    }

    /** 一个汇总窗口内的质量计数器（再缓冲次数是会话级，单独保存在外层）。 */
    private static final class QualityStats {
        long windowStartMs;
        long loadedBytes;
        long loadCount;
        long maxLoadMs;
        long droppedFrames;
        long audioUnderruns;
        long loadErrors;
        long videoCodecErrors;
        long audioCodecErrors;
        /** 最近一次带宽估计，跨窗口保留，清零会让汇总行短暂显示 0。 */
        long lastBitrateEstimate;

        void reset(long now) {
            windowStartMs = now;
            loadedBytes = 0;
            loadCount = 0;
            maxLoadMs = 0;
            droppedFrames = 0;
            audioUnderruns = 0;
            loadErrors = 0;
            videoCodecErrors = 0;
            audioCodecErrors = 0;
        }
    }
}
