package com.ying.iptv.nas;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import java.io.Closeable;
import java.io.IOException;
import java.util.Properties;

import jcifs.CIFSContext;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.context.CIFSContextWrapper;
import jcifs.smb.NtlmPasswordAuthenticator;
import jcifs.smb.SmbRandomAccessFile;

/**
 * ExoPlayer 的 SMB 数据源：支持随机读，让 MKV/MP4 能拖动、能续播。
 * 一个实例对应一次 open，使用 SmbRandomAccessFile 以便 seek。
 */
@UnstableApi
public final class SmbDataSource implements DataSource {

    public static final String SCHEME = "smb";

    private final CIFSContext context;
    @Nullable private TransferListener listener;
    private SmbRandomAccessFile file;
    private Uri uri;
    private DataSpec dataSpec;
    private long bytesRemaining;
    private long position;
    private boolean opened;

    private SmbDataSource(CIFSContext context) {
        this.context = context;
    }

    @Override
    public void addTransferListener(TransferListener transferListener) {
        this.listener = transferListener;
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        // 同一个数据源被重复 open 时，先结束并关掉上一份文件，避免句柄与传输事件泄漏。
        if (opened) close();
        closeQuietly();
        this.uri = dataSpec.uri;
        this.dataSpec = dataSpec;
        try {
            jcifs.smb.SmbFile smbFile = new jcifs.smb.SmbFile(uri.toString(), context);
            file = new SmbRandomAccessFile(smbFile, "r");
            long length = file.length();
            long start = dataSpec.position;
            if (start > length) {
                closeQuietly();
                throw new IOException("起点超过文件长度");
            }
            file.seek(start);
            position = start;
            bytesRemaining = dataSpec.length != C.LENGTH_UNSET
                    ? dataSpec.length : length - start;
            opened = true;
            if (listener != null) listener.onTransferStart(this, dataSpec, true);
            return bytesRemaining;
        } catch (IOException e) {
            closeQuietly();
            throw e;
        } catch (Exception e) {
            closeQuietly();
            throw new IOException("SMB 打开失败: " + e.getMessage(), e);
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (!opened || file == null) throw new IOException("SMB 数据源未打开");
        if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT;
        try {
            int toRead = (int) Math.min(length, bytesRemaining);
            int read = file.read(buffer, offset, toRead);
            if (read <= 0) return C.RESULT_END_OF_INPUT;
            position += read;
            if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= read;
            if (listener != null) listener.onBytesTransferred(this, dataSpec, true, read);
            return read;
        } catch (Exception e) {
            throw new IOException("SMB 读取失败: " + e.getMessage(), e);
        }
    }

    @Nullable
    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public void close() {
        closeQuietly();
        uri = null;
        if (opened && listener != null) {
            listener.onTransferEnd(this, dataSpec, true);
        }
        dataSpec = null;
        opened = false;
    }

    private void closeQuietly() {
        if (file != null) {
            try {
                file.close();
            } catch (Exception ignored) {
            }
            file = null;
        }
    }

    /**
     * 工厂：构造时建一次 CIFSContext（账号会话）并复用，所有数据源共享它；
     * 播放器释放时调用 {@link #close()} 关闭会话，避免每次建源/重试都在 NAS 端堆积连接。
     */
    @UnstableApi
    public static final class Factory implements DataSource.Factory, Closeable {
        private final CIFSContext context;
        private boolean closed;

        public Factory(SmbConfig config) {
            try {
                Properties props = new Properties();
                props.setProperty("jcifs.smb.client.minVersion", "SMB210");
                props.setProperty("jcifs.smb.client.maxVersion", "SMB311");
                props.setProperty("jcifs.smb.client.responseTimeout", "30000");
                props.setProperty("jcifs.smb.client.connTimeout", "10000");
                props.setProperty("jcifs.smb.client.soTimeout", "30000");
                props.setProperty("jcifs.smb.client.dfs.disabled", "true");
                BaseContext base = new BaseContext(new PropertyConfiguration(props));
                NtlmPasswordAuthenticator auth = new NtlmPasswordAuthenticator(
                        config.domain, config.user, config.pass);
                this.context = new CIFSContextWrapper(base.withCredentials(auth));
            } catch (Exception e) {
                throw new IllegalStateException("SMB 初始化失败: " + e.getMessage(), e);
            }
        }

        @Override
        public DataSource createDataSource() {
            if (closed) throw new IllegalStateException("SMB 会话已关闭");
            return new SmbDataSource(context);
        }

        /** 关闭共享会话；数据源自身的 close() 只关文件，不能关这里复用的 context。 */
        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try {
                context.close();
            } catch (Exception ignored) {
            }
        }
    }
}
