package com.ying.iptv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ApplicationProvider;

import com.google.zxing.integration.android.IntentIntegrator;
import com.ying.iptv.data.Prefs;
import com.ying.iptv.data.Source;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowDialog;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** 设置页扫码/手动输入的权限与结果回填回归测试（无真机、无摄像头）。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SettingsActivityScanTest {

    @Before
    public void clearPrefs() {
        Context c = ApplicationProvider.getApplicationContext();
        c.getSharedPreferences("iptv_prefs", Context.MODE_PRIVATE).edit().clear().commit();
    }

    private static void invoke(SettingsActivity activity, String name) throws Exception {
        Method m = SettingsActivity.class.getDeclaredMethod(name);
        m.setAccessible(true);
        m.invoke(activity);
    }

    private static void openAddDialog(SettingsActivity activity) throws Exception {
        Method m = SettingsActivity.class.getDeclaredMethod("editSource", Source.class);
        m.setAccessible(true);
        m.invoke(activity, new Object[] {null});
    }

    private static List<EditText> editTexts(View root) {
        List<EditText> out = new ArrayList<>();
        if (root instanceof EditText) out.add((EditText) root);
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                out.addAll(editTexts(group.getChildAt(i)));
            }
        }
        return out;
    }

    private static EditText byHint(View root, String hint) {
        for (EditText e : editTexts(root)) {
            if (hint.equals(String.valueOf(e.getHint()))) return e;
        }
        return null;
    }

    @Test
    public void deniedCameraRequestsPermissionInsteadOfCrashing() throws Exception {
        shadowOf((Application) ApplicationProvider.getApplicationContext())
                .denyPermissions(Manifest.permission.CAMERA);
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        invoke(activity, "startScanWithPermission");
        ShadowActivity.PermissionsRequest request =
                Shadows.shadowOf(activity).getLastRequestedPermission();
        assertNotNull(request);
        assertEquals(1, request.requestedPermissions.length);
        assertEquals(Manifest.permission.CAMERA, request.requestedPermissions[0]);
        assertEquals(2001, request.requestCode);
    }

    @Test
    public void grantedCameraLaunchesScanner() throws Exception {
        shadowOf((Application) ApplicationProvider.getApplicationContext())
                .grantPermissions(Manifest.permission.CAMERA);
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        invoke(activity, "startScanWithPermission");
        Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(started);
        assertNotNull(started.getComponent());
        assertTrue(started.getComponent().getClassName().contains("CaptureActivity"));
    }

    @Test
    public void manualInputStillSavesSource() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        activity.findViewById(R.id.row_edit).performClick();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        View root = dialog.getWindow().getDecorView();
        EditText name = byHint(root, activity.getString(R.string.source_name));
        EditText url = byHint(root, activity.getString(R.string.source_url));
        assertNotNull(name);
        assertNotNull(url);
        name.setText("手动源");
        url.setText("http://example.com/manual.m3u8");
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();

        Source saved = Prefs.get(activity).currentSource();
        assertNotNull(saved);
        assertEquals("手动源", saved.name);
        assertEquals("http://example.com/manual.m3u8", saved.url);
    }

    @Test
    public void scanResultFillsUrlAndDefaultName() throws Exception {
        shadowOf((Application) ApplicationProvider.getApplicationContext())
                .grantPermissions(Manifest.permission.CAMERA);
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        openAddDialog(activity); // 打开扫码按钮所在对话框并绑定字段
        Intent data = new Intent().putExtra("SCAN_RESULT", "http://nas.example/live.m3u8");
        activity.onActivityResult(IntentIntegrator.REQUEST_CODE, Activity.RESULT_OK, data);

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        View root = dialog.getWindow().getDecorView();
        EditText name = byHint(root, activity.getString(R.string.source_name));
        EditText url = byHint(root, activity.getString(R.string.source_url));
        assertNotNull(name);
        assertNotNull(url);
        assertEquals("http://nas.example/live.m3u8", url.getText().toString());
        assertTrue(name.getText().toString().contains("nas.example"));

        // 回填后仍可正常保存，扫码路径与手动输入共用同一保存逻辑。
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        Source saved = Prefs.get(activity).currentSource();
        assertNotNull(saved);
        assertEquals("http://nas.example/live.m3u8", saved.url);
    }
}
