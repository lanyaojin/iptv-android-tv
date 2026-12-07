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
import com.ying.iptv.nas.NasEntry;
import com.ying.iptv.nas.SmbConfig;
import com.ying.iptv.nas.SmbNasBrowser;
import com.ying.iptv.nas.StrmParser;
import com.ying.iptv.player.PlayerController;
import com.ying.iptv.player.SeamlessSwitchController;
import com.ying.iptv.ui.ChannelAdapter;
import com.ying.iptv.ui.GroupAdapter;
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

        emptyAction.setOnClickListener(v -> openSettings());
        btnSettings.setOnClickListener(v -> openSettings());
        btnVod.setOnClickListener(v -> showVodPanel());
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
        vodAdapter = new VodAdapter(this::onNasEntryClick);
        vodAdapter.setResumeLookup(entry -> prefs.getNasPosition(nasKey(entry)));
        GridLayoutManager vodGrid = new GridLayoutManager(this, 4);
        vodList.setLayoutManager(vodGrid);
        vodList.setAdapter(vodAdapter);
        vodList.setItemAnimator(null);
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
        loadedSourceUrl = source.url;
        emptyPanel.setVisibility(View.GONE);
        setStatus(getString(R.string.loading), true);

        PlaylistRepository.load(this, source.url, force, new PlaylistRepository.Callback() {
            @Override
            public void onLoading(boolean fromNetwork) {
                setStatus(getString(R.string.loading), true);
            }

            @Override
            public void onSuccess(Playlist result, boolean fromCache) {
                loadingPlaylist = false;
                playlist = result;
                hideStatus();
                refreshGroups();
                refreshChannelList();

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
        if (channel == null) return;
        // M1：current 只代表实际在播频道。切台先记到 pending，首帧提交成功（onReady）
        // 后才提升为 current；失败/超时时旧台继续播，重试/换线也不会打到错误对象上。
        pendingChannel = channel;
        if (currentLine < 0 || currentLine >= channel.lineCount()) currentLine = channel.bestLineIndex();
        pendingLine = currentLine;
        resetFailoverState();
        // 多线路频道：首轮失败直接换线；一圈试完后由 onFailed 关掉此标志做完整重试。
        controller.setFastFailover(channel.hasMultipleLines());
        String url = channel.lineUrl(currentLine);
        controller.play(url);
        // updateInfo / 列表选中 / lastUrl 都推迟到提交时执行，避免失败切换污染状态。
        setStatus(getString(R.string.loading_channel, channel.name), true);
        if (showBanner && overlay.getVisibility() != View.VISIBLE) showSwitchBanner(channel);
    }

    /** 切换到当前频道的指定线路。automatic=true 为故障自动换线，不弹换台横幅。 */
    private void playLine(int line, boolean automatic) {
        if (current == null) return;
        if (line < 0 || line >= current.lineCount()) return;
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
        String url = current.lineUrl(line);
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

    /** 先按全局记忆的清晰度选档，再在同档线路里恢复该频道上次稳定源。 */
    private int preferredLineFor(Channel channel) {
        int selected = channel.lineForQuality(prefs.getPreferredQuality());
        ChannelQuality selectedQuality = channel.lineQuality(selected);
        Integer session = stableLines.get(channel.key());
        if (session != null && session >= 0 && session < channel.lineCount()
                && channel.lineQuality(session) == selectedQuality) {
            return session;
        }
        int saved = prefs.getPreferredLine(channel.key());
        if (saved >= 0 && saved < channel.lineCount()
                && channel.lineQuality(saved) == selectedQuality) {
            return saved;
        }
        return selected;
    }

    private void switchChannel(int delta) {
        if (playlist == null || playlist.isEmpty()) return;
        int index = current == null ? -1 : playlist.channels.indexOf(current);
        if (index < 0) index = 0;
        int next = (index + delta + playlist.size()) % playlist.size();
        Channel nextChannel = playlist.channels.get(next);
        // 记住每个频道上次稳定播放的线路，避免每次换台都回到可能较差的首条线路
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
            pendingChannel = null;
            pendingLine = -1;
            prefs.setLastUrl(current.lineUrl(currentLine));
            updateInfo(current);
            channelAdapter.setSelected(current.number);
        }
        handler.removeCallbacks(hideFailureHint);
        playFailed = false;
        lineFallbackStart = -1;
        // NAS 影片不走直播换线记忆；只清状态，进度由定时器记录。
        if (nasPlayingPath == null && current != null) {
            // 记住该频道这次稳定播放的线路，下次换回它时直接使用。
            stableLines.put(current.key(), currentLine);
            prefs.setPreferredLine(current.key(), currentLine);
        }
        // 只有稳定播放一段时间才复位换线额度；抖动源短暂 READY 不重置，
        // 否则会形成「就绪 → 断流 → 换线」的无限循环。
        handler.removeCallbacks(resetFailover);
        handler.postDelayed(resetFailover, STABLE_RESET_MS);
        hideStatus();
    }

    @Override
    public void onBuffering() {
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
            playLine(start, true);
            setStatus(getString(R.string.retrying_manual), true);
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
        if (current != null && pendingChannel != null && pendingChannel != current) {
            pendingChannel = null;
            pendingLine = -1;
            playFailed = false;
            handler.removeCallbacks(resetFailover);
            setStatus(message, false);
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
        infoGroup.setText(source != null ? group + " · " + source.displayName() : group);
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
        bannerName.setText(name);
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
            entries.add(new GroupAdapter.Entry(group, group, playlist.byGroup(group).size()));
        }
        if (playlist.hasUngrouped) {
            entries.add(new GroupAdapter.Entry(GROUP_UNGROUPED, getString(R.string.ungrouped), ungrouped().size()));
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
        else if (GROUP_UNGROUPED.equals(selectedGroup)) title = getString(R.string.ungrouped);
        else title = selectedGroup;
        listTitle.setText(title);
        listCount.setText(getString(R.string.channel_count, channels.size()));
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
        if (channel.hasMultipleLines()) {
            showLinePicker(channel);
            return;
        }
        currentLine = 0;
        play(channel, false);
        hideOverlay();
    }

    /** 多线路频道：弹出源列表供选择（标题为频道名），记住用户选的清晰度。 */
    private void showLinePicker(Channel channel) {
        CharSequence[] labels = new CharSequence[channel.lineCount()];
        for (int i = 0; i < labels.length; i++) labels[i] = channel.lineDisplayLabel(i);
        new AlertDialog.Builder(this)
                .setTitle(channel.name + " · 选择源")
                .setItems(labels, (dialog, which) -> {
                    currentLine = which;
                    ChannelQuality quality = channel.lineQuality(which);
                    if (quality != ChannelQuality.UNKNOWN) prefs.setPreferredQuality(quality);
                    play(channel, false);
                    hideOverlay();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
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
            else channelList.requestFocus();
        });
    }

    // ---------------- 按键 ----------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            int code = event.getKeyCode();
            boolean overlayShown = overlay.getVisibility() == View.VISIBLE;

            if (code == KeyEvent.KEYCODE_BACK) {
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
                        if (playFailed) {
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
                    // 播放态右键同样可打开频道列表：失败态 OK 用于重试时，列表入口仍可用。
                    if (!overlayShown) {
                        showOverlay();
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_LEFT:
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

            if (!overlayShown && code == KeyEvent.KEYCODE_0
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
