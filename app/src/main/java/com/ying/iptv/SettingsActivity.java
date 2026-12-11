package com.ying.iptv;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import com.ying.iptv.data.Prefs;
import com.ying.iptv.data.Source;
import com.ying.iptv.nas.SmbConfig;
import com.ying.iptv.player.AspectRatioPolicy;
import com.ying.iptv.player.ColorInfoRenderersFactory;

import java.util.List;

/**
 * 设置页：直播源管理、刷新、启动行为、画面调节、关于。
 *
 * <p>该 Activity 使用半透明主题（见 themes.xml / AndroidManifest.xml）。Android 对半透明
 * Activity 不会调用下面 MainActivity 的 onStop()，只会 pause，因此播放器无需显式暂停，
 * 节目继续播放且能透过设置层看到。MainActivity.onStop() 里再用 isVisible() 兜底，
 * 防止个别 ROM 仍然回调 onStop 时误停播放。
 */
public class SettingsActivity extends AppCompatActivity {

    private static final int REQ_CAMERA_SCAN = 2001;
    private static final int BRIGHTNESS_MAX = 20;

    /** 半透明设置页是否处于前台；供 MainActivity.onStop() 判断是否停播。 */
    private static boolean visible;

    public static boolean isVisible() {
        return visible;
    }

    private Prefs prefs;
    private TextView valueSource, valueEdit, valueRefresh, valueRemember, valueAbout, valueSupplement;
    private TextView valueBrightness, valueColorRange, valueAudioGain, valueAspectMode;
    private TextView valueNasConfig;
    @Nullable private EditText scanUrlField;
    @Nullable private EditText scanNameField;
    @Nullable private AlertDialog editDialog;
    @Nullable private QrAddServer qrServer;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        visible = true; // 早于 onStart，覆盖个别 ROM 先回调 MainActivity.onStop() 的时序
        setContentView(R.layout.activity_settings);
        prefs = Prefs.get(this);

        valueSource = findViewById(R.id.value_source);
        valueEdit = findViewById(R.id.value_edit);
        valueRefresh = findViewById(R.id.value_refresh);
        valueRemember = findViewById(R.id.value_remember);
        valueAbout = findViewById(R.id.value_about);
        valueSupplement = findViewById(R.id.value_supplement);
        valueBrightness = findViewById(R.id.value_brightness);
        valueColorRange = findViewById(R.id.value_color_range);
        valueAudioGain = findViewById(R.id.value_audio_gain);
        valueAspectMode = findViewById(R.id.value_aspect_mode);
        valueNasConfig = findViewById(R.id.value_nas_config);

        findViewById(R.id.row_source).setOnClickListener(v -> chooseSource());
        findViewById(R.id.row_edit).setOnClickListener(v -> editSource(prefs.currentSource()));
        // 补充源只由用户手动填写（电信版）；网络版隐藏，App 不预置不覆盖。
        findViewById(R.id.row_supplement).setVisibility(
                BuildConfig.NETWORK_FLAVOR ? View.GONE : View.VISIBLE);
        findViewById(R.id.row_supplement).setOnClickListener(v -> editSupplement());
        findViewById(R.id.row_refresh).setOnClickListener(v -> {
            prefs.setNeedRefresh(true);
            toast(getString(R.string.source_refreshing));
        });
        findViewById(R.id.row_remember).setOnClickListener(v -> {
            prefs.setRemember(!prefs.isRemember());
            refreshValues();
        });
        findViewById(R.id.row_brightness).setOnClickListener(v -> showBrightnessDialog());
        findViewById(R.id.row_color_range).setOnClickListener(v -> showColorRangeDialog());
        findViewById(R.id.row_audio_gain).setOnClickListener(v -> showAudioGainDialog());
        findViewById(R.id.row_aspect_mode).setOnClickListener(v -> showAspectModeDialog());
        // NAS 电影功能已移除，隐藏 SMB 设置行；VOD 接口占位保留给机顶盒资源
        findViewById(R.id.row_nas_config).setVisibility(View.GONE);
        findViewById(R.id.row_about).setOnClickListener(v -> showAbout());

        findViewById(R.id.row_source).requestFocus();
        hideSystemUi();
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
    }

    @Override
    protected void onStop() {
        visible = false;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        visible = false;
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshValues();
    }

    private void refreshValues() {
        Source source = prefs.currentSource();
        valueSource.setText(source != null ? source.displayName() : "未配置（点击选择源添加）");
        valueEdit.setText(source != null ? source.url : "");
        valueRefresh.setText("重新下载");
        String supplement = prefs.getSupplementUrl();
        valueSupplement.setText(supplement.isEmpty() ? "未填写" : supplement);
        valueRemember.setText(prefs.isRemember() ? "开" : "关");
        valueAbout.setText("v" + BuildConfig.VERSION_NAME);
        valueBrightness.setText(getString(R.string.brightness_value, prefs.getBrightness()));
        int mode = prefs.getColorRangeMode();
        valueColorRange.setText(
                mode == ColorInfoRenderersFactory.MODE_BT709_LIMITED
                        ? getString(R.string.color_range_limited)
                        : mode == ColorInfoRenderersFactory.MODE_BT709_FULL
                                ? getString(R.string.color_range_full)
                                : getString(R.string.color_range_auto));
        valueAudioGain.setText(getString(R.string.audio_gain_value, prefs.getAudioGain()));
        valueAspectMode.setText(aspectLabel(prefs.getAspectMode()));
        SmbConfig nas = SmbConfig.load(this);
        valueNasConfig.setText(nas.isComplete()
                ? nas.displayPath()
                : getString(R.string.settings_nas_hint));
    }

    /** SMB 账号设置：密码只存本机偏好，不写日志、不硬编码。 */
    private void showNasConfigDialog() {
        SmbConfig current = SmbConfig.load(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(12), dp(24), dp(8));

        EditText host = nasField(getString(R.string.nas_host),
                current.host.isEmpty() ? "" : current.host + ":445");
        EditText share = nasField(getString(R.string.nas_share), current.share);
        EditText path = nasField(getString(R.string.nas_path), current.path);
        EditText user = nasField(getString(R.string.nas_user), current.user);
        EditText pass = nasField(getString(R.string.nas_pass), current.pass);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText domain = nasField(getString(R.string.nas_domain), current.domain);
        box.addView(host);
        box.addView(share);
        box.addView(path);
        box.addView(user);
        box.addView(pass);
        box.addView(domain);

        new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle(R.string.nas_dialog_title)
                .setView(box)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    SmbConfig config = new SmbConfig(
                            host.getText().toString(),
                            share.getText().toString(),
                            path.getText().toString(),
                            user.getText().toString(),
                            pass.getText().toString(),
                            domain.getText().toString());
                    if (!config.isComplete()) {
                        toast(getString(R.string.nas_incomplete));
                        return;
                    }
                    SmbConfig.save(this, config);
                    toast(getString(R.string.nas_saved));
                    refreshValues();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private EditText nasField(String label, String value) {
        EditText field = new EditText(this);
        field.setHint(label);
        field.setText(value == null ? "" : value);
        field.setSingleLine(true);
        return field;
    }

    private String aspectLabel(int mode) {
        switch (AspectRatioPolicy.normalizeMode(mode)) {
            case AspectRatioPolicy.MODE_FIT:
                return getString(R.string.aspect_fit);
            case AspectRatioPolicy.MODE_FILL:
                return getString(R.string.aspect_fill);
            case AspectRatioPolicy.MODE_ZOOM:
                return getString(R.string.aspect_zoom);
            case AspectRatioPolicy.MODE_AUTO:
            default:
                return getString(R.string.aspect_auto);
        }
    }

    // ---------------- 画面调节 ----------------

    /**
     * 亮度补偿滑杆 -20..+20。修改即时写入偏好，MainActivity 的 SharedPreferences
     * 监听器会立刻更新只覆盖视频层的 brightness_overlay，因此设置页半透明时
     * 可以直接看到画面变化，不需要返回主界面。
     */
    private void showBrightnessDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(12), dp(24), dp(8));

        final TextView label = new TextView(this);
        label.setGravity(Gravity.CENTER_HORIZONTAL);
        label.setTextColor(Color.parseColor("#FFF2F5F9"));
        label.setTextSize(22f);
        label.setText(getString(R.string.brightness_value, prefs.getBrightness()));

        final SeekBar bar = new SeekBar(this);
        bar.setMax(BRIGHTNESS_MAX * 2);
        bar.setProgress(prefs.getBrightness() + BRIGHTNESS_MAX);
        bar.setKeyProgressIncrement(1);
        LinearLayout.LayoutParams barParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        barParams.topMargin = dp(12);
        bar.setLayoutParams(barParams);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int value = progress - BRIGHTNESS_MAX;
                label.setText(getString(R.string.brightness_value, value));
                // 实时生效：写入偏好 → 通知 MainActivity 的监听器 → 更新视频层 overlay。
                prefs.setBrightness(value);
                valueBrightness.setText(getString(R.string.brightness_value, value));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        TextView hint = new TextView(this);
        hint.setText(R.string.brightness_hint);
        hint.setTextColor(Color.parseColor("#FF9AA7B8"));
        hint.setTextSize(13f);
        hint.setPadding(0, dp(12), 0, 0);

        box.addView(label);
        box.addView(bar);
        box.addView(hint);

        new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle(R.string.brightness_dialog_title)
                .setView(box)
                .setPositiveButton(R.string.confirm, null)
                .setNeutralButton(R.string.brightness_reset, (dialog, which) -> {
                    prefs.setBrightness(0);
                    refreshValues();
                })
                .show();
    }

    /**
     * 色彩范围：只对流里没有色彩元数据（color_range / color_space / color_transfer /
     * color_primaries 全缺）的情况生效。默认「自动」不覆盖系统行为，避免猜测；
     * 选中 limited / full 后由 ColorInfoRenderersFactory 写入 MediaFormat 色彩键，
     * PlayerController 会重建当前源使新设置立即生效。
     */
    private void showColorRangeDialog() {
        CharSequence[] labels = {
            getString(R.string.color_range_auto),
            getString(R.string.color_range_limited),
            getString(R.string.color_range_full)
        };
        new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle(R.string.color_range_dialog_title)
                .setSingleChoiceItems(labels, prefs.getColorRangeMode(), (dialog, which) -> {
                    prefs.setColorRangeMode(which);
                    refreshValues();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showAudioGainDialog() {
        float[] gains = {1.0f, 1.5f, 2.0f, 2.5f, 3.0f};
        CharSequence[] labels = new CharSequence[gains.length];
        int selected = 0;
        float current = prefs.getAudioGain();
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < gains.length; i++) {
            labels[i] = getString(R.string.audio_gain_value, gains[i]);
            float diff = Math.abs(gains[i] - current);
            if (diff < bestDiff) {
                bestDiff = diff;
                selected = i;
            }
        }
        new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle(R.string.audio_gain_dialog_title)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    prefs.setAudioGain(gains[which]);
                    refreshValues();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void showAspectModeDialog() {
        CharSequence[] labels = {
            getString(R.string.aspect_auto),
            getString(R.string.aspect_fit),
            getString(R.string.aspect_fill),
            getString(R.string.aspect_zoom)
        };
        new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle(R.string.aspect_dialog_title)
                .setSingleChoiceItems(labels, prefs.getAspectMode(), (dialog, which) -> {
                    prefs.setAspectMode(which);
                    refreshValues();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ---------------- 直播源 ----------------

    private void chooseSource() {
        final List<Source> sources = prefs.getSources();
        final int current = prefs.getCurrentSource();
        String[] items = new String[sources.size() + 1];
        for (int i = 0; i < sources.size(); i++) {
            String mark = i == current ? "● " : "○ ";
            items[i] = mark + sources.get(i).displayName();
        }
        items[sources.size()] = "＋ " + getString(R.string.add_source);

        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle(R.string.settings_source)
                .setItems(items, (dialog, which) -> {
                    if (which == sources.size()) {
                        editSource(null);
                    } else {
                        prefs.setCurrentSource(which);
                        prefs.setNeedRefresh(true);
                        refreshValues();
                    }
                })
                .setNegativeButton(R.string.cancel, null);

        if (sources.size() > 1) {
            builder.setNeutralButton("删除当前", (dialog, which) -> {
                prefs.removeCurrentSource();
                prefs.setNeedRefresh(true);
                refreshValues();
            });
        }
        builder.show();
    }

    /** 补充源手动填写：空值清除；保存后刷新融合，不覆盖用户其它源。 */
    private void editSupplement() {
        EditText url = new EditText(this);
        url.setHint("补充源地址（留空清除）");
        url.setSingleLine(true);
        url.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        url.setText(prefs.getSupplementUrl());
        url.setTextColor(Color.parseColor("#FFF2F5F9"));
        url.setHintTextColor(Color.parseColor("#FF6B7787"));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(url);
        new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle("补充源（手动填写）")
                .setView(box)
                .setPositiveButton(R.string.save, (d, w) -> {
                    prefs.setSupplementUrl(url.getText().toString());
                    prefs.setNeedRefresh(true);
                    refreshValues();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void editSource(@Nullable Source existing) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);

        EditText name = new EditText(this);
        name.setHint(R.string.source_name);
        name.setSingleLine(true);
        name.setTextColor(Color.parseColor("#FFF2F5F9"));
        name.setHintTextColor(Color.parseColor("#FF6B7787"));

        EditText url = new EditText(this);
        url.setHint(R.string.source_url);
        url.setSingleLine(true);
        url.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        url.setTextColor(Color.parseColor("#FFF2F5F9"));
        url.setHintTextColor(Color.parseColor("#FF6B7787"));

        if (existing != null) {
            name.setText(existing.name);
            url.setText(existing.url);
        }

        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        url.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button scanButton = new Button(this);
        scanButton.setText(R.string.scan_add);
        scanButton.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
        scanButton.setBackgroundResource(R.drawable.bg_group_item);
        scanButton.setMinWidth(0);
        scanButton.setMinimumWidth(0);
        scanButton.setPadding(dp(12), dp(6), dp(12), dp(6));
        scanButton.setOnClickListener(v -> showQrAddDialog(existing));
        urlRow.addView(url);
        urlRow.addView(scanButton);

        scanUrlField = url;
        scanNameField = name;

        box.addView(name);
        box.addView(urlRow);

        final AlertDialog dialog = new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle(existing == null ? R.string.add_source : R.string.edit_source)
                .setView(box)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(R.string.cancel, null)
                .create();

        // 校验通过后才保存，地址为空时留在对话框里提示。
        View.OnClickListener save = v -> {
            String address = url.getText().toString().trim();
            if (address.isEmpty()) {
                url.setError(getString(R.string.url_invalid));
                return;
            }
            String label = name.getText().toString().trim();
            if (existing == null) prefs.addSource(new Source(label, address));
            else prefs.updateCurrentSource(new Source(label, address));
            prefs.setNeedRefresh(true);
            refreshValues();
            dialog.dismiss();
        };
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(save));
        editDialog = dialog;
        dialog.setOnDismissListener(d -> {
            scanUrlField = null;
            scanNameField = null;
        });
        dialog.show();
        // 少数 ROM 不派发 OnShowListener；show() 后再兜底绑定一次，避免「保存」只关闭不生效。
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(save);
        if (existing == null) url.requestFocus();
    }


    /** 扫码添加：电视显示二维码，手机扫码打开输入网页提交。 */
    private void showQrAddDialog(@Nullable Source existing) {
        int port = BuildConfig.NETWORK_FLAVOR ? 8766 : 8765;
        final AlertDialog[] holder = new AlertDialog[1];
        qrServer = new QrAddServer(port, (name, url) -> runOnUiThread(() -> {
            if (existing == null) prefs.addSource(new Source(name, url));
            else prefs.updateCurrentSource(new Source(name, url));
            prefs.setNeedRefresh(true);
            refreshValues();
            toast("已添加直播源：" + (name.isEmpty() ? url : name));
            if (holder[0] != null) holder[0].dismiss();
            if (editDialog != null) editDialog.dismiss();
        }));
        qrServer.start();
        String url = qrServer.url();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(24), dp(12), dp(24), dp(8));
        ImageView qr = new ImageView(this);
        qr.setImageBitmap(qrBitmap(url, dp(260)));
        qr.setBackgroundColor(Color.WHITE);
        qr.setPadding(dp(12), dp(12), dp(12), dp(12));
        box.addView(qr);
        TextView hint = new TextView(this);
        hint.setText("用手机微信扫码，在手机上输入源名称和地址\n" + url);
        hint.setTextColor(Color.parseColor("#FFF2F5F9"));
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(12), 0, 0);
        box.addView(hint);

        AlertDialog d = new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle(R.string.scan_add)
                .setView(box)
                .setNegativeButton(R.string.cancel, null)
                .create();
        holder[0] = d;
        d.setOnDismissListener(x -> {
            if (qrServer != null) qrServer.stop();
            qrServer = null;
        });
        d.show();
    }

    private Bitmap qrBitmap(String text, int size) {
        try {
            BitMatrix m = new MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, size, size);
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565);
            for (int x = 0; x < size; x++)
                for (int y = 0; y < size; y++)
                    bmp.setPixel(x, y, m.get(x, y) ? Color.BLACK : Color.WHITE);
            return bmp;
        } catch (Exception e) {
            return Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565);
        }
    }

    // ---------------- 扫码（旧相机扫码保留） ----------------

    private void startScanWithPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            launchScanner();
        } else {
            ActivityCompat.requestPermissions(
                    this, new String[] {Manifest.permission.CAMERA}, REQ_CAMERA_SCAN);
        }
    }

    private void launchScanner() {
        IntentIntegrator integrator = new IntentIntegrator(this);
        integrator.setDesiredBarcodeFormats(IntentIntegrator.QR_CODE);
        integrator.setPrompt(getString(R.string.scan_prompt));
        integrator.setBeepEnabled(false);
        integrator.setOrientationLocked(false);
        integrator.initiateScan();
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA_SCAN) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                launchScanner();
            } else {
                toast(getString(R.string.scan_camera_denied));
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        IntentResult result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (result != null) {
            String contents = result.getContents();
            if (!TextUtils.isEmpty(contents)) {
                String address = contents.trim();
                if (isPlaylistQrContent(address)) {
                    if (scanUrlField != null) scanUrlField.setText(address);
                    if (scanNameField != null
                            && TextUtils.isEmpty(scanNameField.getText().toString().trim())) {
                        scanNameField.setText(defaultNameForScan(address));
                    }
                    toast(getString(R.string.scan_success));
                } else {
                    toast(getString(R.string.scan_invalid));
                }
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private boolean isPlaylistQrContent(String text) {
        Uri uri = Uri.parse(text);
        String scheme = uri.getScheme();
        return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && !TextUtils.isEmpty(uri.getHost());
    }

    private String defaultNameForScan(String address) {
        String base = getString(R.string.scan_default_name);
        String host = Uri.parse(address).getHost();
        return TextUtils.isEmpty(host) ? base : base + "（" + host + "）";
    }

    // ---------------- 杂项 ----------------

    private void showAbout() {
        new AlertDialog.Builder(this, R.style.Dialog_IPTV)
                .setTitle(R.string.settings_about)
                .setMessage(getString(R.string.about_text, BuildConfig.VERSION_NAME))
                .setPositiveButton(R.string.confirm, null)
                .show();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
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
}
