package com.ying.iptv.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlaylistFusionTest {

    private static final String TELECOM =
            "#EXTM3U\n"
            + "#EXTINF:-1 group-title=\"HD\",CCTV1\n"
            + "http://192.168.1.2:8081/rtp/238.1.78.166:7200\n"
            + "#EXTINF:-1 group-title=\"SD\",CCTV1\n"
            + "http://192.168.1.2:8081/rtp/238.1.78.41:6200\n"
            + "#EXTINF:-1 group-title=\"HD\",安徽卫视\n"
            + "http://192.168.1.2:8081/rtp/238.1.78.137:6968\n";

    private static final String SUPPLEMENT =
            "#EXTM3U\n"
            + "#EXTINF:-1 group-title=\"央视频\",CCTV1综合\n"
            + "http://192.168.1.4:1905/relay/ysp-cctv1.m3u8\n"
            + "#EXTINF:-1 group-title=\"央视\",CCTV1综合\n"
            + "http://192.168.1.4:1905/608807420\n"
            + "#EXTINF:-1 group-title=\"央视频\",CCTV8K超高清\n"
            + "http://192.168.1.4:1905/relay/ysp-cctv8k.m3u8\n"
            + "#EXTINF:-1 group-title=\"卫视\",海南卫视\n"
            + "http://192.168.1.4:1905/relay/ysp-hnws.m3u8\n";

    @Test
    public void telecomLinesAlwaysBeforeSupplement() {
        Playlist merged = PlaylistFusion.merge(
                M3uParser.parse(TELECOM), M3uParser.parse(SUPPLEMENT));
        Channel cctv1 = merged.channels.get(0);
        assertEquals("CCTV1", cctv1.name);
        assertEquals(1, cctv1.number);
        assertEquals(4, cctv1.lineCount());
        // 电信 HD > 电信 SD > 1905 央视频 HD > 1905 咪咕 SD
        assertTrue(cctv1.lineUrl(0).contains("8081/rtp"));
        assertEquals(ChannelQuality.HD, cctv1.lineQuality(0));
        assertTrue(cctv1.lineUrl(1).contains("8081/rtp"));
        assertEquals(ChannelQuality.SD, cctv1.lineQuality(1));
        assertTrue(cctv1.lines.get(2).isSupplement());
        assertTrue(cctv1.lineUrl(2).contains("ysp-cctv1"));
        assertTrue(cctv1.lines.get(3).isSupplement());
        assertEquals(0, cctv1.bestLineIndex());
        assertEquals(0, cctv1.lineForQuality(ChannelQuality.UHD_8K));
    }

    @Test
    public void supplementOnlyChannelsAppendedWithoutRenumberingTelecom() {
        Playlist merged = PlaylistFusion.merge(
                M3uParser.parse(TELECOM), M3uParser.parse(SUPPLEMENT));
        assertEquals(4, merged.size());
        assertEquals(2, merged.channels.get(1).number);
        assertEquals("安徽卫视", merged.channels.get(1).name);
        Channel eightK = merged.channels.get(2);
        assertEquals("CCTV8K", eightK.name);
        assertEquals(3, eightK.number);
        assertEquals(ChannelQuality.UHD_8K, eightK.lineQuality(0));
        assertTrue(eightK.lines.get(0).isSupplement());
        assertEquals("海南卫视", merged.channels.get(3).name);
    }

    @Test
    public void canonicalKeyMatchesCrossSourceNames() {
        assertEquals(PlaylistFusion.canonicalKey("CCTV1"),
                PlaylistFusion.canonicalKey("CCTV1综合"));
        assertEquals(PlaylistFusion.canonicalKey("CCTV5+"),
                PlaylistFusion.canonicalKey("CCTV5+体育赛事"));
        assertEquals(PlaylistFusion.canonicalKey("CCTV4K"),
                PlaylistFusion.canonicalKey("CCTV4K超高清"));
        assertTrue(!PlaylistFusion.canonicalKey("CCTV8")
                .equals(PlaylistFusion.canonicalKey("CCTV8K超高清")));
    }

    @Test
    public void emptySupplementKeepsPrimary() {
        Playlist primary = M3uParser.parse(TELECOM);
        assertEquals(primary, PlaylistFusion.merge(primary, M3uParser.parse("")));
    }
}
