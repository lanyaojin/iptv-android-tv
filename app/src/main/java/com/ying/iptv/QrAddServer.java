package com.ying.iptv;

import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 扫码添加：电视显示二维码，手机扫码打开本服务网页，输入源名称/地址提交。
 * 仅局域网、带随机 token、提交成功或对话框关闭即停。
 */
public class QrAddServer {
    public interface Listener {
        void onSubmit(String name, String url);
    }

    private static final String TAG = "QrAddServer";
    private final int port;
    private final String token;
    private final Listener listener;
    private ServerSocket server;
    private Thread thread;
    private volatile boolean running;

    public QrAddServer(int port, Listener listener) {
        this.port = port;
        this.listener = listener;
        byte[] b = new byte[8];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        this.token = sb.toString();
    }

    public String url() {
        return "http://" + lanIp() + ":" + port + "/?t=" + token;
    }

    public static String lanIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "lanIp", e);
        }
        return "127.0.0.1";
    }

    public void start() {
        running = true;
        thread = new Thread(() -> {
            try {
                server = new ServerSocket(port);
                while (running) {
                    Socket s = server.accept();
                    new Thread(() -> handle(s)).start();
                }
            } catch (IOException e) {
                if (running) Log.w(TAG, "server", e);
            }
        }, "qr-add-server");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {}
    }

    private void handle(Socket s) {
        try (Socket socket = s) {
            socket.setSoTimeout(10000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) return;
            String[] parts = line.split(" ");
            String method = parts.length > 0 ? parts[0] : "";
            String path = parts.length > 1 ? parts[1] : "/";
            int len = 0;
            String h;
            while ((h = in.readLine()) != null && !h.isEmpty()) {
                if (h.toLowerCase().startsWith("content-length:")) {
                    len = Integer.parseInt(h.substring(15).trim());
                }
            }
            if (!path.contains("t=" + token)) {
                respond(socket, 403, page("链接已失效", "请在电视上重新打开扫码添加。"));
                return;
            }
            if ("POST".equals(method)) {
                char[] buf = new char[len];
                int read = 0;
                while (read < len) {
                    int n = in.read(buf, read, len - read);
                    if (n < 0) break;
                    read += n;
                }
                Map<String, String> form = parseForm(new String(buf, 0, read));
                String name = form.getOrDefault("name", "").trim();
                String url = form.getOrDefault("url", "").trim();
                if (!(url.startsWith("http://") || url.startsWith("https://"))) {
                    respond(socket, 400, page("地址无效", "请输入 http/https 开头的 M3U/M3U8 地址，返回重试。"));
                    return;
                }
                respond(socket, 200, page("添加成功", "已提交到电视，可以关闭本页。"));
                listener.onSubmit(name, url);
            } else {
                respond(socket, 200, formPage());
            }
        } catch (Exception e) {
            Log.w(TAG, "handle", e);
        }
    }

    private Map<String, String> parseForm(String body) throws IOException {
        Map<String, String> map = new HashMap<>();
        for (String pair : body.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0) {
                map.put(URLDecoder.decode(pair.substring(0, i), "UTF-8"),
                        URLDecoder.decode(pair.substring(i + 1), "UTF-8"));
            }
        }
        return map;
    }

    private void respond(Socket s, int code, String html) throws IOException {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        OutputStream out = s.getOutputStream();
        String head = "HTTP/1.1 " + code + " OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private String formPage() {
        return "<!doctype html><html lang=zh><head><meta charset=utf-8>"
                + "<meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>添加直播源</title><style>body{font-family:sans-serif;margin:24px;background:#10151d;color:#f2f5f9}"
                + "input{width:100%;box-sizing:border-box;padding:14px;margin:8px 0 18px;font-size:17px;border-radius:10px;border:1px solid #445}"
                + "button{width:100%;padding:15px;font-size:18px;border:0;border-radius:10px;background:#1976d2;color:#fff}</style></head><body>"
                + "<h2>添加直播源</h2><form method=post action='/?t=" + token + "'>"
                + "<label>名称</label><input name=name placeholder='例如 网络源'>"
                + "<label>地址（M3U/M3U8）</label><input name=url required inputmode=url placeholder='https://...'>"
                + "<button type=submit>提交到电视</button></form></body></html>";
    }

    private String page(String title, String msg) {
        return "<!doctype html><html lang=zh><head><meta charset=utf-8>"
                + "<meta name=viewport content='width=device-width,initial-scale=1'><title>" + title
                + "</title><style>body{font-family:sans-serif;margin:32px;text-align:center}</style></head><body><h2>"
                + title + "</h2><p>" + msg + "</p></body></html>";
    }
}
