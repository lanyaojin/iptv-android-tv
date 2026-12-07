package com.ying.iptv.nas;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import jcifs.CIFSContext;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.context.CIFSContextWrapper;
import jcifs.smb.NtlmPasswordAuthenticator;
import jcifs.smb.SmbFile;

/** jcifs-ng 实现的 SMB 浏览。所有调用都在后台线程执行；离开 NAS 栏目需 close() 释放会话。 */
public final class SmbNasBrowser implements NasBrowser, Closeable {

    private final SmbConfig config;
    private final CIFSContext context;
    private volatile boolean closed;

    public SmbNasBrowser(SmbConfig config) throws IOException {
        this.config = config;
        try {
            Properties props = new Properties();
            props.setProperty("jcifs.smb.client.minVersion", "SMB210");
            props.setProperty("jcifs.smb.client.maxVersion", "SMB311");
            props.setProperty("jcifs.smb.client.responseTimeout", "15000");
            props.setProperty("jcifs.smb.client.connTimeout", "10000");
            props.setProperty("jcifs.smb.client.soTimeout", "20000");
            // 目录列出时使用 DFS 之外的普通共享
            props.setProperty("jcifs.smb.client.dfs.disabled", "true");
            PropertyConfiguration pc = new PropertyConfiguration(props);
            BaseContext base = new BaseContext(pc);
            NtlmPasswordAuthenticator auth = new NtlmPasswordAuthenticator(
                    config.domain, config.user, config.pass);
            this.context = new CIFSContextWrapper(base.withCredentials(auth));
        } catch (Exception e) {
            throw new IOException("SMB 初始化失败: " + e.getMessage(), e);
        }
    }

    /** 关闭账号会话；可重复调用。 */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            context.close();
        } catch (Exception ignored) {
        }
    }

    @Override
    public List<NasEntry> list(String path) throws IOException {
        if (closed) throw new IOException("SMB 会话已关闭");
        String url = config.toSmbUrl(path);
        SmbFile dir = new SmbFile(url, context);
        if (!dir.exists()) {
            throw new IOException("目录不存在：" + config.displayPath() + "/" + path);
        }
        if (!dir.isDirectory()) {
            throw new IOException("不是目录：" + path);
        }
        SmbFile[] children;
        try {
            children = dir.listFiles();
        } catch (Exception e) {
            throw new IOException("列出目录失败：" + e.getMessage(), e);
        }
        List<NasEntry> out = new ArrayList<>();
        Map<String, String> imageByBase = new HashMap<>();
        // 第一遍：收集同名图片（poster/folder 也算）
        for (SmbFile f : children) {
            String n = stripTrailingSlash(f.getName());
            if (MediaType.isImage(n)) {
                String base = baseName(n).toLowerCase();
                imageByBase.put(base, joinPath(path, n));
            }
        }
        // 第二遍：构造条目
        for (SmbFile f : children) {
            String n = stripTrailingSlash(f.getName());
            boolean isDir = safeIsDirectory(f);
            int type = NasEntry.typeOf(n, isDir);
            if (type == NasEntry.TYPE_OTHER) continue; // 跳过图片/其它杂项
            String rel = joinPath(path, n);
            String poster = null;
            if (!isDir) {
                String base = baseName(n).toLowerCase();
                poster = imageByBase.get(base);
                if (poster == null) poster = imageByBase.get("poster");
                if (poster == null) poster = imageByBase.get("folder");
            }
            long size = 0L;
            if (!isDir) {
                try {
                    size = f.length();
                } catch (Exception ignored) {
                }
            }
            String title = isDir ? n : TitleCleaner.clean(n);
            out.add(new NasEntry(n, rel, type, size, poster, title));
        }
        Collections.sort(out, new Comparator<NasEntry>() {
            @Override
            public int compare(NasEntry a, NasEntry b) {
                if (a.isDir() != b.isDir()) return a.isDir() ? -1 : 1;
                return a.title.compareToIgnoreCase(b.title);
            }
        });
        return out;
    }

    @Override
    public String readText(String path) throws IOException {
        try (InputStream in = openRead(path)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            // .strm / nfo 都很小，限制 1MB 防止误读大文件
            int total = 0;
            while ((n = in.read(buf)) >= 0) {
                bos.write(buf, 0, n);
                total += n;
                if (total > 1024 * 1024) break;
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    @Override
    public InputStream openRead(String path) throws IOException {
        if (closed) throw new IOException("SMB 会话已关闭");
        SmbFile file = new SmbFile(config.toSmbUrl(path), context);
        return file.getInputStream();
    }

    /** 供 DataSource 使用的底层上下文。 */
    public CIFSContext context() {
        return context;
    }

    public SmbConfig config() {
        return config;
    }

    private static String stripTrailingSlash(String name) {
        if (name == null) return "";
        String n = name;
        while (n.endsWith("/")) n = n.substring(0, n.length() - 1);
        return n;
    }

    private static boolean safeIsDirectory(SmbFile f) {
        try {
            return f.isDirectory();
        } catch (Exception e) {
            return f.getName().endsWith("/");
        }
    }

    static String joinPath(String parent, String child) {
        String p = SmbConfig.normalizePath(parent);
        String c = SmbConfig.normalizePath(child);
        if (p.isEmpty()) return c;
        if (c.isEmpty()) return p;
        return p + "/" + c;
    }

    static String baseName(String fileName) {
        String n = stripTrailingSlash(fileName);
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }
}
