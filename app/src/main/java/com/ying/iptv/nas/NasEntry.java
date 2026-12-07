package com.ying.iptv.nas;

/** NAS 目录条目：文件夹或文件（视频 / .strm / 图片）。 */
public final class NasEntry {

    public static final int TYPE_DIR = 0;
    public static final int TYPE_VIDEO = 1;
    public static final int TYPE_STRM = 2;
    public static final int TYPE_OTHER = 3;

    /** 文件名（不含路径）。 */
    public final String name;
    /** 相对 NAS 根目录的路径（用 / 分隔，不以 / 开头结尾）。 */
    public final String path;
    public final int type;
    /** 文件大小（字节），目录为 0。 */
    public final long sizeBytes;
    /** 同名海报的相对路径，可为 null。 */
    public final String posterPath;
    /** 展示标题（已清洗）。 */
    public final String title;

    public NasEntry(String name, String path, int type, long sizeBytes,
                    String posterPath, String title) {
        this.name = name == null ? "" : name;
        this.path = path == null ? "" : path;
        this.type = type;
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.posterPath = posterPath;
        this.title = title == null || title.isEmpty() ? this.name : title;
    }

    public boolean isDir() {
        return type == TYPE_DIR;
    }

    public boolean isPlayable() {
        return type == TYPE_VIDEO || type == TYPE_STRM;
    }

    public static int typeOf(String name, boolean dir) {
        if (dir) return TYPE_DIR;
        if (MediaType.isStrm(name)) return TYPE_STRM;
        if (MediaType.isVideo(name)) return TYPE_VIDEO;
        return TYPE_OTHER;
    }
}
