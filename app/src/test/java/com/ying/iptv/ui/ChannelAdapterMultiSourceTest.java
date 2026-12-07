package com.ying.iptv.ui;

import static org.junit.Assert.assertEquals;

import android.app.Activity;
import android.view.View;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ying.iptv.data.Channel;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;

/** 切源适配：频道列表必须给多源频道可见标记，单源频道不显示。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class ChannelAdapterMultiSourceTest {

    @Test
    public void onlyMultiSourceChannelsShowBadge() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        RecyclerView rv = new RecyclerView(activity);
        rv.setLayoutManager(new LinearLayoutManager(activity));
        ChannelAdapter adapter = new ChannelAdapter(new ChannelAdapter.Listener() {
            @Override
            public void onClick(Channel channel) {
            }

            @Override
            public void onLongClick(Channel channel) {
            }
        });
        rv.setAdapter(adapter);

        Channel single = new Channel(1, "单源台", "http://h/1", "组", null, null);
        Channel multi = new Channel(2, "多源台", Arrays.asList(
                new Channel.Line("A源", "http://h/a"),
                new Channel.Line("B源", "http://h/b")), "组", null, null);
        adapter.setData(Arrays.asList(single, multi), -1, Collections.emptySet());

        ChannelAdapter.VH singleHolder = adapter.onCreateViewHolder(rv, 0);
        adapter.onBindViewHolder(singleHolder, 0);
        assertEquals(View.GONE, singleHolder.multiSource.getVisibility());
        assertEquals("多源", singleHolder.multiSource.getText().toString());

        ChannelAdapter.VH multiHolder = adapter.onCreateViewHolder(rv, 0);
        adapter.onBindViewHolder(multiHolder, 1);
        assertEquals(View.VISIBLE, multiHolder.multiSource.getVisibility());
    }
}
