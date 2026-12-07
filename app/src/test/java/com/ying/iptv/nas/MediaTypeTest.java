package com.ying.iptv.nas;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MediaTypeTest {

    @Test
    public void recognisesVideoAndStrm() {
        assertTrue(MediaType.isVideo("Movie.2024.1080p.MKV"));
        assertTrue(MediaType.isVideo("/vol2/电影/abc.mp4"));
        assertFalse(MediaType.isVideo("movie.strm"));
        assertTrue(MediaType.isStrm("movie.strm"));
        assertTrue(MediaType.isStrm("movie.STRM"));
        assertFalse(MediaType.isStrm("movie.mp4"));
    }

    @Test
    public void recognisesPosterImages() {
        assertTrue(MediaType.isImage("poster.jpg"));
        assertTrue(MediaType.isImage("a.PNG"));
        assertFalse(MediaType.isImage("a.mp4"));
    }

    @Test
    public void ignoresNonMediaFiles() {
        assertFalse(MediaType.isPlayable("readme.txt"));
        assertFalse(MediaType.isPlayable("poster.jpg"));
        assertTrue(MediaType.isPlayable("movie.mkv"));
        assertTrue(MediaType.isPlayable("movie.strm"));
    }

    @Test
    public void extensionHandlesDotsAndNoExtension() {
        assertEquals("mkv", MediaType.extensionOf("a.b.mkv"));
        assertEquals("", MediaType.extensionOf("README"));
        assertEquals("", MediaType.extensionOf("a."));
    }
}
