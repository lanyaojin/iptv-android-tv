package com.ying.iptv.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * S1 回归：切台提交只能交换两张视频层，不能把视频顶到所有 UI 之上。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SeamlessSwitchLayoutTest {

    @Test
    public void commitKeepsVideoLayersAtBottomAndUiAboveThem() {
        Context ctx = ApplicationProvider.getApplicationContext();
        FrameLayout root = new FrameLayout(ctx);
        View back = new View(ctx);   // slot 1，初始在下
        View front = new View(ctx);  // slot 0，初始在上
        View brightness = new View(ctx);
        View overlay = new View(ctx);
        root.addView(back);
        root.addView(front);
        root.addView(brightness);
        root.addView(overlay);

        // 切到 slot 1：新台在上层视频位，旧台回下层视频位。
        SeamlessSwitchController.keepVideoLayersAtBottom(root, front, back);

        assertEquals(4, root.getChildCount());
        assertSame(front, root.getChildAt(0));
        assertSame(back, root.getChildAt(1));
        assertSame(brightness, root.getChildAt(2));
        assertSame(overlay, root.getChildAt(3));
    }

    @Test
    public void repeatedSwitchesNeverRaiseVideoAboveUi() {
        Context ctx = ApplicationProvider.getApplicationContext();
        FrameLayout root = new FrameLayout(ctx);
        View slot0 = new View(ctx);
        View slot1 = new View(ctx);
        View infoBar = new View(ctx);
        View channelList = new View(ctx);
        root.addView(slot1);
        root.addView(slot0);
        root.addView(infoBar);
        root.addView(channelList);

        for (int i = 0; i < 6; i++) {
            if (i % 2 == 0) {
                SeamlessSwitchController.keepVideoLayersAtBottom(root, slot0, slot1);
                assertSame(slot0, root.getChildAt(0));
                assertSame(slot1, root.getChildAt(1));
            } else {
                SeamlessSwitchController.keepVideoLayersAtBottom(root, slot1, slot0);
                assertSame(slot1, root.getChildAt(0));
                assertSame(slot0, root.getChildAt(1));
            }
            // UI 兄弟 View 的相对顺序和位置始终不变。
            assertSame(infoBar, root.getChildAt(2));
            assertSame(channelList, root.getChildAt(3));
        }
    }
}
