package com.ying.iptv.player;

/**
 * 无缝切台的状态机（纯 Java，便于单测）。
 *
 * <p>规则：请求切台只标记 pending，active 保持不变（旧台继续音画播放）；只有 pending
 * 的首帧回调带着当前 generation 到来时，才允许原子提交。连按换台键会让旧 generation
 * 失效，因此迟到的首帧不会把已经过时的频道切上来。
 */
public final class SwitchState {

    private int activeSlot;
    private int generation;
    private boolean switching;
    private int pendingSlot = -1;

    public SwitchState(int initialActiveSlot) {
        this.activeSlot = initialActiveSlot;
    }

    static int otherSlot(int slot) {
        return slot == 0 ? 1 : 0;
    }

    /**
     * 发起一次切换。返回需要被取消的上一个 pending 槽位，-1 表示没有；active 始终不变。
     */
    public int request() {
        int stale = switching ? pendingSlot : -1;
        generation++;
        switching = true;
        pendingSlot = otherSlot(activeSlot);
        return stale;
    }

    public boolean isSwitching() {
        return switching;
    }

    public int generation() {
        return generation;
    }

    public int activeSlot() {
        return activeSlot;
    }

    public int pendingSlot() {
        return pendingSlot;
    }

    /** 迟到的首帧 / 失败回调必须校验 generation 与槽位。 */
    public boolean canCommit(int observedGeneration, int slot) {
        return switching && observedGeneration == generation && slot == pendingSlot;
    }

    /** 提交成功才翻转 active；返回的 newActive 供调用方决定哪张视图切到前台。 */
    public boolean commit(int observedGeneration, int slot) {
        if (!canCommit(observedGeneration, slot)) return false;
        activeSlot = pendingSlot;
        pendingSlot = -1;
        switching = false;
        return true;
    }

    /** 取消 pending（超时、失败、手动重试）。返回是否真的取消了当前这一次请求。 */
    public boolean cancel(int observedGeneration) {
        if (!switching || observedGeneration != generation) return false;
        switching = false;
        pendingSlot = -1;
        return true;
    }
}
