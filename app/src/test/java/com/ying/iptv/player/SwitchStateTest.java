package com.ying.iptv.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 无缝切台状态机：旧台不被提前切走、连按键时迟到首帧无效。 */
public class SwitchStateTest {

    @Test
    public void requestKeepsOldChannelActiveUntilCommit() {
        SwitchState state = new SwitchState(0);
        assertEquals(-1, state.request());
        int gen = state.generation();
        assertEquals(0, state.activeSlot());
        assertEquals(1, state.pendingSlot());
        assertTrue(state.isSwitching());

        // 首帧未到之前 active 绝不翻转，旧台画面/声音继续保留。
        assertFalse(state.canCommit(gen, 0));
        assertTrue(state.canCommit(gen, 1));
    }

    @Test
    public void commitFlipsActiveOnlyOnce() {
        SwitchState state = new SwitchState(0);
        state.request();
        int gen = state.generation();
        assertTrue(state.commit(gen, 1));
        assertEquals(1, state.activeSlot());
        assertFalse(state.isSwitching());
        assertEquals(-1, state.pendingSlot());
        // 同一帧的重复回调不能再切一次。
        assertFalse(state.commit(gen, 1));
    }

    @Test
    public void rapidSwitchInvalidatesStaleFirstFrame() {
        SwitchState state = new SwitchState(0);
        state.request();
        int stale = state.generation();
        assertEquals(1, state.request()); // 新请求取消上一个 pending 槽位
        int current = state.generation();
        assertEquals(0, state.activeSlot());
        assertEquals(1, state.pendingSlot()); // active 没变，新请求复用同一个后台槽位

        assertFalse(state.canCommit(stale, 1));
        assertFalse(state.commit(stale, 1));
        assertEquals(0, state.activeSlot());

        assertTrue(state.commit(current, 1));
        assertEquals(1, state.activeSlot()); // 切到的是最新选中的台
    }

    @Test
    public void cancelAndFailureIgnoreOldGeneration() {
        SwitchState state = new SwitchState(1);
        state.request();
        int stale = state.generation();
        state.request();
        assertFalse(state.cancel(stale));
        assertTrue(state.isSwitching());

        assertTrue(state.cancel(state.generation()));
        assertFalse(state.isSwitching());
        assertEquals(1, state.activeSlot()); // 失败只影响待切台，旧台保留
    }

    @Test
    public void otherSlotIsStable() {
        assertEquals(1, SwitchState.otherSlot(0));
        assertEquals(0, SwitchState.otherSlot(1));
    }
}
