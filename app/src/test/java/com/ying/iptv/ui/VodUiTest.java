package com.ying.iptv.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ying.iptv.R;
import com.ying.iptv.nas.NasEntry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.List;

/** NAS 媒体库 UI 回归：入口与面板布局、初始可见性、卡片渲染。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class VodUiTest {

    @Test
    public void mainLayoutHasVodEntryAndHiddenPanel() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        View root = LayoutInflater.from(activity).inflate(R.layout.activity_main, null);
        assertNotNull(root.findViewById(R.id.btn_vod));
        assertNotNull(root.findViewById(R.id.vod_panel));
        assertNotNull(root.findViewById(R.id.vod_list));
        assertNotNull(root.findViewById(R.id.vod_status));
        assertNotNull(root.findViewById(R.id.vod_back));
        assertNotNull(root.findViewById(R.id.group_panel));
        // 默认进列表仍是直播频道，NAS 面板必须隐藏。
        assertEquals(View.GONE, root.findViewById(R.id.vod_panel).getVisibility());
        assertEquals(View.VISIBLE, root.findViewById(R.id.channel_list).getVisibility());
    }

    @Test
    public void adapterRendersFolderAndStrmCards() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        RecyclerView rv = new RecyclerView(activity);
        rv.setLayoutManager(new LinearLayoutManager(activity));
        VodAdapter adapter = new VodAdapter(item -> {});
        rv.setAdapter(adapter);

        List<NasEntry> items = Arrays.asList(
                new NasEntry("电影", "电影", NasEntry.TYPE_DIR, 0, null, "电影"),
                new NasEntry("a.strm", "a.strm", NasEntry.TYPE_STRM, 0, null, "A"));
        adapter.setData(items);
        assertEquals(items.size(), adapter.getItemCount());
        assertEquals(items.size(), adapter.itemCount());

        VodAdapter.VH holder = adapter.onCreateViewHolder(rv, 0);
        adapter.onBindViewHolder(holder, 0);
        assertEquals("电影", holder.title.getText().toString());
        assertEquals("文件夹", holder.meta.getText().toString());
        assertEquals(View.VISIBLE, holder.tag.getVisibility());

        adapter.onBindViewHolder(holder, 1);
        assertEquals("STRM · a.strm", holder.meta.getText().toString());
    }
}
