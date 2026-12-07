package com.ying.iptv.nas;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** NAS 访问抽象：真实实现走 SMB（jcifs），测试可用内存 mock。 */
public interface NasBrowser {

    /** 列出某目录下的条目（文件夹在前，文件按名称排序）。path 为空表示根目录。 */
    List<NasEntry> list(String path) throws IOException;

    /** 读取小文本文件的全部内容（用于 .strm / nfo）。 */
    String readText(String path) throws IOException;

    /** 打开文件输入流（用于海报等小文件）。 */
    InputStream openRead(String path) throws IOException;
}
