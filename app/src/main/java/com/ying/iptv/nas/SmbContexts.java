package com.ying.iptv.nas;

import android.util.Log;

import java.io.IOException;
import java.util.Properties;

import jcifs.CIFSContext;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.context.CIFSContextWrapper;
import jcifs.smb.NtlmPasswordAuthenticator;

/**
 * jcifs-ng 上下文统一构造（浏览与播放共用一份参数，避免两处不一致）。
 *
 * Android 注意事项：
 * - 构造必须在后台线程：jcifs 的 NameServiceClientImpl 初始化会调
 *   InetAddress.getLocalHost() 做 DNS 查询，主线程构造直接抛
 *   NetworkOnMainThreadException（其 message 为 null，界面只剩
 *   「SMB 初始化失败:null」，2026-12-10 电视实测根因）。这里统一
 *   把构造放到工作线程并 join，浏览/播放两个调用方都不用改线程模型。
 * - jcifs 默认 OEM 编码 Cp850 在部分 Android 上不受支持，initDefaults 会抛
 *   CIFSException；本应用强制 SMB2+（Unicode），显式指定 UTF-8 绕开。
 * - 空域传 null 而非空串：空串会进 NTLM 协商的域字段，部分 NAS 拒绝。
 * - 构造失败必须带异常类名与 cause 链：只报 e.getMessage() 时 NPE 等
 *   异常 message 为 null，界面上只剩「初始化失败:null」无法定位。
 */
final class SmbContexts {

    private static final String TAG = "SmbNas";

    private SmbContexts() {
    }

    static CIFSContext create(SmbConfig config, int responseTimeoutMs) throws IOException {
        // 主线程调用时切到工作线程构造，避免 NetworkOnMainThreadException。
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            final CIFSContext[] result = new CIFSContext[1];
            final IOException[] failure = new IOException[1];
            Thread worker = new Thread(() -> {
                try {
                    result[0] = createOnWorker(config, responseTimeoutMs);
                } catch (IOException e) {
                    failure[0] = e;
                }
            }, "smb-init");
            worker.start();
            try {
                worker.join(20000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("SMB 初始化被中断", e);
            }
            if (failure[0] != null) throw failure[0];
            if (result[0] == null) throw new IOException("SMB 初始化超时");
            return result[0];
        }
        return createOnWorker(config, responseTimeoutMs);
    }

    private static CIFSContext createOnWorker(SmbConfig config, int responseTimeoutMs)
            throws IOException {
        try {
            Properties props = new Properties();
            props.setProperty("jcifs.encoding", "UTF-8");
            props.setProperty("jcifs.smb.client.minVersion", "SMB210");
            props.setProperty("jcifs.smb.client.maxVersion", "SMB311");
            props.setProperty("jcifs.smb.client.useSMB2Negotiation", "true");
            props.setProperty("jcifs.smb.client.responseTimeout",
                    String.valueOf(responseTimeoutMs));
            props.setProperty("jcifs.smb.client.connTimeout", "10000");
            props.setProperty("jcifs.smb.client.soTimeout",
                    String.valueOf(Math.max(responseTimeoutMs, 20000)));
            // 目录列出时使用 DFS 之外的普通共享
            props.setProperty("jcifs.smb.client.dfs.disabled", "true");
            BaseContext base = new BaseContext(new PropertyConfiguration(props));
            String domain = config.domain == null || config.domain.isEmpty()
                    ? null : config.domain;
            NtlmPasswordAuthenticator auth = new NtlmPasswordAuthenticator(
                    domain, config.user, config.pass);
            return new CIFSContextWrapper(base.withCredentials(auth));
        } catch (Throwable e) {
            // 含 Error（如 NoClassDefFoundError）：统一转成带类名/cause 的 IOException，
            // 并打完整堆栈到 logcat（不含密码）。
            Log.e(TAG, "SMB 初始化失败 host=" + config.host + " share=" + config.share
                    + " user=" + config.user, e);
            throw new IOException("SMB 初始化失败: " + describe(e), e);
        }
    }

    /** 异常类名 + message + cause 链，message 为 null 时也不丢信息。 */
    static String describe(Throwable e) {
        StringBuilder sb = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (sb.length() > 0) sb.append(" <- ");
            sb.append(t.getClass().getSimpleName());
            String m = t.getMessage();
            if (m != null && !m.isEmpty()) sb.append(": ").append(m);
            if (t.getCause() == t) break;
        }
        return sb.toString();
    }
}
