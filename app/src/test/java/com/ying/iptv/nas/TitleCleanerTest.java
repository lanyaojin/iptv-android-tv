package com.ying.iptv.nas;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TitleCleanerTest {

    @Test
    public void cleansCommonReleaseTags() {
        assertEquals("阿凡达 2009", TitleCleaner.clean("阿凡达.2009.1080p.BluRay.x264.mkv"));
        assertEquals("星际穿越", TitleCleaner.clean("星际穿越 (2014) [2160p HDR].mkv"));
    }

    @Test
    public void stripsPathAndExtension() {
        assertEquals("流浪地球", TitleCleaner.clean("/vol2/电影/流浪地球.mp4"));
    }

    @Test
    public void keepsChineseTitle() {
        assertEquals("千与千寻", TitleCleaner.clean("千与千寻.strm"));
    }
}
