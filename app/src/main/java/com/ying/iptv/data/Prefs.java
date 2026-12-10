package com.ying.iptv.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.ying.iptv.BuildConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 本地偏好：直播源列表、当前源、上次频道、收藏、启动行为。 */
public class Prefs {

    private static final String FILE = "iptv_prefs";
    private static final String KEY_SOURCES = "sources";
    private static final String KEY_CURRENT = "current_source";
    private static final String KEY_LAST_URL = "last_url";
    private static final String KEY_FAVORITES = "favorites";
    private static final String KEY_REMEMBER = "remember";
    private static final String KEY_NEED_REFRESH = "need_refresh";
    /** 视频亮度补偿 -20..+20（0 = 不调整）。MainActivity 的偏好监听器按 key 分发。 */
    public static final String KEY_BRIGHTNESS = "video_brightness";
    /** 色彩元数据缺失时的处理：0=自动、1=BT.709 limited、2=BT.709 full。 */
    public static final String KEY_COLOR_RANGE = "color_range_mode";
    /** 每个频道上次稳定播放的线路下标，键为「line_」+ Channel.key()。 */
    private static final String KEY_LINE_PREFIX = "line_";
    /** 全局 remembered quality：默认 4K，缺档时自动回退最高可用清晰度。 */
    private static final String KEY_PREFERRED_QUALITY = "preferred_quality";
    /** FFmpeg 直连音频 PCM 增益，1.0~3.0。 */
    private static final String KEY_AUDIO_GAIN = "audio_gain";
    /** 画面比例：0=自动、1=原始、2=拉伸、3=裁剪。 */
    private static final String KEY_ASPECT_MODE = "aspect_mode";
    /** NAS 影片断点续播：键为「nas_pos_」+ 完整路径的哈希，值为毫秒。 */
    private static final String KEY_NAS_POS_PREFIX = "nas_pos_";

    private final SharedPreferences sp;

    private Prefs(Context context) {
        sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 轻量对象，SharedPreferences 本身由框架缓存，无需自建单例。 */
    public static Prefs get(Context context) {
        return new Prefs(context);
    }

    // ---------------- 直播源 ----------------

    public List<Source> getSources() {
        List<Source> out = new ArrayList<>();
        String raw = sp.getString(KEY_SOURCES, null);
        if (raw != null) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String url = o.optString("url", "");
                    if (url.isEmpty()) continue;
                    out.add(new Source(o.optString("name", ""), url));
                }
            } catch (JSONException ignored) {
            }
        }
        // 仅当构建时注入了默认源才预置；公开版本保持为空，由用户在设置里添加。
        if (out.isEmpty() && !BuildConfig.DEFAULT_SOURCE_URL.isEmpty()) {
            out.add(new Source("本地直播源", BuildConfig.DEFAULT_SOURCE_URL));
            saveSources(out);
        }
        return out;
    }

    public void saveSources(List<Source> sources) {
        JSONArray arr = new JSONArray();
        for (Source s : sources) {
            JSONObject o = new JSONObject();
            try {
                o.put("name", s.name == null ? "" : s.name);
                o.put("url", s.url == null ? "" : s.url);
            } catch (JSONException ignored) {
            }
            arr.put(o);
        }
        sp.edit().putString(KEY_SOURCES, arr.toString()).apply();
    }

    public int getCurrentSource() {
        int index = sp.getInt(KEY_CURRENT, 0);
        List<Source> sources = getSources();
        if (index < 0 || index >= sources.size()) index = 0;
        return index;
    }

    public void setCurrentSource(int index) {
        sp.edit().putInt(KEY_CURRENT, index).apply();
    }

    /** 当前源；尚未配置任何源时返回 null，调用方需判空。 */
    public Source currentSource() {
        List<Source> sources = getSources();
        if (sources.isEmpty()) {
            // 首次/数据被清时按 flavor 预置默认源（电信/网络），避免电视上手动输入长地址
            Source def = new Source(com.ying.iptv.BuildConfig.DEFAULT_SOURCE_NAME,
                    com.ying.iptv.BuildConfig.DEFAULT_SOURCE_URL);
            sources.add(def);
            saveSources(sources);
            setCurrentSource(0);
            return def;
        }
        return sources.get(getCurrentSource());
    }

    public void updateCurrentSource(Source source) {
        List<Source> sources = getSources();
        int index = getCurrentSource();
        sources.set(index, source);
        saveSources(sources);
    }

    public void addSource(Source source) {
        List<Source> sources = getSources();
        sources.add(source);
        saveSources(sources);
        setCurrentSource(sources.size() - 1);
    }

    public void removeCurrentSource() {
        List<Source> sources = getSources();
        if (sources.size() <= 1) return;
        sources.remove(getCurrentSource());
        saveSources(sources);
        setCurrentSource(0);
    }

    // ---------------- 播放记忆 ----------------

    /** 返回上次播放的频道地址，未开启记忆时返回 null。 */
    public String getLastUrl() {
        if (!isRemember()) return null;
        return sp.getString(KEY_LAST_URL, null);
    }

    public void setLastUrl(String url) {
        sp.edit().putString(KEY_LAST_URL, url).apply();
    }

    public boolean isRemember() {
        return sp.getBoolean(KEY_REMEMBER, true);
    }

    public void setRemember(boolean remember) {
        sp.edit().putBoolean(KEY_REMEMBER, remember).apply();
    }

    /**
     * 返回该频道上次稳定播放的线路下标；无记录或关闭「记住上次频道」时返回 -1。
     * 换台时优先用这条线路，避免每次都回到可能不稳定/签名易失效的首条线路。
     */
    public int getPreferredLine(String channelKey) {
        if (channelKey == null || channelKey.isEmpty() || !isRemember()) return -1;
        return sp.getInt(KEY_LINE_PREFIX + channelKey, -1);
    }

    public void setPreferredLine(String channelKey, int line) {
        if (channelKey == null || channelKey.isEmpty() || line < 0 || !isRemember()) return;
        sp.edit().putInt(KEY_LINE_PREFIX + channelKey, line).apply();
    }

    public ChannelQuality getPreferredQuality() {
        int value = sp.getInt(KEY_PREFERRED_QUALITY, ChannelQuality.UHD_4K.ordinal());
        ChannelQuality[] values = ChannelQuality.values();
        return value >= 0 && value < values.length ? values[value] : ChannelQuality.UHD_4K;
    }

    public void setPreferredQuality(ChannelQuality quality) {
        ChannelQuality value = quality == null ? ChannelQuality.UHD_4K : quality;
        sp.edit().putInt(KEY_PREFERRED_QUALITY, value.ordinal()).apply();
    }

    public float getAudioGain() {
        float value = sp.getFloat(KEY_AUDIO_GAIN, 3.0f);
        return Math.max(1.0f, Math.min(3.0f, value));
    }

    public void setAudioGain(float value) {
        sp.edit().putFloat(KEY_AUDIO_GAIN, Math.max(1.0f, Math.min(3.0f, value))).apply();
    }

    public int getAspectMode() {
        int mode = sp.getInt(KEY_ASPECT_MODE, 0);
        return mode >= 0 && mode <= 3 ? mode : 0;
    }

    public void setAspectMode(int mode) {
        sp.edit().putInt(KEY_ASPECT_MODE, mode >= 0 && mode <= 3 ? mode : 0).apply();
    }

    // ---------------- NAS 断点续播 ----------------

    /** 取影片上次播放位置（毫秒）。key 用路径的稳定哈希，避免 SharedPreferences 键过长。 */
    public long getNasPosition(String key) {
        if (key == null || key.isEmpty() || !isRemember()) return 0L;
        return Math.max(0L, sp.getLong(KEY_NAS_POS_PREFIX + Integer.toHexString(key.hashCode()), 0L));
    }

    /** 保存影片播放位置；播完（position<=0）时清除记录。 */
    public void setNasPosition(String key, long positionMs) {
        if (key == null || key.isEmpty()) return;
        String prefKey = KEY_NAS_POS_PREFIX + Integer.toHexString(key.hashCode());
        if (!isRemember() || positionMs <= 0L) {
            sp.edit().remove(prefKey).apply();
            return;
        }
        sp.edit().putLong(prefKey, positionMs).apply();
    }

    // ---------------- 收藏 ----------------

    public Set<String> getFavorites() {
        return new HashSet<>(sp.getStringSet(KEY_FAVORITES, new HashSet<>()));
    }

    public boolean isFavorite(String key) {
        return sp.getStringSet(KEY_FAVORITES, new HashSet<>()).contains(key);
    }

    /** 切换收藏状态，返回切换后是否为收藏。 */
    public boolean toggleFavorite(String key) {
        Set<String> set = new HashSet<>(sp.getStringSet(KEY_FAVORITES, new HashSet<>()));
        boolean added;
        if (set.contains(key)) {
            set.remove(key);
            added = false;
        } else {
            set.add(key);
            added = true;
        }
        sp.edit().putStringSet(KEY_FAVORITES, set).apply();
        return added;
    }

    // ---------------- 刷新标记 ----------------

    public boolean needRefresh() {
        return sp.getBoolean(KEY_NEED_REFRESH, false);
    }

    public void setNeedRefresh(boolean need) {
        sp.edit().putBoolean(KEY_NEED_REFRESH, need).apply();
    }

    // ---------------- 画面调节 ----------------

    /** 视频亮度补偿，-20..+20，0 表示不调整。 */
    public int getBrightness() {
        int value = sp.getInt(KEY_BRIGHTNESS, 0);
        return Math.max(-20, Math.min(20, value));
    }

    public void setBrightness(int value) {
        sp.edit().putInt(KEY_BRIGHTNESS, Math.max(-20, Math.min(20, value))).apply();
    }

    /** 色彩元数据缺失时的处理：0=自动（不覆盖）、1=BT.709 limited、2=BT.709 full。 */
    public int getColorRangeMode() {
        int mode = sp.getInt(KEY_COLOR_RANGE, 0);
        return mode >= 0 && mode <= 2 ? mode : 0;
    }

    public void setColorRangeMode(int mode) {
        sp.edit().putInt(KEY_COLOR_RANGE, mode >= 0 && mode <= 2 ? mode : 0).apply();
    }

    /**
     * 设置页是半透明悬浮 Activity，改动画面参数时需要在仍可见的视频上立刻生效，
     * 因此用 SharedPreferences 监听器通知 MainActivity，而不是等返回后 onResume。
     */
    public void registerChangeListener(
            SharedPreferences.OnSharedPreferenceChangeListener listener) {
        sp.registerOnSharedPreferenceChangeListener(listener);
    }

    public void unregisterChangeListener(
            SharedPreferences.OnSharedPreferenceChangeListener listener) {
        sp.unregisterOnSharedPreferenceChangeListener(listener);
    }
}
