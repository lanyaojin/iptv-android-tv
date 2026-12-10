package com.ying.iptv.nas;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SmbConfigTest {

    @Test
    public void normalisesPath() {
        assertEquals("", SmbConfig.normalizePath(null));
        assertEquals("", SmbConfig.normalizePath("/"));
        assertEquals("vol2/电影", SmbConfig.normalizePath("/vol2/电影/"));
        assertEquals("vol2/电影", SmbConfig.normalizePath("\\vol2\\电影\\"));
    }

    @Test
    public void buildsDirectoryAndFileUrls() {
        SmbConfig config = new SmbConfig("192.168.1.4", "media",
                "/vol2/1000/应用/飞牛影视/", "user", "pass", "");
        assertEquals("smb://192.168.1.4/media/vol2/1000/应用/飞牛影视/",
                config.toSmbUrl(""));
        assertEquals("smb://192.168.1.4/media/vol2/1000/应用/飞牛影视/strm_movies/",
                config.toSmbUrl("strm_movies"));
        assertEquals("smb://192.168.1.4/media/vol2/1000/应用/飞牛影视/strm_movies/a.mkv",
                config.toFileUrl("strm_movies/a.mkv"));
    }

    @Test
    public void detectsIncompleteConfig() {
        assertFalse(new SmbConfig("", "media", "", "u", "p", "").isComplete());
        assertFalse(new SmbConfig("host", "", "", "u", "p", "").isComplete());
        assertFalse(new SmbConfig("host", "media", "", "", "p", "").isComplete());
        assertTrue(new SmbConfig("host", "media", "", "u", "p", "").isComplete());
    }

    @Test
    public void joinsRelativePaths() {
        assertEquals("a/b", SmbNasBrowser.joinPath("", "a/b"));
        assertEquals("a/b", SmbNasBrowser.joinPath("a", "b"));
        assertEquals("a/b", SmbNasBrowser.joinPath("/a/", "/b/"));
    }

    @Test
    public void derivesBaseNameForPosterMatching() {
        assertEquals("movie", SmbNasBrowser.baseName("movie.mkv"));
        assertEquals("movie", SmbNasBrowser.baseName("movie.jpg"));
        assertEquals("poster", SmbNasBrowser.baseName("poster.png"));
    }
}
