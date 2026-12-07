package com.ying.iptv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.widget.TextView;

import androidx.test.core.app.ApplicationProvider;

import com.ying.iptv.data.Prefs;
import com.ying.iptv.player.ColorInfoRenderersFactory;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/** 画面调节与半透明设置页的无头回归测试。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PictureSettingsTest {

    @Before
    public void clearPrefs() {
        Context context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("iptv_prefs", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void brightnessDefaultsToZeroAndIsClamped() {
        Prefs prefs = Prefs.get(ApplicationProvider.getApplicationContext());
        assertEquals(0, prefs.getBrightness());
        prefs.setBrightness(35);
        assertEquals(20, prefs.getBrightness());
        prefs.setBrightness(-35);
        assertEquals(-20, prefs.getBrightness());
        prefs.setBrightness(7);
        assertEquals(7, prefs.getBrightness());
    }

    @Test
    public void colorRangeDefaultsToAutoAndRejectsInvalidModes() {
        Prefs prefs = Prefs.get(ApplicationProvider.getApplicationContext());
        // 默认「自动」= 不猜测、不覆盖设备默认行为。
        assertEquals(ColorInfoRenderersFactory.MODE_AUTO, prefs.getColorRangeMode());
        assertEquals(0, ColorInfoRenderersFactory.MODE_AUTO);
        assertEquals(1, ColorInfoRenderersFactory.MODE_BT709_LIMITED);
        assertEquals(2, ColorInfoRenderersFactory.MODE_BT709_FULL);

        prefs.setColorRangeMode(ColorInfoRenderersFactory.MODE_BT709_LIMITED);
        assertEquals(1, prefs.getColorRangeMode());
        prefs.setColorRangeMode(ColorInfoRenderersFactory.MODE_BT709_FULL);
        assertEquals(2, prefs.getColorRangeMode());
        prefs.setColorRangeMode(99);
        assertEquals(ColorInfoRenderersFactory.MODE_AUTO, prefs.getColorRangeMode());
    }

    @Test
    public void settingsPageShowsPictureRowsWithDefaultValues() {
        ActivityController<SettingsActivity> controller =
                Robolectric.buildActivity(SettingsActivity.class).setup();
        SettingsActivity activity = controller.get();
        assertNotNull(activity.findViewById(R.id.row_brightness));
        assertNotNull(activity.findViewById(R.id.row_color_range));
        assertEquals(
                "+0",
                ((TextView) activity.findViewById(R.id.value_brightness)).getText().toString());
        assertEquals(
                activity.getString(R.string.color_range_auto),
                ((TextView) activity.findViewById(R.id.value_color_range)).getText().toString());
        controller.close();
    }

    @Test
    public void settingsVisibilityFlagFollowsLifecycle() {
        ActivityController<SettingsActivity> controller =
                Robolectric.buildActivity(SettingsActivity.class).setup();
        // 设置页在前台时 MainActivity.onStop() 不应停掉播放器。
        assertTrue(SettingsActivity.isVisible());
        controller.pause().stop();
        // 按 HOME / 退出设置后恢复：onStop() 会照常停播省流量。
        assertFalse(SettingsActivity.isVisible());
        controller.destroy();
    }
}
