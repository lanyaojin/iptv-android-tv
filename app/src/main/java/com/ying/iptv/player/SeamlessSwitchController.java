package com.ying.iptv.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;

import com.ying.iptv.nas.SmbConfig;

/**
 * 双播放器无缝切台（1.1.1）。
 *
 * <p>按键后旧台继续音画播放；新台在另一张叠放的 PlayerView 上静音、暂停地准备，
 * 等 onRenderedFirstFrame 真正上屏后，才把新视图切到前台并同时放开音频。
 * 因此用户看到的是「旧台播着 → 约半秒后新台直接接上」，没有黑屏、没有旧画面配新声音。
 *
 * <p>不预加载用户未选择的频道：两个槽位只承载「在播」和「本次已选中的待切台」。
 */
public final class SeamlessSwitchController {

    private static final String TAG = "SwitchTiming";
    /** 新台迟迟不出首帧时放弃本次切换；旧台保持播放，不把用户卡在半途。 */
    private static final long SWITCH_TIMEOUT_MS = 12000L;
    /** 异地源：首帧后攒约 2.5 秒缓冲再提交。央视频 HLS 直播窗缓冲水位常在 0.2-1.4 秒、
     * 8 秒门槛实测达不到，每次切台白等满 12 秒；2.5 秒/最多等 5 秒兼顾不卡与速度。 */
    private static final long REMOTE_BUFFER_GATE_MS = 2500L;
    private static final long REMOTE_GATE_MAX_WAIT_MS = 5000L;
    private static final long REMOTE_SWITCH_TIMEOUT_MS = 30000L;
    private boolean remoteMode;
    private long firstFrameAt;

    private final PlayerController[] slots = new PlayerController[2];
    private final PlayerView[] views = new PlayerView[2];
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SwitchState state = new SwitchState(0);
    /** 本次切换的超时回调，捕获发起时的 generation；迟到的旧超时不能取消新切换。 */
    private Runnable switchTimeout;

    private PlayerController.Listener listener;
    private boolean started;
    private long switchRequestedAt;
    private long pendingPreparedAt;
    private String pendingUrl;

    public SeamlessSwitchController(Context context, PlayerView front, PlayerView back) {
        views[0] = front;
        views[1] = back;
        for (int i = 0; i < 2; i++) {
            slots[i] = new PlayerController(context, views[i]);
            slots[i].setFrameListener(new SlotFrameListener(i));
            slots[i].setListener(new SlotCallbacks(i));
        }
        views[1].setVisibility(View.INVISIBLE);
    }

    public void setListener(PlayerController.Listener listener) {
        this.listener = listener;
    }

    public void setSmbConfig(SmbConfig config) {
        for (PlayerController slot : slots) slot.setSmbConfig(config);
    }

    public void setFastFailover(boolean enabled) {
        for (PlayerController slot : slots) slot.setFastFailover(enabled);
    }

    public void setAudioGain(float gain) {
        for (PlayerController slot : slots) slot.setAudioGain(gain);
    }

    public float getAudioGain() {
        return slots[state.activeSlot()].getAudioGain();
    }

    /** 异地源策略开关：只影响缓冲门与切换超时，本地源保持小缓冲快切台。 */
    public void setRemoteMode(boolean remote) {
        remoteMode = remote;
    }

    public void setAspectMode(int mode) {
        for (PlayerController slot : slots) slot.setAspectMode(mode);
    }

    /** 设置页改色彩范围时：在播槽位立即重建源，待切槽位只记录，等下次建源时生效。 */
    public void setColorRangeMode(int mode) {
        for (int i = 0; i < 2; i++) {
            slots[i].setColorRangeMode(mode, i == state.activeSlot());
        }
    }

    public ExoPlayer player() {
        return slots[state.activeSlot()].player();
    }

    public boolean isPlaying() {
        return slots[state.activeSlot()].isPlaying();
    }

    /** 切换进行中不是空闲：避免 onResume 的恢复路径 cancelPending() 打断刚发起的切台。 */
    public boolean isIdle() {
        return !state.isSwitching() && slots[state.activeSlot()].isIdle();
    }

    public long currentPosition() {
        return slots[state.activeSlot()].currentPosition();
    }

    public long duration() {
        return slots[state.activeSlot()].duration();
    }

    public void play(String address) {
        play(address, 0L);
    }

    public void play(String address, long startPositionMs) {
        if (!started) {
            // 首次开播没有旧画面可保留：直接前台起播，不走等待流程。
            started = true;
            switchRequestedAt = SystemClock.elapsedRealtime();
            views[state.activeSlot()].setVisibility(View.VISIBLE);
            slots[state.activeSlot()].play(address, startPositionMs);
            Log.d(TAG, "first play: " + address);
            return;
        }
        int stale = state.request();
        if (stale >= 0) stopSlot(stale);
        if (switchTimeout != null) handler.removeCallbacks(switchTimeout);

        int pending = state.pendingSlot();
        firstFrameAt = 0L;
        switchRequestedAt = SystemClock.elapsedRealtime();
        pendingPreparedAt = switchRequestedAt;
        pendingUrl = address;
        views[pending].setVisibility(View.VISIBLE); // 叠在旧画面之下，不黑屏
        final int gen = state.generation();
        Log.d(TAG, "prepare pending slot=" + pending + " gen=" + gen
                + " while slot=" + state.activeSlot() + " keeps playing: " + address);
        slots[pending].setSessionTag(gen);
        slots[pending].prepareOnly(address, startPositionMs);
        switchTimeout = () -> {
            if (!state.canCommit(gen, pending)) return;
            if (!state.cancel(gen)) return;
            stopSlot(pending);
            Log.w(TAG, "switch timeout gen=" + gen + ", old channel kept");
            if (listener != null) listener.onPendingFailed("新频道打开超时");
        };
        handler.postDelayed(switchTimeout, remoteMode ? REMOTE_SWITCH_TIMEOUT_MS : SWITCH_TIMEOUT_MS);
    }

    /** 手动重试只作用于当前在播的频道；在途的待切台先取消。 */
    public void retry() {
        cancelPending();
        slots[state.activeSlot()].retry();
    }

    /** 从后台返回：没有在途切换且当前槽位确实已停时才恢复。 */
    public void resume() {
        // 恢复路径绝不能取消一次已经发起的切台（旧台还在播，新台正在准备）。
        if (state.isSwitching()) return;
        cancelPending();
        int active = state.activeSlot();
        if (!slots[active].isIdle()) return;
        views[active].setVisibility(View.VISIBLE);
        slots[active].resume();
    }

    public void stop() {
        if (switchTimeout != null) handler.removeCallbacks(switchTimeout);
        if (state.isSwitching()) state.cancel(state.generation());
        for (int i = 0; i < 2; i++) stopSlot(i);
    }

    public void release() {
        stop();
        for (PlayerController slot : slots) slot.release();
    }

    // ---------------- 内部 ----------------

    private void cancelPending() {
        if (switchTimeout != null) handler.removeCallbacks(switchTimeout);
        if (!state.isSwitching()) return;
        int pending = state.pendingSlot();
        int gen = state.generation();
        if (state.cancel(gen)) stopSlot(pending);
    }

    private void stopSlot(int slot) {
        slots[slot].stop();
        views[slot].setVisibility(View.INVISIBLE);
    }

    /** 首帧上屏：这是唯一允许把新台切上来的时机（异地源先过缓冲门）。 */
    private void onFirstFrame(int slot) {
        // 真校验：用该槽位 prepare 时打的 generation 标签，而不是现读当前值。
        int gen = slots[slot].sessionTag();
        if (!state.canCommit(gen, slot)) {
            Log.d(TAG, "ignore stale first frame slot=" + slot + " gen=" + gen);
            return;
        }
        if (remoteMode) {
            long now = SystemClock.elapsedRealtime();
            if (firstFrameAt == 0L) firstFrameAt = now;
            long ahead = slots[slot].bufferedAheadMs();
            if (ahead < REMOTE_BUFFER_GATE_MS
                    && now - firstFrameAt < REMOTE_GATE_MAX_WAIT_MS) {
                Log.d(TAG, "remote buffer gate: ahead=" + ahead + "ms, waiting");
                handler.postDelayed(() -> {
                    if (slots[slot].sessionTag() == gen) onFirstFrame(slot);
                }, 500L);
                return;
            }
            firstFrameAt = 0L;
        }
        if (switchTimeout != null) handler.removeCallbacks(switchTimeout);
        long firstFrameMs = SystemClock.elapsedRealtime() - pendingPreparedAt;
        long totalMs = SystemClock.elapsedRealtime() - switchRequestedAt;
        int old = SwitchState.otherSlot(slot);
        if (!state.commit(gen, slot)) return;

        // 原子提交：先静音旧台 → 只在两个视频层之间换位 → 新台音画同时放开 → 停旧台并隐藏其视图。
        slots[old].setOutputVolume(0f);
        keepVideoLayersAtBottom((ViewGroup) views[slot].getParent(), views[old], views[slot]);
        views[slot].setVisibility(View.VISIBLE);
        slots[slot].startAudible();
        slots[old].stop();
        views[old].setVisibility(View.INVISIBLE);

        Log.i(TAG, "commit switch: firstFrame=" + firstFrameMs + "ms total=" + totalMs
                + "ms old=" + old + " new=" + slot + " url=" + pendingUrl);
        if (listener != null) listener.onReady();
    }

    private void handlePendingFailure(String message, int slot) {
        int gen = slots[slot].sessionTag();
        if (!state.canCommit(gen, slot)) {
            Log.d(TAG, "ignore stale pending failure slot=" + slot + " gen=" + gen);
            return;
        }
        if (!state.cancel(gen)) return;
        if (switchTimeout != null) handler.removeCallbacks(switchTimeout);
        stopSlot(slot);
        Log.w(TAG, "pending switch failed: " + message + " url=" + pendingUrl);
        // 与在播台失败分开回调，否则上层会把还在正常播放的旧台当成故障台。
        if (listener != null) listener.onPendingFailed(message);
    }

    /**
     * 把两张视频层固定在父容器的 0/1 位（新台在上、旧台在下），所有 UI 兄弟 View 仍在视频之上。
     *
     * <p>1.1.1 的回归正是这里用了 {@code View.bringToFront()}：它会把视频移到子 View 列表末尾，
     * 压住频道列表、信息条、状态条和亮度遮罩。这里只做两个视频层之间的换位，绝不触碰 UI 层。
     */
    static void keepVideoLayersAtBottom(ViewGroup parent, View oldVideo, View newVideo) {
        if (parent == null || oldVideo == null || newVideo == null) return;
        if (oldVideo.getParent() != parent || newVideo.getParent() != parent) return;
        parent.removeView(newVideo);
        parent.addView(newVideo, 1);
        parent.removeView(oldVideo);
        parent.addView(oldVideo, 0);
    }

    private final class SlotFrameListener implements PlayerController.FrameListener {
        private final int slot;

        SlotFrameListener(int slot) {
            this.slot = slot;
        }

        @Override
        public void onFirstFrame() {
            SeamlessSwitchController.this.onFirstFrame(slot);
        }
    }

    private final class SlotCallbacks implements PlayerController.Listener {
        private final int slot;

        SlotCallbacks(int slot) {
            this.slot = slot;
        }

        private boolean isActive() {
            return slot == state.activeSlot();
        }

        @Override
        public void onReady() {
            // 待切台的 READY 不能通知上层；切换期间旧台的 READY 也不是"新频道已提交"。
            // 只有 onFirstFrame() 提交成功后才会向上回调 onReady()。
            if (isActive() && !state.isSwitching() && listener != null) listener.onReady();
        }

        @Override
        public void onBuffering() {
            if (isActive() && listener != null) listener.onBuffering();
        }

        @Override
        public void onRetrying(int attempt) {
            if (isActive() && listener != null) listener.onRetrying(attempt);
        }

        @Override
        public void onFailed(String message) {
            if (isActive()) {
                if (listener != null) listener.onFailed(message);
            } else {
                handlePendingFailure(message, slot);
            }
        }
    }
}
