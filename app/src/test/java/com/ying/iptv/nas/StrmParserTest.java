package com.ying.iptv.nas;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class StrmParserTest {

    @Test
    public void parsesSingleUrlLine() {
        assertEquals("http://192.168.6.2:8080/movie.mkv",
                StrmParser.parseUrl("http://192.168.6.2:8080/movie.mkv\n"));
    }

    @Test
    public void skipsBlankCommentAndBom() {
        String text = "﻿\n# comment\n\n  https://example.com/a/b.m3u8  \n";
        assertEquals("https://example.com/a/b.m3u8", StrmParser.parseUrl(text));
    }

    @Test
    public void returnsNullWhenNoUrl() {
        assertNull(StrmParser.parseUrl(""));
        assertNull(StrmParser.parseUrl(null));
        assertNull(StrmParser.parseUrl("just some text\n"));
    }

    @Test
    public void acceptsRtspAndFtp() {
        assertTrue(StrmParser.looksLikeUrl("rtsp://host/live"));
        assertTrue(StrmParser.looksLikeUrl("FTP://host/file"));
        assertFalse(StrmParser.looksLikeUrl("smb://host/share"));
    }

    @Test
    public void stripsBomOnlyOnce() {
        assertEquals("abc", StrmParser.stripBom("﻿abc"));
        assertEquals("abc", StrmParser.stripBom("abc"));
    }
}
