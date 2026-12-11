package com.ying.iptv;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ying.iptv.data.Channel;
import com.ying.iptv.data.ChannelQuality;
import com.ying.iptv.data.Playlist;
import com.ying.iptv.data.PlaylistRepository;
import com.ying.iptv.data.Prefs;
import com.ying.iptv.data.Source;
import com.ying.iptv.data.TvodRepository;
import com.ying.iptv.nas.NasEntry;
import com.ying.iptv.nas.SmbConfig;
import com.ying.iptv.nas.SmbNasBrowser;
import com.ying.iptv.nas.StrmParser;
import com.ying.iptv.player.PlayerController;
import com.ying.iptv.player.SeekPolicy;
import com.ying.iptv.player.SeamlessSwitchController;
import com.ying.iptv.ui.ChannelAdapter;
import com.ying.iptv.ui.GroupAdapter;
import com.ying.iptv.ui.TvodAdapter;
import com.ying.iptv.ui.VodAdapter;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 直播主界面：打开即播、遥控器换台、频道列表、收藏。 */
public class MainActivity extends AppCompatActivity
        implements ChannelAdapter.Listener, GroupAdapter.Listener, PlayerController.Listener {

    private static final String GROUP_FAVORITES = "@fav";
    private static final String GROUP_UNGROUPED = "@none";
    private static final String STATE_GROUP = "selected_group";
    /** 稳定播放这么久之后，才把自动换线状态复位，视为一次新的播放会话。 */
    private static final long STABLE_RESET_MS = 8000L;
    private static final long FAILOVER_WINDOW_MS = 60000L;
    private static final int MAX_AUTO_SWITCHES = 8;

    private Prefs prefs;
    private Playlist playlist;
    private Channel current;
    /** 当前频道正播的线路下标，默认 0（首条线路）。 */
    private int currentLine;
    /** 已选中但尚未上屏的频道/线路；current 始终代表画面上正在播的频道。 */
    private Channel pendingChannel;
    private int pendingLine = -1;
    /** 自动换线路重试的起始线路下标，-1 表示不在自动换线中。 */
    private int lineFallbackStart = -1;
    /** 所有线路首轮都失败后，是否已用过「完整重连」兜底，避免无限循环。 */
    private boolean finalRetryUsed;
    /** 自动换线的频次限制，防止抖动源在 READY/ERROR 之间反复触发无限换线。 */
    private int autoSwitchCount;
    private long autoSwitchWindowStart;
    /** 本次运行中各频道已验证稳定的线路，关闭「记忆」时也有效。 */
    private final Map<String, Integer> stableLines = new HashMap<>();
    private String selectedGroup;
    private String loadedSourceUrl;
    private boolean loadingPlaylist;
    private boolean playFailed;

    private PlayerView playerView;
    /** 无缝切台用的第二张视频层：平时藏在在播画面之下，首帧就绪后才切到前台。 */
    private PlayerView playerViewNext;
    private SeamlessSwitchController controller;
    /** 只覆盖视频层的亮度补偿 View，位于所有 UI 之下。 */
    private View brightnessOverlay;
    /** SharedPreferences 只弱引用监听器，必须在这里保持强引用。 */
    private SharedPreferences.OnSharedPreferenceChangeListener prefsListener;

    private LinearLayout status;
    private ProgressBar progress;
    private TextView statusText;
    private LinearLayout emptyPanel;
    private TextView emptyAction;
    private LinearLayout overlay;
    private LinearLayout infoBar;
    private LinearLayout switchBanner;
    private TextView infoNumber, infoName, infoGroup, infoClock, btnSource;
    private TextView bannerNumber, bannerName;
    private TextView listTitle, listCount, btnSettings, numberInput;
    private RecyclerView channelList, groupList;
    /** NAS 媒体库：入口按钮、面板、目录网格与状态文本。 */
    private TextView btnVod, vodStatus, vodBack;
    private View vodPanel, groupPanel;
    private RecyclerView vodList;
    private VodAdapter vodAdapter;
    /** 当前频道列表浮层展示的是直播频道还是 NAS 媒体库。 */
    private boolean vodMode;
    /** SMB 配置与浏览器，进入 NAS 栏目时按当前配置重建。 */
    private SmbConfig smbConfig;
    private SmbNasBrowser nasBrowser;
    /** 当前 browser 对应的配置；配置未变时复用会话，变了才重建。 */
    private SmbConfig nasBrowserConfig;
    /** 当前浏览的 NAS 相对目录，空串为根目录；目录栈用于「返回上级」。 */
    private String nasPath = "";
    private final Deque<String> nasStack = new ArrayDeque<>();
    /** 正在播放的 NAS 影片 key（路径），null 表示当前是直播。 */
    private String nasPlayingPath;
    /** 播放进度保存定时器：每 5 秒与退出播放时写一次。 */
    private final Runnable saveNasProgress = new Runnable() {
        @Override
        public void run() {
            saveCurrentNasProgress();
            handler.postDelayed(this, 5000L);
        }
    };

    private ChannelAdapter channelAdapter;
    private GroupAdapter groupAdapter;
    /** 回看：独立加载的节目单（归一化频道名 -> 节目），不混入直播列表。 */
    private java.util.Map<String, List<TvodRepository.Program>> tvodByChannel =
            new java.util.HashMap<>();
    private View catchupPanel;
    private TextView catchupTitle, catchupDate;
    private RecyclerView catchupList;
    private TvodAdapter tvodAdapter;
    private Channel catchupChannel;
    private boolean tvodPlaying;
    private TvodRepository.Program tvodProgram;
    /** 回看首帧已提交上屏后才允许 seek，避免 seek 打到旧台播放器上。 */
    private boolean tvodReady;
    /** 回看进度条 OSD 与待提交的 seek 目标（连按累加，停顿 600ms 后真正 seek）。 */
    private View seekOsd;
    private TextView seekCurrent, seekTotal;
    private ProgressBar seekBar;
    private long pendingSeekMs = -1L;
    private boolean tvodPaused;
    /** 实际已提交上屏的线路；currentLine 在切台途中会被改写，不能代表在播源。 */
    private int committedLine = -1;
    /** 线路来源：自动备源不写成用户首选。 */
    private static final int ORIGIN_USER = 0, ORIGIN_AUTO = 1;
    private int lineOrigin = ORIGIN_USER;
    /** 待切台已试过的线路与是否已降级直连（绕 GOP）。 */
    private final java.util.Set<Integer> pendingTried = new java.util.HashSet<>();
    private boolean pendingDirectTried;
    private boolean bypassGopOnce;
    private TextView emptyHint;
    private long centerDownAt;
    private boolean centerLongHandled;
    /** 预热串行队列：只执行最新一次，旧请求作废，避免并发预热互相踢频道。 */
    private final java.util.concurrent.ExecutorService prewarmExec =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicInteger prewarmSeq =
            new java.util.concurrent.atomic.AtomicInteger();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final StringBuilder digits = new StringBuilder();
    private long lastBackTime;

    private final Runnable commitDigits = () -> {
        String text = digits.toString();
        digits.setLength(0);
        numberInput.setVisibility(View.GONE);
        if (text.isEmpty() || playlist == null) return;
        try {
            int number = Integer.parseInt(text);
            Channel channel = playlist.byNumber(number);
            if (channel != null) {
                currentLine = preferredLineFor(channel);
                play(channel, true);
            } else toast("没有 " + number + " 号频道");
        } catch (NumberFormatException ignored) {
        }
    };

    private final Runnable hideBanner = () -> switchBanner.setVisibility(View.GONE);
    private final Runnable hideInfo = () -> infoBar.setVisibility(View.GONE);
    private final Runnable hideFailureHint = this::hideStatus;
    /** 稳定播放 8 秒后复位换线额度，之后再次断流才算新的故障回合。 */
    private final Runnable resetFailover = () -> {
        finalRetryUsed = false;
        autoSwitchCount = 0;
        autoSwitchWindowStart = 0;
        lineFallbackStart = -1;
        if (current != null) controller.setFastFailover(current.hasMultipleLines());
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        prefs = Prefs.get(this);
        if (savedInstanceState != null) selectedGroup = savedInstanceState.getString(STATE_GROUP);

        bindViews();
        setupLists();

        controller = new SeamlessSwitchController(this, playerView, playerViewNext);
        controller.setListener(this);

        // 画面设置：先恢复上次的值，再监听设置页的实时修改。
        // 设置页是半透明悬浮 Activity，改值时视频仍在播放，需要立刻生效。
        controller.setColorRangeMode(prefs.getColorRangeMode());
        controller.setAudioGain(prefs.getAudioGain());
        controller.setAspectMode(prefs.getAspectMode());
        applyBrightness(prefs.getBrightness());
        prefsListener = (sharedPreferences, key) -> {
            if (Prefs.KEY_BRIGHTNESS.equals(key)) {
                applyBrightness(prefs.getBrightness());
            } else if (Prefs.KEY_COLOR_RANGE.equals(key)) {
                controller.setColorRangeMode(prefs.getColorRangeMode());
            } else if ("audio_gain".equals(key)) {
                controller.setAudioGain(prefs.getAudioGain());
            } else if ("aspect_mode".equals(key)) {
                controller.setAspectMode(prefs.getAspectMode());
            }
        };
        prefs.registerChangeListener(prefsListener);

        loadPlaylist(false);
    }

    private void bindViews() {
        playerView = findViewById(R.id.player_view);
        playerViewNext = findViewById(R.id.player_view_next);
        brightnessOverlay = findViewById(R.id.brightness_overlay);
        status = findViewById(R.id.status);
        progress = findViewById(R.id.progress);
        statusText = findViewById(R.id.status_text);
        emptyPanel = findViewById(R.id.empty_panel);
        emptyAction = findViewById(R.id.empty_action);
        overlay = findViewById(R.id.overlay);
        infoBar = findViewById(R.id.info_bar);
        switchBanner = findViewById(R.id.switch_banner);
        infoNumber = findViewById(R.id.info_number);
        infoName = findViewById(R.id.info_name);
        infoGroup = findViewById(R.id.info_group);
        infoClock = findViewById(R.id.info_clock);
        btnSource = findViewById(R.id.btn_source);
        bannerNumber = findViewById(R.id.banner_number);
        bannerName = findViewById(R.id.banner_name);
        listTitle = findViewById(R.id.list_title);
        listCount = findViewById(R.id.list_count);
        btnSettings = findViewById(R.id.btn_settings);
        numberInput = findViewById(R.id.number_input);
        channelList = findViewById(R.id.channel_list);
        groupList = findViewById(R.id.group_list);
        btnVod = findViewById(R.id.btn_vod);
        vodPanel = findViewById(R.id.vod_panel);
        vodList = findViewById(R.id.vod_list);
        vodStatus = findViewById(R.id.vod_status);
        vodBack = findViewById(R.id.vod_back);
        groupPanel = findViewById(R.id.group_panel);
        catchupPanel = findViewById(R.id.catchup_panel);
        catchupTitle = findViewById(R.id.catchup_title);
        catchupDate = findViewById(R.id.catchup_date);
        catchupList = findViewById(R.id.catchup_list);
        emptyHint = findViewById(R.id.empty_hint);
        seekOsd = findViewById(R.id.seek_osd);
        seekCurrent = findViewById(R.id.seek_current);
        seekTotal = findViewById(R.id.seek_total);
        seekBar = findViewById(R.id.seek_bar);

        emptyAction.setOnClickListener(v -> openSettings());
        btnSettings.setOnClickListener(v -> openSettings());
        btnVod.setVisibility(View.GONE); // NAS 电影功能已移除；VOD 接口占位保留给机顶盒资源
        vodBack.setOnClickListener(v -> {
            if (!nasStack.isEmpty()) navigateUp();
            else showLivePanel();
        });
        btnSource.setOnClickListener(v -> {
            if (current != null) showLinePicker(current);
        });
    }

    private void setupLists() {
        groupAdapter = new GroupAdapter(this);
        groupList.setLayoutManager(new LinearLayoutManager(this));
        groupList.setAdapter(groupAdapter);
        groupList.setNextFocusRightId(R.id.channel_list);

        channelAdapter = new ChannelAdapter(this);
        GridLayoutManager grid = new GridLayoutManager(this, 4);
        channelList.setLayoutManager(grid);
        channelList.setAdapter(channelAdapter);
        channelList.setItemAnimator(null);
        channelList.setNextFocusLeftId(R.id.group_list);
        btnSettings.setNextFocusDownId(R.id.channel_list);
        btnSettings.setNextFocusLeftId(R.id.channel_list);

        // NAS 媒体库网格：文件夹进入下一级，影片/STRM 打开播放详情。
        com.ying.iptv.ui.PosterLoader.init(this);
        vodAdapter = new VodAdapter(this::onNasEntryClick);
        vodAdapter.setResumeLookup(entry -> prefs.getNasPosition(nasKey(entry)));
        GridLayoutManager vodGrid = new GridLayoutManager(this, 4);
        vodList.setLayoutManager(vodGrid);
        vodList.setAdapter(vodAdapter);
        vodList.setItemAnimator(null);

        tvodAdapter = new TvodAdapter(new TvodAdapter.Listener() {
            @Override public void onLive() {
                if (catchupChannel != null) {
                    boolean alreadyLive = !tvodPlaying && current != null
                            && catchupChannel.key().equals(current.key());
                    if (!alreadyLive) {
                        // 直播行播默认（最清晰）源，不播记忆的低清源。
                        currentLine = catchupChannel.bestLineIndex();
                        lineOrigin = ORIGIN_USER;
                        boolean wasTvod = tvodPlaying;
                        tvodPlaying = false;
                        tvodProgram = null;
                        play(catchupChannel, true, wasTvod);
                    }
                }
                hideCatchup();
                hideOverlay();
            }
            @Override public void onProgram(TvodRepository.Program program) {
                playTvod(program);
            }
            @Override public void onPickSource() {
                if (catchupChannel != null) showLinePicker(catchupChannel);
            }
        });
        catchupList.setLayoutManager(new LinearLayoutManager(this));
        catchupList.setAdapter(tvodAdapter);
        catchupList.setItemAnimator(null);
    }

    private void playTvod(TvodRepository.Program program) {
        resetSeekOsd();
        tvodPlaying = true;
        tvodReady = false;
        tvodProgram = program;
        pendingChannel = null;
        pendingLine = -1;
        nasPlayingPath = null;
        controller.setFastFailover(false);
        controller.play(program.url);
        String title = program.title == null || program.title.isEmpty() ? "回看" : program.title;
        setStatus("回看 " + program.channelName + " " + program.start + "-" + program.end
                + " " + title, true);
        bannerNumber.setText(current == null ? "" : current.displayNumber());
        bannerName.setText("回看 " + program.start + "-" + program.end + " " + title
                + "（返回键回直播）");
        switchBanner.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideBanner);
        handler.postDelayed(hideBanner, 4000);
        hideCatchup();
        hideOverlay();
    }

    // ---------------- 回看快进/快退 + 进度条 OSD（机顶盒式） ----------------

    private final Runnable commitSeek = () -> {
        if (pendingSeekMs < 0L || !tvodPlaying || controller == null) return;
        long target = pendingSeekMs;
        pendingSeekMs = -1L;
        controller.player().seekTo(target);
        android.util.Log.i("TvodSeek", "seekTo=" + target + " dur=" + controller.duration());
    };

    private final Runnable seekOsdTick = new Runnable() {
        @Override
        public void run() {
            if (seekOsd == null || seekOsd.getVisibility() != View.VISIBLE) return;
            refreshSeekOsd();
            handler.postDelayed(this, 500L);
        }
    };

    private final Runnable hideSeekOsd = () -> {
        if (tvodPaused) return; // 暂停时进度条常显，恢复播放后再隐藏
        if (seekOsd != null) seekOsd.setVisibility(View.GONE);
        handler.removeCallbacks(seekOsdTick);
    };

    /** 右键快进 / 左键快退 30 秒，连按累加；OSD 立即更新，停顿 600ms 后真正 seek。 */
    private void seekTvod(int direction) {
        if (!tvodReady) {
            toast("回看加载中…");
            return;
        }
        long base = pendingSeekMs >= 0L ? pendingSeekMs
                : Math.max(0L, controller.currentPosition());
        pendingSeekMs = SeekPolicy.target(base, direction, controller.duration());
        handler.removeCallbacks(commitSeek);
        handler.postDelayed(commitSeek, 600L);
        showSeekOsd();
    }

    /** 确认键/播放暂停键：回看播放/暂停切换。 */
    private void toggleTvodPause() {
        if (!tvodReady) {
            toast("回看加载中…");
            return;
        }
        tvodPaused = !tvodPaused;
        controller.player().setPlayWhenReady(!tvodPaused);
        showSeekOsd();
    }

    private void showSeekOsd() {
        if (seekOsd == null) return;
        seekOsd.setVisibility(View.VISIBLE);
        refreshSeekOsd();
        handler.removeCallbacks(seekOsdTick);
        handler.postDelayed(seekOsdTick, 500L);
        handler.removeCallbacks(hideSeekOsd);
        handler.postDelayed(hideSeekOsd, 4000L);
    }

    private void refreshSeekOsd() {
        if (controller == null) return;
        long pos = pendingSeekMs >= 0L ? pendingSeekMs
                : Math.max(0L, controller.currentPosition());
        long dur = controller.duration();
        seekCurrent.setText((tvodPaused ? "❚❚ " : "") + SeekPolicy.clock(pos));
        seekTotal.setText(SeekPolicy.clock(dur));
        seekBar.setProgress(SeekPolicy.progressPermille(pos, dur));
    }

    /** 切台/回直播/新回看/失败时清掉进度条与暂停态，绝不带进直播。 */
    private void resetSeekOsd() {
        pendingSeekMs = -1L;
        tvodPaused = false;
        handler.removeCallbacks(commitSeek);
        handler.removeCallbacks(seekOsdTick);
        handler.removeCallbacks(hideSeekOsd);
        if (seekOsd != null) seekOsd.setVisibility(View.GONE);
    }

    /** EPG：当前正在播 / 下一节目（tvod 节目单含未来时段）。 */
    private TvodRepository.Program[] nowNextPrograms(Channel channel) {
        TvodRepository.Program[] out = new TvodRepository.Program[2];
        if (channel == null) return out;
        List<TvodRepository.Program> all =
                tvodByChannel.get(TvodRepository.normalize(channel.name));
        if (all == null) return out;
        String now = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        for (TvodRepository.Program pr : all) {
            if (pr.start.compareTo(now) <= 0 && pr.end.compareTo(now) > 0) out[0] = pr;
            if (pr.start.compareTo(now) > 0 && (out[1] == null
                    || pr.start.compareTo(out[1].start) < 0)) out[1] = pr;
        }
        return out;
    }

    private String nowProgramText(Channel channel) {
        TvodRepository.Program[] nn = nowNextPrograms(channel);
        if (nn[0] == null) return null;
        String t = nn[0].title == null || nn[0].title.isEmpty() ? "" : nn[0].title;
        return "正在播 " + nn[0].start + "-" + nn[0].end + (t.isEmpty() ? "" : " " + t);
    }

    private List<TvodRepository.Program> tvodFor(Channel channel) {
        if (channel == null) return null;
        List<TvodRepository.Program> all =
                tvodByChannel.get(TvodRepository.normalize(channel.name));
        if (all == null || all.isEmpty()) return null;
        Date nowDate = new Date();
        String now = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(nowDate);
        String today = new SimpleDateFormat("MM-dd", Locale.getDefault()).format(nowDate);
        List<TvodRepository.Program> past = new ArrayList<>();
        for (TvodRepository.Program program : all) {
            // 只比 HH:mm 会把明天凌晨的节目也算成「已播」混进回看表；
            // 带日期时先比日期：未来日期一律排除，今天再比开始时间。
            if (program.date != null && !program.date.isEmpty()) {
                int cmp = program.date.compareTo(today);
                // 跨年：12 月看到 01-xx 是明年（未来），1 月看到 12-xx 是去年（已播）。
                if (today.startsWith("12-") && program.date.startsWith("01-")) cmp = 1;
                if (today.startsWith("01-") && program.date.startsWith("12-")) cmp = -1;
                if (cmp > 0) continue;
                if (cmp < 0) { past.add(program); continue; }
            }
            if (program.start.compareTo(now) <= 0) past.add(program);
        }
        return past.isEmpty() ? null : past;
    }

    private void showCatchup(Channel channel) {
        List<TvodRepository.Program> programs = tvodFor(channel);
        if (programs == null) {
            toast(channel.name + " 暂无回看节目单");
            return;
        }
        catchupChannel = channel;
        catchupTitle.setText(channel.displayNumber() + "  " + channel.name + " · 回看");
        TvodRepository.Program[] nn = nowNextPrograms(channel);
        StringBuilder dateText = new StringBuilder(
                new SimpleDateFormat("MM月dd日/EEE", Locale.CHINA).format(new Date())
                + " · 共 " + programs.size() + " 个可回看节目");
        if (nn[0] != null) dateText.append(" · ").append(nowProgramText(channel));
        if (nn[1] != null) dateText.append(" · 下一 ").append(nn[1].start)
                .append(nn[1].title == null || nn[1].title.isEmpty() ? "" : " " + nn[1].title);
        catchupDate.setText(dateText.toString());
        tvodAdapter.setData(programs, channel.hasMultipleLines(), nowProgramText(channel));
        catchupPanel.setVisibility(View.VISIBLE);
        catchupList.post(() -> {
            // 默认焦点在直播行（回看节目上方按时间升序排列）：
            // 上翻依次是最近到更早的回看节目，下翻回到直播。
            int target = tvodAdapter.livePosition();
            RecyclerView.LayoutManager manager = catchupList.getLayoutManager();
            if (manager instanceof LinearLayoutManager) {
                int offset = Math.max(0, catchupList.getHeight() * 2 / 3);
                ((LinearLayoutManager) manager).scrollToPositionWithOffset(target, offset);
            }
            catchupList.post(() -> {
                RecyclerView.ViewHolder holder =
                        catchupList.findViewHolderForAdapterPosition(target);
                if (holder != null) holder.itemView.requestFocus();
                else catchupList.requestFocus();
            });
        });
    }

    private void hideCatchup() {
        catchupPanel.setVisibility(View.GONE);
        catchupChannel = null;
    }

    // ---------------- 直播源加载 ----------------

    private void loadPlaylist(boolean force) {
        if (loadingPlaylist) return;
        Source source = prefs.currentSource();
        if (source == null) {
            // 尚未配置直播源：进入引导页，去设置里添加
            loadingPlaylist = false;
            emptyPanel.setVisibility(View.VISIBLE);
            emptyAction.requestFocus();
            return;
        }
        loadingPlaylist = true;
        // 本地/异地分策略：订阅为内网地址走本地小缓冲快切台，公网域名走异地缓冲门。
        controller.setRemoteMode(BuildConfig.NETWORK_FLAVOR && isRemoteSource(source.url)); // 缓冲门仅网络版，电信版快切优先
        loadedSourceUrl = source.url;
        emptyPanel.setVisibility(View.GONE);
        setStatus(getString(R.string.loading), true);

        final String requestedUrl = source.url;
        PlaylistRepository.load(this, source.url, force, new PlaylistRepository.Callback() {
            @Override
            public void onLoading(boolean fromNetwork) {
                setStatus(getString(R.string.loading), true);
            }

            @Override
            public void onSuccess(Playlist result, boolean fromCache) {
                if (!requestedUrl.equals(loadedSourceUrl)) return; // 已切源，旧回调作废
                loadingPlaylist = false;
                // 电信版隐藏低码率占位频道（名称以「低码率」开头），不显示不占号。
                if (!BuildConfig.NETWORK_FLAVOR) {
                    java.util.List<Channel> kept = new java.util.ArrayList<>();
                    for (Channel c : result.channels) {
                        if (c.name == null || !c.name.startsWith("低码率")) kept.add(c);
                    }
                    result = new Playlist(kept);
                }
                // 双源融合第二次回送：记住正在播/待切的线路地址，换成融合后
                // 的频道对象但绝不重启播放，电信主力画面无感。
                String playingUrl = current != null && committedLine >= 0
                        ? current.lineUrl(committedLine) : null;
                String pendingUrl = pendingChannel != null && pendingLine >= 0
                        ? pendingChannel.lineUrl(pendingLine) : null;
                playlist = result;
                hideStatus();
                // 回看独立异步加载：不阻塞直播列表，失败静默无标记
                if (!BuildConfig.NETWORK_FLAVOR && loadedSourceUrl != null
                        && tvodByChannel.isEmpty()) { // 回看仅电信版
                    TvodRepository.load(loadedSourceUrl, map -> {
                        tvodByChannel = map;
                        channelAdapter.setCatchupNames(map.keySet());
                    });
                }
                refreshGroups();
                refreshChannelList();

                if (playingUrl != null || pendingUrl != null) {
                    Channel remappedCurrent = playingUrl != null ? findByUrl(playingUrl) : null;
                    if (remappedCurrent != null) {
                        current = remappedCurrent;
                        committedLine = current.lineIndexOfUrl(playingUrl);
                        if (pendingChannel == null) currentLine = committedLine;
                        updateInfo(current);
                        channelAdapter.setSelected(current.number);
                    }
                    Channel remappedPending = pendingUrl != null ? findByUrl(pendingUrl) : null;
                    if (remappedPending != null) {
                        pendingChannel = remappedPending;
                        pendingLine = pendingChannel.lineIndexOfUrl(pendingUrl);
                        currentLine = pendingLine;
                    }
                    if (remappedCurrent != null || remappedPending != null) return;
                }

                Channel target = current != null ? findByUrl(current.url) : findLastChannel();
                if (target == null && !playlist.channels.isEmpty()) {
                    target = playlist.channels.get(0);
                }
                if (target != null) {
                    // 先按用户记忆的清晰度选源；同档时再恢复该频道上次稳定线路。
                    currentLine = preferredLineFor(target);
                    play(target, current != null);
                }
            }

            @Override
            public void onError(String message) {
                loadingPlaylist = false;
                setStatus(getString(R.string.source_refresh_failed, message), false);
                if (playlist == null || playlist.isEmpty()) {
                    emptyPanel.setVisibility(View.VISIBLE);
                    emptyAction.requestFocus();
                }
            }
        });
    }

    private Channel findLastChannel() {
        String last = prefs.getLastUrl();
        if (last == null) return null;
        return findByUrl(last);
    }

    private Channel findByUrl(String url) {
        if (playlist == null || url == null) return null;
        for (Channel c : playlist.channels) {
            // 任一线路地址匹配即命中（多线路频道用非首条线路地址也能找到）
            if (c.lineIndexOfUrl(url) >= 0) return c;
        }
        return null;
    }

    // ---------------- 播放 ----------------

    private void play(Channel channel, boolean showBanner) {
        play(channel, showBanner, false);
    }

    private void play(Channel channel, boolean showBanner, boolean force) {
        if (channel == null) return;
        resetSeekOsd();
        if (currentLine < 0 || currentLine >= channel.lineCount())
            currentLine = channel.bestLineIndex();
        // 已在播同一频道同一源：不重复 prepare（OK 直播行/重复点选不双重切台）。
        if (!force && !tvodPlaying && nasPlayingPath == null && !playFailed
                && pendingChannel == null && current != null
                && channel.key().equals(current.key()) && currentLine == committedLine) {
            if (showBanner) showSwitchBanner(channel);
            return;
        }
        // 待切的正是同一频道同一源：同样不重复发起。
        if (!force && pendingChannel != null && channel.key().equals(pendingChannel.key())
                && currentLine == pendingLine) {
            if (showBanner) showSwitchBanner(channel);
            return;
        }
        pendingTried.clear();
        pendingTried.add(currentLine);
        pendingDirectTried = false;
        startPending(channel, currentLine, showBanner);
    }

    private void startPending(Channel channel, int line, boolean showBanner) {
        // M1：current 只代表实际在播频道。切台先记到 pending，首帧提交成功（onReady）
        // 后才提升为 current；失败时旧台继续播并自动换备用源。
        pendingChannel = channel;
        currentLine = line;
        pendingLine = line;
        playFailed = false;
        resetFailoverState();
        controller.setFastFailover(channel.hasMultipleLines());
        controller.play(gopUrl(channel.lineUrl(line)));
        setStatus(getString(R.string.loading_channel, channel.name), true);
        if (showBanner && overlay.getVisibility() != View.VISIBLE) showSwitchBanner(channel);
    }

    /** 切换到当前频道的指定线路。automatic=true 为故障自动换线，不弹换台横幅。 */
    private void playLine(int line, boolean automatic) {
        resetSeekOsd();
        if (current == null) return;
        if (line < 0 || line >= current.lineCount()) return;
        lineOrigin = automatic ? ORIGIN_AUTO : ORIGIN_USER;
        currentLine = line;
        // 同一频道的换线：pendingChannel 就是 current，失败仍按在播台走换线链。
        pendingChannel = current;
        pendingLine = line;
        playFailed = false;
        handler.removeCallbacks(resetFailover);
        if (!automatic) {
            resetFailoverState();
            controller.setFastFailover(current.hasMultipleLines());
        }
        String url = gopUrl(current.lineUrl(line));
        controller.play(url);
        updateInfo(current);
        channelAdapter.setSelected(current.number);
        if (automatic) {
            setStatus(getString(R.string.switching_line, line + 1, current.lineCount()), true);
            switchBanner.setVisibility(View.GONE);
        } else {
            setStatus(getString(R.string.switching_line, line + 1, current.lineCount()), true);
            // 左键/源选择框切源：横幅明确写出切到哪个源，不依赖 INFO 键的信息栏。
            showSourceSwitchBanner(current, line);
        }
    }

    private void resetFailoverState() {
        playFailed = false;
        lineFallbackStart = -1;
        finalRetryUsed = false;
        autoSwitchCount = 0;
        autoSwitchWindowStart = 0;
        handler.removeCallbacks(resetFailover);
    }

    /** 订阅 URL 是否异地源：内网/回环/.local 为本地，其余公网为异地。 */
    static boolean isRemoteSource(String url) {
        if (url == null) return false;
        try {
            String host = new java.net.URI(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase(java.util.Locale.ROOT);
            if (host.equals("localhost") || host.endsWith(".local")) return false;
            if (host.startsWith("192.168.") || host.startsWith("10.")
                    || host.startsWith("127.") || host.startsWith("169.254.")) return false;
            if (host.startsWith("172.")) {
                String[] parts = host.split("\\.");
                if (parts.length == 4) {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 16 && second <= 31) return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean remoteSource() {
        Source s = prefs.currentSource();
        return s != null && isRemoteSource(s.url);
    }

    /** 先按全局记忆的清晰度选档，再在同档线路里恢复该频道上次稳定源。 */
    private int preferredLineFor(Channel channel) {
        // 电信双源融合：有电信线就默认电信最优线，稳定/清晰度记忆不能
        // 把默认拉到 1905；手动选 1905 只在当前频道内有效，切走再回来回主力。
        if (!BuildConfig.NETWORK_FLAVOR && channel.hasPrimaryLine()
                && channel.lines.stream().anyMatch(l -> l.isSupplement())) {
            return channel.bestLineIndex();
        }
        int selected = channel.lineForQuality(prefs.getPreferredQuality());
        ChannelQuality selectedQuality = channel.lineQuality(selected);
        // 异地源央视频降级优先于稳定线记忆：旧记忆若停在央视频线，
        // 否则每次切台仍先试缓冲余量近乎为零的央视频线，降级形同虚设。
        if (remoteSource() && isYangshipinLine(channel, selected)) {
            for (int i = 0; i < channel.lineCount(); i++) {
                if (channel.lineQuality(i) == selectedQuality
                        && !isYangshipinLine(channel, i)) {
                    selected = i;
                    break;
                }
            }
        }
        // 定版：网络版默认咪咕（流畅），央视频只作手动可选高清源。
        // 稳定线记忆也不能把默认拉回央视频，否则降级形同虚设。
        Integer session = stableLines.get(channel.key());
        if (session != null && session >= 0 && session < channel.lineCount()
                && channel.lineQuality(session) == selectedQuality
                && !(remoteSource() && isYangshipinLine(channel, session))) {
            return session;
        }
        int saved = prefs.getPreferredLine(channel.key());
        if (saved >= 0 && saved < channel.lineCount()
                && channel.lineQuality(saved) == selectedQuality
                && !(remoteSource() && isYangshipinLine(channel, saved))) {
            return saved;
        }
        return selected;
    }

    private static boolean isYangshipinLine(Channel channel, int line) {
        String label = channel.lineLabel(line);
        String url = channel.lineUrl(line);
        return (label != null && label.contains("央视频"))
                || (url != null && url.contains("ysp-"));
    }

    /** 本地电信源走 GOP 缓存代理 8084（首帧关键帧起推）；异地源不变。 */
    private String gopUrl(String url) {
        if (url == null) return null;
        if (bypassGopOnce) {
            bypassGopOnce = false;
            return url; // 降级直连 8081，绕开故障的 GOP 缓存
        }
        if (url.contains(":8081/rtp/")) {
            return url.replace(":8081/rtp/", ":8084/rtp/");
        }
        return url;
    }

    private final Runnable narrowPrewarm = () -> prewarmAdjacent(1);

    /** 按列表顺序以当前频道为中心预热相邻频道 GOP 缓存。 */
    private void prewarmAdjacent(int radius) {
        if (BuildConfig.NETWORK_FLAVOR) return; // GOP预热仅电信版
        if (playlist == null || current == null) return;
        // 当前看 1905 补充频道时预热降为相邻 1 台低优先，不抢补充源带宽。
        if (!current.hasPrimaryLine()) radius = Math.min(radius, 1);
        int index = playlist.channels.indexOf(current);
        if (index < 0) return;
        StringBuilder list = new StringBuilder();
        String prewarmHost = null;
        for (int i = Math.max(0, index - radius);
             i <= Math.min(playlist.size() - 1, index + radius); i++) {
            Channel c = playlist.channels.get(i);
            int line = preferredLineFor(c);
            // 1905 补充线永不进 GOP 预热，只预热电信主力线。
            if (line < 0 || c.lines.get(line).isSupplement()) continue;
            String url = c.lineUrl(line);
            if (url == null || !url.contains(":8081/rtp/")) continue;
            int at = url.indexOf("/rtp/");
            if (at < 0) continue;
            try { prewarmHost = new java.net.URL(url).getHost(); } catch (Exception ignored) {}
            if (list.length() > 0) list.append(",");
            try { list.append(java.net.URLEncoder.encode(url.substring(at), "UTF-8")); }
            catch (Exception ignored) { list.append(url.substring(at)); }
        }
        if (list.length() == 0 || prewarmHost == null) return;
        String api = "http://" + prewarmHost + ":8084/prewarm?list=" + list;
        final int seq = prewarmSeq.incrementAndGet();
        prewarmExec.execute(() -> {
            if (seq != prewarmSeq.get()) return; // 只跑最新一次预热
            try {
                java.net.HttpURLConnection conn =
                        (java.net.HttpURLConnection) new java.net.URL(api).openConnection();
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(3000);
                conn.getResponseCode();
                conn.disconnect();
            } catch (Exception ignored) {
            }
        });
    }

    private void switchChannel(int delta) {
        if (playlist == null || playlist.isEmpty()) return;
        // 快速连切以待切频道为基准累加，否则首帧提交前连按都算到同一台、丢键。
        Channel base = pendingChannel != null ? pendingChannel : current;
        int index = base == null ? -1 : playlist.channels.indexOf(base);
        if (index < 0) index = 0;
        int next = (index + delta + playlist.size()) % playlist.size();
        Channel nextChannel = playlist.channels.get(next);
        tvodPlaying = false;
        tvodProgram = null;
        lineOrigin = ORIGIN_USER;
        currentLine = preferredLineFor(nextChannel);
        play(nextChannel, true);
    }

    @Override
    public void onReady() {
        // 只有新台首帧真正提交成功，才把选中的频道/线路变成"当前在播"。
        if (pendingChannel != null) {
            current = pendingChannel;
            currentLine = pendingLine >= 0 && pendingLine < current.lineCount()
                    ? pendingLine : current.bestLineIndex();
            committedLine = currentLine;
            pendingChannel = null;
            pendingLine = -1;
            pendingTried.clear();
            prefs.setLastUrl(current.lineUrl(currentLine));
            updateInfo(current);
            channelAdapter.setSelected(current.number);
        }
        handler.removeCallbacks(hideFailureHint);
        if (tvodPlaying) tvodReady = true;
        if (!tvodPlaying && nasPlayingPath == null) {
            prewarmAdjacent(2);
            handler.removeCallbacks(narrowPrewarm);
            handler.postDelayed(narrowPrewarm, 120000L);
        }
        playFailed = false;
        lineFallbackStart = -1;
        // NAS 影片不走直播换线记忆；只清状态，进度由定时器记录。
        if (nasPlayingPath == null && current != null && !tvodPlaying) {
            stableLines.put(current.key(), currentLine);
            // 自动切换的备源只记本会话，不写成用户首选，避免下次默认播低清备源。
            if (lineOrigin != ORIGIN_AUTO) {
                prefs.setPreferredLine(current.key(), currentLine);
            }
        }
        // 只有稳定播放一段时间才复位换线额度；抖动源短暂 READY 不重置，
        // 否则会形成「就绪 → 断流 → 换线」的无限循环。
        handler.removeCallbacks(resetFailover);
        handler.postDelayed(resetFailover, STABLE_RESET_MS);
        hideStatus();
    }

    @Override
    public void onBuffering() {
        // seek 引起的缓冲不弹状态条，进度条 OSD 已在显示。
        if (pendingSeekMs >= 0L) return;
        if (!playFailed && current != null) setStatus("缓冲中…", true);
    }

    @Override
    public void onRetrying(int attempt) {
        setStatus(getString(R.string.retrying, attempt, PlayerController.MAX_RETRY), true);
    }

    @Override
    public void onFailed(String message) {
        handler.removeCallbacks(resetFailover);
        // 在播台失败：尚未提交的切换已作废，避免旧请求稍后又把别的频道切上来。
        pendingChannel = null;
        pendingLine = -1;
        if (tvodPlaying) {
            resetSeekOsd();
            tvodPlaying = false;
            tvodReady = false;
            toast("回看播放失败：" + message);
            setStatus("回看播放失败：" + message, false);
            return;
        }
        if (nasPlayingPath != null) {
            // 本地影片失败时明确提示，不假装能播，也不触发直播换线。
            toast(getString(R.string.vod_play_failed, message));
            setStatus(getString(R.string.vod_play_failed, message), false);
            return;
        }
        // 多线路频道：首轮错误直接换下一条线路，跳过 3 次空等重连；
        // 一圈线路都试过后，再用完整重连链兜底一次，最后才提示失败。
        if (current != null && current.hasMultipleLines() && !finalRetryUsed) {
            long now = SystemClock.elapsedRealtime();
            if (autoSwitchWindowStart == 0 || now - autoSwitchWindowStart > FAILOVER_WINDOW_MS) {
                autoSwitchWindowStart = now;
                autoSwitchCount = 0;
            }
            if (autoSwitchCount >= MAX_AUTO_SWITCHES) {
                // 源抖动过于频繁：停止自动换线，交给用户手动重试，避免无限循环。
                controller.setFastFailover(false);
                playFailed = true;
                setStatus(getString(R.string.play_failed, message), false);
                return;
            }
            if (lineFallbackStart < 0) lineFallbackStart = currentLine;
            int next = (currentLine + 1) % current.lineCount();
            if (next != lineFallbackStart) {
                autoSwitchCount++;
                playLine(next, true);
                return;
            }
            // 全部线路首轮都失败：回到该频道最稳的线路，做一次完整重连（3 次退避）。
            int start = preferredLineFor(current);
            lineFallbackStart = -1;
            finalRetryUsed = true;
            controller.setFastFailover(false);
            bypassGopOnce = true; // 最后一搏绕开 GOP 直连
            playLine(start, true);
            setStatus(getString(R.string.retrying_manual), true);
            return;
        }
        // 单源频道卡死/失败：先降级绕 GOP 直连一次（CCTV9 等单源无兜底的补位）。
        if (current != null && !finalRetryUsed
                && current.lineUrl(currentLine) != null
                && current.lineUrl(currentLine).contains(":8081/rtp/")) {
            finalRetryUsed = true;
            bypassGopOnce = true;
            setStatus("正在切换直连源…", true);
            playLine(currentLine, true);
            return;
        }
        playFailed = true;
        controller.setFastFailover(false);
        setStatus(getString(R.string.play_failed, message), false);
    }

    @Override
    public void onPendingFailed(String message) {
        // 待切台失败但旧台仍在正常播：不能走换线/重试，也不能置 playFailed，
        // 否则会出现"画面正常却提示播放失败、按 OK 反而重启旧台"。
        if (pendingChannel != null && (current == null || pendingChannel != current)) {
            Channel target = pendingChannel;
            // 待切失败自动换备用源：逐条试未试过的线路，全失败再绕 GOP 直连一次。
            for (int i = 1; i <= target.lineCount(); i++) {
                int next = (pendingLine + i) % target.lineCount();
                if (!pendingTried.contains(next)) {
                    pendingTried.add(next);
                    lineOrigin = ORIGIN_AUTO;
                    setStatus("正在切换备用源 " + (next + 1) + "/" + target.lineCount() + "…", true);
                    startPending(target, next, true);
                    return;
                }
            }
            String firstUrl = target.lineUrl(target.bestLineIndex());
            if (!pendingDirectTried && firstUrl != null
                    && firstUrl.contains(":8081/rtp/")) {
                pendingDirectTried = true;
                lineOrigin = ORIGIN_AUTO;
                bypassGopOnce = true;
                setStatus("正在切换直连源…", true);
                startPending(target, target.bestLineIndex(), true);
                return;
            }
            pendingChannel = null;
            pendingLine = -1;
            pendingTried.clear();
            playFailed = false;
            handler.removeCallbacks(resetFailover);
            setStatus(target.name + " 打开失败（" + message + "），已保持当前频道", false);
            handler.removeCallbacks(hideFailureHint);
            handler.postDelayed(hideFailureHint, 3000L);
            return;
        }
        // 同频道换线失败（或 NAS 影片失败）仍按在播台失败处理。
        pendingChannel = null;
        pendingLine = -1;
        onFailed(message);
    }

    // ---------------- 界面状态 ----------------

    /**
     * 视频输出层的亮度补偿：-20..+20。正数叠加半透明白（提亮），负数叠加半透明黑（压暗）。
     * 该 View 只在视频层之上、所有 UI 之下，因此状态条、分类列表不受影响。
     * 这是显示层的加法亮度补偿，不改动解码与色彩范围；范围本身由设置里的
     * 「色彩范围」项处理，两者可叠加使用。
     */
    private void applyBrightness(int value) {
        if (brightnessOverlay == null) return;
        int v = Math.max(-20, Math.min(20, value));
        if (v == 0) {
            brightnessOverlay.setVisibility(View.GONE);
            return;
        }
        brightnessOverlay.setVisibility(View.VISIBLE);
        // ±20 对应最多 20% 的叠加，避免明显冲淡对比度。
        int alpha = Math.round(255f * (Math.abs(v) / 20f) * 0.20f);
        brightnessOverlay.setBackgroundColor(v > 0
                ? Color.argb(alpha, 255, 255, 255)
                : Color.argb(alpha, 0, 0, 0));
    }

    private void setStatus(String text, boolean spinning) {
        statusText.setText(text);
        progress.setVisibility(spinning ? View.VISIBLE : View.GONE);
        status.setVisibility(text == null || text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void hideStatus() {
        status.setVisibility(View.GONE);
    }

    private void updateInfo(Channel channel) {
        infoNumber.setText(channel.displayNumber());
        infoName.setText(channel.name);
        String group = (channel.group == null || channel.group.isEmpty())
                ? getString(R.string.ungrouped) : channel.group;
        if (channel.hasMultipleLines()) {
            String label = channel.lineDisplayLabel(currentLine);
            if (label != null) group = group + " · " + label;
        }
        Source source = prefs.currentSource();
        String nowText = tvodPlaying && tvodProgram != null
                ? "回看 " + tvodProgram.start + "-" + tvodProgram.end + " "
                        + (tvodProgram.title == null ? "" : tvodProgram.title)
                : nowProgramText(channel);
        infoGroup.setText((source != null ? group + " · " + source.displayName() : group)
                + (nowText == null ? "" : " · " + nowText));
        infoClock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
        btnSource.setVisibility(channel.hasMultipleLines() ? View.VISIBLE : View.GONE);
    }

    private void showSwitchBanner(Channel channel) {
        bannerNumber.setText(channel.displayNumber());
        String name = channel.name;
        if (channel.hasMultipleLines()) {
            String label = channel.lineDisplayLabel(currentLine);
            if (label != null) name = name + " · " + label;
        }
        String nowText = nowProgramText(channel);
        bannerName.setText(nowText == null ? name : name + " · " + nowText);
        switchBanner.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideBanner);
        handler.postDelayed(hideBanner, 2600);
    }

    /** 左键循环切源的显式提示：横幅写出频道名、源序号和源名称。 */
    private void showSourceSwitchBanner(Channel channel, int line) {
        bannerNumber.setText(channel.displayNumber());
        String label = channel.lineDisplayLabel(line);
        bannerName.setText(getString(R.string.source_switch_banner,
                channel.name, line + 1, channel.lineCount(),
                label == null ? getString(R.string.action_source) : label));
        switchBanner.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideBanner);
        handler.postDelayed(hideBanner, 2600);
    }

    private void showInfoBar() {
        if (current == null) return;
        updateInfo(current);
        infoBar.setVisibility(View.VISIBLE);
        switchBanner.setVisibility(View.GONE);
        handler.removeCallbacks(hideInfo);
        handler.postDelayed(hideInfo, 6000);
    }

    // ---------------- 频道列表 ----------------

    private void showOverlay() {
        if (playlist == null || playlist.isEmpty()) {
            openSettings();
            return;
        }
        overlay.setVisibility(View.VISIBLE);
        infoBar.setVisibility(View.GONE);
        switchBanner.setVisibility(View.GONE);
        // 上次停留在点播栏目时，重新打开列表先回到直播频道，避免两种状态叠加。
        if (vodMode) showLivePanel();
        else {
            refreshGroups();
            refreshChannelList();
            focusCurrentChannel();
        }
    }

    private void hideOverlay() {
        hideCatchup();
        overlay.setVisibility(View.GONE);
        channelList.clearFocus();
        groupList.clearFocus();
    }

    /** 切到 NAS 媒体库。播放器保持运行，直播节目继续在背景播放。 */
    private void showVodPanel() {
        if (vodMode) return;
        vodMode = true;
        groupPanel.setVisibility(View.GONE);
        channelList.setVisibility(View.GONE);
        vodPanel.setVisibility(View.VISIBLE);
        listTitle.setText(getString(R.string.vod_section_title));
        // 焦点不能落在已隐藏的频道网格上，标题栏下移指向点播网格。
        btnSettings.setNextFocusDownId(R.id.vod_list);
        btnVod.setNextFocusDownId(R.id.vod_list);
        loadNasConfig();
        focusFirstVodItem();
    }

    /** 从 NAS 栏目回到直播频道列表（返回键或「返回直播频道列表」按钮）。 */
    private void showLivePanel() {
        if (!vodMode) return;
        vodMode = false;
        closeNasBrowser(); // 离开 NAS 栏目即释放会话，下次进入按当前配置重建/复用
        vodPanel.setVisibility(View.GONE);
        groupPanel.setVisibility(View.VISIBLE);
        channelList.setVisibility(View.VISIBLE);
        btnSettings.setNextFocusDownId(R.id.channel_list);
        btnVod.setNextFocusDownId(R.id.channel_list);
        refreshGroups();
        refreshChannelList();
        focusCurrentChannel();
    }

    // ---------------- NAS 媒体库 ----------------

    /** 每次进入栏目都重新读配置；配置没变就复用已有会话，变了才关掉旧的重建。 */
    private void loadNasConfig() {
        SmbConfig loaded = SmbConfig.load(this);
        smbConfig = loaded;
        nasPath = "";
        nasStack.clear();
        if (nasBrowser != null && !sameSmbConfig(nasBrowserConfig, loaded)) closeNasBrowser();
        controller.setSmbConfig(loaded);
        if (!loaded.isComplete()) {
            closeNasBrowser();
            vodAdapter.setBrowser(null);
            vodAdapter.setData(null);
            vodStatus.setText(getString(R.string.vod_not_configured));
            listCount.setText(getString(R.string.vod_item_count, 0));
            return;
        }
        if (nasBrowser == null) {
            try {
                nasBrowser = new SmbNasBrowser(loaded);
                nasBrowserConfig = loaded;
            } catch (Exception e) {
                vodAdapter.setBrowser(null);
                vodAdapter.setData(null);
                vodStatus.setText(getString(R.string.vod_smb_failed, friendlyNasError(e)));
                return;
            }
        }
        vodAdapter.setBrowser(nasBrowser);
        vodAdapter.setData(null);
        vodStatus.setText(getString(R.string.vod_status_prefix) + loaded.displayPath());
        browseNas("");
    }

    /** 关闭 NAS 会话，避免每次进栏目/每次播放都在 NAS 端堆积连接。 */
    private void closeNasBrowser() {
        if (nasBrowser == null) return;
        try {
            nasBrowser.close();
        } catch (Exception ignored) {
        }
        nasBrowser = null;
        nasBrowserConfig = null;
        if (vodAdapter != null) vodAdapter.setBrowser(null);
    }

    private static boolean sameSmbConfig(SmbConfig a, SmbConfig b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.host.equals(b.host) && a.share.equals(b.share) && a.path.equals(b.path)
                && a.user.equals(b.user) && a.pass.equals(b.pass) && a.domain.equals(b.domain);
    }

    /** 进入子目录：把当前目录压栈，读新目录内容。 */
    private void browseNas(String path) {
        final SmbNasBrowser browser = nasBrowser;
        if (browser == null) return;
        String target = SmbConfig.normalizePath(path);
        vodStatus.setText(getString(R.string.vod_loading));
        new Thread(() -> {
            try {
                final List<NasEntry> entries = browser.list(target);
                runOnUiThread(() -> {
                    nasPath = target;
                    vodAdapter.setData(entries);
                    vodAdapter.setResumeLookup(e -> prefs.getNasPosition(nasKey(e)));
                    listCount.setText(getString(R.string.vod_item_count, entries.size()));
                    vodStatus.setText(getString(R.string.vod_status_prefix)
                            + smbConfig.displayPath() + "/" + target);
                    vodBack.setText(nasStack.isEmpty()
                            ? R.string.vod_back_hint : R.string.vod_back_parent);
                    if (entries.isEmpty()) toast(getString(R.string.vod_empty_dir));
                    focusFirstVodItem();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    vodStatus.setText(getString(R.string.vod_smb_failed, friendlyNasError(e)));
                    focusFirstVodItem();
                });
            }
        }, "nas-browse").start();
    }

    private void navigateUp() {
        String parent = nasStack.pop();
        browseNas(parent);
    }

    private void onNasEntryClick(NasEntry entry) {
        if (entry == null) return;
        if (entry.isDir()) {
            nasStack.push(nasPath);
            browseNas(entry.path);
            return;
        }
        showNasDetail(entry);
    }

    /** 影片详情：明确显示来源、大小、续播位置，再决定是否播放。 */
    private void showNasDetail(NasEntry entry) {
        if (nasBrowser == null || smbConfig == null) {
            toast(getString(R.string.vod_not_configured));
            return;
        }
        long resume = prefs.getNasPosition(nasKey(entry));
        String source = entry.type == NasEntry.TYPE_STRM
                ? "STRM · " + smbConfig.toFileUrl(entry.path)
                : smbConfig.toFileUrl(entry.path);
        String size = entry.sizeBytes > 0L
                ? String.format(Locale.getDefault(), "%.2f GB",
                        entry.sizeBytes / (1024.0 * 1024.0 * 1024.0))
                : getString(R.string.vod_unknown_size);
        String resumeText = resume > 0L
                ? getString(R.string.vod_resume_at, (int) (resume / 60000L),
                        (int) ((resume / 1000L) % 60L))
                : getString(R.string.vod_no_resume);
        String detail = getString(R.string.vod_detail, entry.title, source, size, resumeText);

        new AlertDialog.Builder(this)
                .setTitle(R.string.vod_play_title)
                .setMessage(detail)
                .setPositiveButton(R.string.vod_play, (d, w) -> playNasEntry(entry, false))
                .setNeutralButton(R.string.vod_play_from_start, (d, w) -> playNasEntry(entry, true))
                .setNegativeButton(R.string.vod_cancel, null)
                .show();
    }

    /** 发起播放：STRM 先解析 URL；视频文件用 smb:// 交给 SmbDataSource。 */
    private void playNasEntry(NasEntry entry, boolean fromStart) {
        String key = nasKey(entry);
        long start = fromStart ? 0L : prefs.getNasPosition(key);
        final SmbNasBrowser browser = nasBrowser;
        if (browser == null) {
            toast(getString(R.string.vod_not_configured));
            return;
        }
        if (entry.type == NasEntry.TYPE_STRM) {
            new Thread(() -> {
                try {
                    String text = browser.readText(entry.path);
                    String url = StrmParser.parseUrl(text);
                    if (url == null) {
                        runOnUiThread(() -> toast(getString(R.string.vod_strm_empty)));
                        return;
                    }
                    runOnUiThread(() -> startNasPlayback(entry, url, start));
                } catch (Exception e) {
                    runOnUiThread(() -> toast(getString(R.string.vod_strm_failed,
                            friendlyNasError(e))));
                }
            }, "nas-strm").start();
            return;
        }
        startNasPlayback(entry, smbConfig.toFileUrl(entry.path), start);
    }

    private void startNasPlayback(NasEntry entry, String url, long start) {
        saveCurrentNasProgress();
        // 直播频道的待切状态作废： NAS 首帧提交后不应把尚未上屏的频道提升为 current。
        pendingChannel = null;
        pendingLine = -1;
        nasPlayingPath = nasKey(entry);
        setStatus(getString(R.string.loading_channel, entry.title), true);
        try {
            controller.play(url, start);
            handler.removeCallbacks(saveNasProgress);
            handler.post(saveNasProgress);
            hideOverlay();
        } catch (Exception e) {
            nasPlayingPath = null;
            toast(getString(R.string.vod_play_failed, friendlyNasError(e)));
        }
    }

    /** 保存当前 NAS 影片的播放进度；播放结束或切换时自动清掉记录。 */
    private void saveCurrentNasProgress() {
        if (nasPlayingPath == null) return;
        long position = controller.currentPosition();
        long duration = controller.duration();
        // 播完（>95%）或时长未知且位置为 0 时清除记录。
        if (duration > 0L && position >= duration * 95L / 100L) position = 0L;
        prefs.setNasPosition(nasPlayingPath, position);
    }

    private void stopNasPlayback() {
        handler.removeCallbacks(saveNasProgress);
        if (nasPlayingPath == null) return;
        // 先写进度再停播，避免退出时来不及保存。
        prefs.setNasPosition(nasPlayingPath, controller.currentPosition());
        nasPlayingPath = null;
    }

    private String nasKey(NasEntry entry) {
        return smbConfig == null || entry == null
                ? "" : smbConfig.displayPath() + "/" + entry.path;
    }

    private static String friendlyNasError(Throwable e) {
        if (e == null) return "未知错误";
        String message = e.getMessage();
        if (message == null || message.isEmpty()) return e.getClass().getSimpleName();
        return message.length() > 160 ? message.substring(0, 160) : message;
    }

    private void focusFirstVodItem() {
        vodList.post(() -> {
            RecyclerView.ViewHolder holder = vodList.findViewHolderForAdapterPosition(0);
            if (holder != null) holder.itemView.requestFocus();
            else vodBack.requestFocus();
        });
    }

    private void focusCurrentChannel() {
        int position = current == null ? 0 : channelAdapter.positionOf(current.number);
        if (position == RecyclerView.NO_POSITION) position = 0;
        final int target = position;
        channelList.post(() -> {
            RecyclerView.LayoutManager manager = channelList.getLayoutManager();
            if (manager instanceof GridLayoutManager) {
                ((GridLayoutManager) manager).scrollToPositionWithOffset(target, 0);
            }
            channelList.post(() -> {
                RecyclerView.ViewHolder holder = channelList.findViewHolderForAdapterPosition(target);
                if (holder != null) holder.itemView.requestFocus();
                else channelList.requestFocus();
            });
        });
    }

    private void refreshGroups() {
        if (playlist == null) return;
        List<GroupAdapter.Entry> entries = new ArrayList<>();
        entries.add(new GroupAdapter.Entry(null, getString(R.string.all_channels), playlist.size()));
        entries.add(new GroupAdapter.Entry(GROUP_FAVORITES, getString(R.string.favorites), favorites().size()));
        for (String group : playlist.groups) {
            entries.add(new GroupAdapter.Entry(group, "未分组".equals(group) ? "本地" : group, playlist.byGroup(group).size()));
        }
        if (playlist.hasUngrouped) {
            entries.add(new GroupAdapter.Entry(GROUP_UNGROUPED, "本地", ungrouped().size()));
        }
        groupAdapter.setData(entries, selectedGroup);
    }

    private void refreshChannelList() {
        if (playlist == null) return;
        List<Channel> channels = channelsForGroup(selectedGroup);
        channelAdapter.setData(channels, current == null ? -1 : current.number, prefs.getFavorites());
        groupAdapter.setSelected(selectedGroup);
        // 点播面板占用标题/计数时，源刷新回调也不要覆盖栏目状态；
        // 切回直播时 showLivePanel() 会再刷新一次并恢复正常标题。
        if (vodMode) return;

        String title;
        if (selectedGroup == null) title = getString(R.string.all_channels);
        else if (GROUP_FAVORITES.equals(selectedGroup)) title = getString(R.string.favorites);
        else if (GROUP_UNGROUPED.equals(selectedGroup)) title = "本地";
        else title = selectedGroup;
        listTitle.setText(title);
        listCount.setText(getString(R.string.channel_count, channels.size()));
        if (emptyHint != null) {
            if (channels.isEmpty()) {
                emptyHint.setText(GROUP_FAVORITES.equals(selectedGroup)
                        ? "暂无收藏\n在频道卡片上长按 OK 即可加入收藏"
                        : "该分类暂无频道");
                emptyHint.setVisibility(View.VISIBLE);
            } else {
                emptyHint.setVisibility(View.GONE);
            }
        }
    }

    private List<Channel> channelsForGroup(String group) {
        if (playlist == null) return new ArrayList<>();
        if (group == null) return playlist.channels;
        if (GROUP_FAVORITES.equals(group)) return favorites();
        if (GROUP_UNGROUPED.equals(group)) return ungrouped();
        return playlist.byGroup(group);
    }

    private List<Channel> favorites() {
        List<Channel> out = new ArrayList<>();
        if (playlist == null) return out;
        Set<String> keys = prefs.getFavorites();
        for (Channel c : playlist.channels) if (keys.contains(c.key())) out.add(c);
        return out;
    }

    private List<Channel> ungrouped() {
        List<Channel> out = new ArrayList<>();
        if (playlist == null) return out;
        for (Channel c : playlist.channels) {
            if (c.group == null || c.group.isEmpty()) out.add(c);
        }
        return out;
    }

    // ---------------- 回调 ----------------

    @Override
    public void onClick(Channel channel) {
        // 确认键进入频道：默认播放当前直播节目；有回看时同时展开面板，
        // 焦点在直播行，上翻选回看、下翻回直播。无回看直接播直播关列表。
        if (tvodFor(channel) != null) {
            if (tvodPlaying || current == null || !channel.key().equals(current.key())) {
                currentLine = tvodPlaying ? channel.bestLineIndex() : preferredLineFor(channel);
                lineOrigin = ORIGIN_USER;
                boolean wasTvod = tvodPlaying;
                tvodPlaying = false;
                tvodProgram = null;
                play(channel, false, wasTvod);
            }
            showCatchup(channel);
            return;
        }
        // 无回看但多源：确认先出源选择（选源后播放并关列表，取消回列表）；
        // 单源直接进。回看频道已在回看面板内提供选源行，不走这里。
        if (channel.hasMultipleLines()) {
            showLinePicker(channel);
            return;
        }
        currentLine = preferredLineFor(channel);
        lineOrigin = ORIGIN_USER;
        boolean wasTvod2 = tvodPlaying;
        tvodPlaying = false;
        tvodProgram = null;
        play(channel, false, wasTvod2);
        hideOverlay();
    }

    /** 多线路频道：弹出源列表供选择（标题为频道名），记住用户选的清晰度。 */
    private void showLinePicker(Channel channel) {
        int playing = current != null && channel.key().equals(current.key())
                && committedLine >= 0 ? committedLine : -1;
        CharSequence[] labels = new CharSequence[channel.lineCount()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = (i == playing ? "● 当前源 · " : "○ ") + channel.lineDisplayLabel(i);
        }
        // 未在播该频道时默认选中记忆/最清晰源，确认键直接播该源，也可上下改选。
        int checked = playing >= 0 ? playing : preferredLineFor(channel);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(channel.name + " · 选择源")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    if (which == playing && !tvodPlaying) { hideOverlay(); return; }
                    currentLine = which;
                    lineOrigin = ORIGIN_USER;
                    ChannelQuality quality = channel.lineQuality(which);
                    if (quality != ChannelQuality.UNKNOWN) prefs.setPreferredQuality(quality);
                    boolean wasTvod = tvodPlaying;
                    tvodPlaying = false;
                    tvodProgram = null;
                    play(channel, true, wasTvod);
                    hideOverlay();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
        if (dialog.getListView() != null) {
            dialog.getListView().setSelection(checked);
            dialog.getListView().requestFocus();
        }
    }

    @Override
    public void onLongClick(Channel channel) {
        boolean added = prefs.toggleFavorite(channel.key());
        toast(added ? getString(R.string.favorite_add) : getString(R.string.favorite_remove));
        refreshGroups();
        refreshChannelList();
    }

    @Override
    public void onGroupClick(GroupAdapter.Entry entry) {
        selectedGroup = entry.key;
        refreshChannelList();
        channelList.post(() -> {
            RecyclerView.ViewHolder holder = channelList.findViewHolderForAdapterPosition(0);
            if (holder != null) holder.itemView.requestFocus();
            else if (emptyHint != null && emptyHint.getVisibility() == View.VISIBLE)
                emptyHint.requestFocus();
            else channelList.requestFocus();
        });
    }

    // ---------------- 按键 ----------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        boolean centerKey = keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
        // 列表态长按 OK = 收藏：遥控器长按只发 repeat DOWN + 一次 UP，
        // 必须自己识别并吞掉 UP，否则会被当成普通 OK 点选频道。
        if (centerKey && overlay.getVisibility() == View.VISIBLE
                && catchupPanel.getVisibility() != View.VISIBLE) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    centerDownAt = SystemClock.elapsedRealtime();
                    centerLongHandled = false;
                } else if (!centerLongHandled
                        && SystemClock.elapsedRealtime() - centerDownAt > 600
                        && channelAdapter.focusedChannel() != null) {
                    centerLongHandled = true;
                    onLongClick(channelAdapter.focusedChannel());
                    return true;
                } else if (centerLongHandled) {
                    return true;
                }
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                if (centerLongHandled) {
                    centerLongHandled = false;
                    return true;
                }
                // 有些遥控器/蓝牙键盘长按不发 repeat DOWN，只有一对 DOWN/UP：
                // 按住时长判定长按并吞掉 UP，否则会被当普通 OK 打开回看面板，
                // 收藏永远加不上（2026-12-09 电视回归实测）。
                if (centerDownAt > 0
                        && SystemClock.elapsedRealtime() - centerDownAt > 600
                        && channelAdapter.focusedChannel() != null) {
                    centerDownAt = 0;
                    onLongClick(channelAdapter.focusedChannel());
                    return true;
                }
                centerDownAt = 0;
            }
        }
        // 长按上下/频道键连续换台：repeat 也算一次（以待切频道累加，不丢键）。
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() > 0
                && overlay.getVisibility() != View.VISIBLE) {
            // 回看长按左右键连续快退/快进（每 repeat 30 秒累加）。
            if (tvodPlaying && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                seekTvod(-1);
                return true;
            }
            if (tvodPlaying && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                seekTvod(1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP
                    || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN
                    || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                switchChannel(-1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    || keyCode == KeyEvent.KEYCODE_CHANNEL_UP
                    || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                switchChannel(1);
                return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            int code = event.getKeyCode();
            boolean overlayShown = overlay.getVisibility() == View.VISIBLE;

            // 回看面板打开时左右键不许把焦点漏到下面的频道网格/分类栏
            // （面板还开着、焦点却在底下，确认键行为随之错乱，回归实测）。
            // 上下翻节目、确认播放、返回关闭，左右无动作。
            if (catchupPanel.getVisibility() == View.VISIBLE
                    && (code == KeyEvent.KEYCODE_DPAD_LEFT
                    || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                return true;
            }

            if (code == KeyEvent.KEYCODE_BACK) {
                if (catchupPanel.getVisibility() == View.VISIBLE) {
                    hideCatchup();
                    focusCurrentChannel();
                    return true;
                }
                if (overlayShown) {
                    // NAS 栏目内先逐级返回目录，回到根目录后再返回直播列表。
                    if (vodMode) {
                        if (!nasStack.isEmpty()) navigateUp();
                        else showLivePanel();
                    } else hideOverlay();
                    return true;
                }
                if (infoBar.getVisibility() == View.VISIBLE) {
                    infoBar.setVisibility(View.GONE);
                    return true;
                }
                if (tvodPlaying && current != null) {
                    // 回看全屏 Back：回直播（默认源），不是退出应用。
                    tvodPlaying = false;
                    tvodProgram = null;
                    currentLine = current.bestLineIndex();
                    lineOrigin = ORIGIN_USER;
                    play(current, true, true);
                    return true;
                }
                long now = System.currentTimeMillis();
                if (now - lastBackTime < 2000) {
                    finish();
                } else {
                    lastBackTime = now;
                    toast(getString(R.string.press_again_exit));
                }
                return true;
            }

            if (code == KeyEvent.KEYCODE_MENU) {
                openSettings();
                return true;
            }

            switch (code) {
                case KeyEvent.KEYCODE_CHANNEL_UP:
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    if (!overlayShown) {
                        switchChannel(1);
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_CHANNEL_DOWN:
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    if (!overlayShown) {
                        switchChannel(-1);
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (!overlayShown) {
                        switchChannel(-1);
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (!overlayShown) {
                        switchChannel(1);
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (!overlayShown) {
                        if (tvodPlaying && !playFailed) {
                            toggleTvodPause();
                        } else if (playFailed) {
                            playFailed = false;
                            if (current != null && current.hasMultipleLines()) {
                                // 失败态按 OK：先换下一条线路，比反复重试同一条死链有效。
                                playLine((currentLine + 1) % current.lineCount(), false);
                            } else {
                                controller.retry();
                                setStatus(getString(R.string.retrying_manual), true);
                            }
                        } else {
                            showOverlay();
                        }
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    // 回看全屏右键=快进 30 秒；直播右键行为不变（打开频道列表）。
                    if (!overlayShown && tvodPlaying) {
                        seekTvod(1);
                        return true;
                    }
                    // 播放态右键同样可打开频道列表：失败态 OK 用于重试时，列表入口仍可用。
                    if (!overlayShown) {
                        showOverlay();
                        return true;
                    }
                    // 列表态右键：正常向右移动频道选择，不劫持进回看；
                    // 回看由确认键进入频道后上翻选择。
                    break;
                case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                    if (!overlayShown && tvodPlaying) {
                        seekTvod(1);
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_MEDIA_REWIND:
                    if (!overlayShown && tvodPlaying) {
                        seekTvod(-1);
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    if (!overlayShown && tvodPlaying) {
                        toggleTvodPause();
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    // 回看全屏左键=快退 30 秒；直播左键行为不变（循环切源）。
                    if (!overlayShown && tvodPlaying) {
                        seekTvod(-1);
                        return true;
                    }
                    // 播放态左键：多线路频道切换到下一条线路；单线路不做任何事。
                    if (!overlayShown) {
                        if (current != null && current.hasMultipleLines()) {
                            int next = (currentLine + 1) % current.lineCount();
                            playLine(next, false);
                        }
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_INFO:
                    showInfoBar();
                    return true;
                default:
                    break;
            }

            // 0 键选源仅限尚未输入数字时；已输入数字（如先按 1 再按 0 跳 010）
            // 时 0 必须是频道号的一部分，否则含 0 的频道号永远跳不过去。
            if (!overlayShown && code == KeyEvent.KEYCODE_0 && digits.length() == 0
                    && current != null && current.hasMultipleLines()) {
                showLinePicker(current);
                return true;
            }

            if (!overlayShown && code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
                onDigit(code - KeyEvent.KEYCODE_0);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void onDigit(int digit) {
        if (playlist == null || playlist.isEmpty()) return;
        digits.append(digit);
        if (digits.length() > 3) digits.deleteCharAt(0);
        numberInput.setText(digits.toString());
        numberInput.setVisibility(View.VISIBLE);
        handler.removeCallbacks(commitDigits);
        handler.postDelayed(commitDigits, 1200);
    }

    // ---------------- 生命周期 ----------------

    private void openSettings() {
        // SettingsActivity 使用半透明主题：下面的 MainActivity 只会 pause、不会 stop，
        // 因此播放器不会在这里被停掉，节目继续播放且能透过设置层看到。
        startActivity(new Intent(this, SettingsActivity.class));
    }

    @Override
    protected void onStart() {
        super.onStart();
        // M2：恢复播放只走 onResume() 一条路径。原来这里先 play() 发起切台，
        // 紧接着 onResume() 的 resume()/cancelPending() 会把它取消，白白准备一次。
    }

    @Override
    protected void onStop() {
        saveCurrentNasProgress();
        super.onStop();
        // 半透明设置页在前台时（少数 ROM 也会回调 onStop）不要停播放；
        // 按 HOME 整体退到后台时 SettingsActivity 也不可见，仍照常停播省流量。
        resetSeekOsd();
        if (!isFinishing() && !SettingsActivity.isVisible()) controller.stop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        Source source = prefs.currentSource();
        if (source == null) {
            if (!loadingPlaylist) {
                emptyPanel.setVisibility(View.VISIBLE);
                emptyAction.requestFocus();
            }
            return;
        }
        String url = source.url;
        boolean sourceChanged = loadedSourceUrl != null && !url.equals(loadedSourceUrl);
        if (prefs.needRefresh() || sourceChanged) {
            prefs.setNeedRefresh(false);
            loadPlaylist(true);
        } else if (!loadingPlaylist && playlist != null) {
            refreshGroups();
            refreshChannelList();
            // onStop() 会 stop() 播放器；从后台返回时恢复播放，避免停在黑屏。
            // NAS 影片在后台被停掉后不自动恢复直播频道，避免两种内容串台。
            if (controller.isIdle() && current != null && nasPlayingPath == null) {
                playFailed = false;
                setStatus(getString(R.string.loading_channel, current.name), true);
                controller.resume();
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_GROUP, selectedGroup);
    }

    @Override
    protected void onDestroy() {
        closeNasBrowser();
        stopNasPlayback();
        handler.removeCallbacksAndMessages(null);
        if (prefs != null && prefsListener != null) {
            prefs.unregisterChangeListener(prefsListener);
        }
        prewarmExec.shutdownNow();
        if (controller != null) controller.release();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
