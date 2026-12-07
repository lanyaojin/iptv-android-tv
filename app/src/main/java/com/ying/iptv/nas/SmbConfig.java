package com.ying.iptv.nas;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * SMB 连接配置：地址、共享名、目录、账号密码。
 * 密码只保存在本机 SharedPreferences，不写日志、不上报、不硬编码到构建里。
 */
public final class SmbConfig {

    private static final String FILE = "nas_smb";
    private static final String KEY_HOST = "host";
    private static final String KEY_SHARE = "share";
    private static final String KEY_PATH = "path";
    private static final String KEY_USER = "user";
    private static final String KEY_PASS = "pass";
    private static final String KEY_DOMAIN = "domain";

    public final String host;
    public final String share;
    public final String path;
    public final String user;
    public final String pass;
    public final String domain;

    public SmbConfig(String host, String share, String path,
                     String user, String pass, String domain) {
        this.host = host == null ? "" : host.trim();
        this.share = share == null ? "" : share.trim();
        this.path = normalizePath(path);
        this.user = user == null ? "" : user.trim();
        this.pass = pass == null ? "" : pass;
        this.domain = domain == null ? "" : domain.trim();
    }

    /** 目录规范成「不以 / 开头、不以 / 结尾」；根目录为空串。 */
    public static String normalizePath(String path) {
        if (path == null) return "";
        String p = path.trim().replace('\\', '/');
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    /** 拼出 smb://host/share[/path][/child]/，目录型 URL 以 / 结尾。 */
    public String toSmbUrl(String childPath) {
        return buildUrl(childPath, true);
    }

    /** 文件型 URL 不带结尾 /，供 SmbRandomAccessFile / SmbDataSource 使用。 */
    public String toFileUrl(String childPath) {
        return buildUrl(childPath, false);
    }

    private String buildUrl(String childPath, boolean trailingSlash) {
        StringBuilder sb = new StringBuilder("smb://").append(host).append('/').append(share);
        if (!path.isEmpty()) sb.append('/').append(path);
        String child = normalizePath(childPath);
        if (!child.isEmpty()) sb.append('/').append(child);
        if (trailingSlash) sb.append('/');
        return sb.toString();
    }

    public String displayPath() {
        StringBuilder sb = new StringBuilder("//").append(host).append('/').append(share);
        if (!path.isEmpty()) sb.append('/').append(path);
        return sb.toString();
    }

    public boolean isComplete() {
        return !host.isEmpty() && !share.isEmpty() && !user.isEmpty() && !pass.isEmpty();
    }

    public static SmbConfig load(Context context) {
        SharedPreferences sp = context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
        return new SmbConfig(
                sp.getString(KEY_HOST, ""),
                sp.getString(KEY_SHARE, ""),
                sp.getString(KEY_PATH, ""),
                sp.getString(KEY_USER, ""),
                sp.getString(KEY_PASS, ""),
                sp.getString(KEY_DOMAIN, ""));
    }

    public static void save(Context context, SmbConfig config) {
        context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_HOST, config.host)
                .putString(KEY_SHARE, config.share)
                .putString(KEY_PATH, config.path)
                .putString(KEY_USER, config.user)
                .putString(KEY_PASS, config.pass)
                .putString(KEY_DOMAIN, config.domain)
                .apply();
    }
}
