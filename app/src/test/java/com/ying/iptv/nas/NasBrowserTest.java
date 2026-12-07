package com.ying.iptv.nas;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class NasBrowserTest {

    /** 内存 mock，验证 UI 数据准备逻辑不依赖真实 SMB。 */
    static final class MockBrowser implements NasBrowser {
        final List<NasEntry> entries;
        final String text;

        MockBrowser(List<NasEntry> entries, String text) {
            this.entries = entries;
            this.text = text;
        }

        @Override
        public List<NasEntry> list(String path) {
            List<NasEntry> out = new ArrayList<>();
            for (NasEntry e : entries) {
                if (parentOf(e.path).equals(path)) out.add(e);
            }
            return out;
        }

        @Override
        public String readText(String path) {
            return text;
        }

        @Override
        public InputStream openRead(String path) {
            return new ByteArrayInputStream(new byte[0]);
        }
    }

    private static String parentOf(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i);
    }

    @Test
    public void mockBrowserListsOnlyCurrentDirectory() throws IOException {
        List<NasEntry> all = Arrays.asList(
                new NasEntry("电影A", "电影A", NasEntry.TYPE_DIR, 0, null, "电影A"),
                new NasEntry("电影A.mkv", "电影A/电影A.mkv", NasEntry.TYPE_VIDEO,
                        1024L, "电影A/poster.jpg", "电影A"),
                new NasEntry("电影B.strm", "电影B.strm", NasEntry.TYPE_STRM,
                        0, null, "电影B"),
                new NasEntry("note.txt", "note.txt", NasEntry.TYPE_OTHER, 0, null, "note"));
        NasBrowser browser = new MockBrowser(all, "http://host/movie.mkv");

        List<NasEntry> root = browser.list("");
        assertEquals(3, root.size()); // 真实 SmbNasBrowser 会过滤 .txt，mock 保留用于验证类型识别
        assertTrue(root.get(0).isDir());
        assertEquals(NasEntry.TYPE_OTHER, root.get(2).type);

        List<NasEntry> child = browser.list("电影A");
        assertEquals(1, child.size());
        assertEquals("电影A", child.get(0).title);
        assertEquals("电影A/poster.jpg", child.get(0).posterPath);
        assertEquals("http://host/movie.mkv", StrmParser.parseUrl(browser.readText("电影B.strm")));
    }

    @Test
    public void emptyDirectoryReturnsEmptyList() throws IOException {
        NasBrowser browser = new MockBrowser(Collections.emptyList(), "");
        assertEquals(0, browser.list("").size());
    }

    @Test
    public void entryTypePrefersDirectory() {
        assertEquals(NasEntry.TYPE_DIR, NasEntry.typeOf("movie.mkv", true));
        assertEquals(NasEntry.TYPE_VIDEO, NasEntry.typeOf("movie.mkv", false));
        assertEquals(NasEntry.TYPE_STRM, NasEntry.typeOf("movie.strm", false));
        assertEquals(NasEntry.TYPE_OTHER, NasEntry.typeOf("poster.jpg", false));
    }

    @Test
    public void strmEntryHasNoSizeAndKeepsTitle() {
        NasEntry entry = new NasEntry("星际穿越.strm", "星际穿越.strm",
                NasEntry.TYPE_STRM, 0, null, "星际穿越");
        assertEquals("星际穿越", entry.title);
        assertEquals(0L, entry.sizeBytes);
        assertTrue(entry.isPlayable());
    }
}
