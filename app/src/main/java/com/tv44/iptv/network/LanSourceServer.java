package com.tv44.iptv.network;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Tiny embedded HTTP server over LAN so users can scan a QR code on their phone
 * and paste/send IPTV M3U source links or direct stream URLs straight to the TV.
 */
public final class LanSourceServer {
    private static final int BASE_PORT = 8899;
    private static final int MAX_BODY_BYTES = 16 * 1024;

    public interface Listener {
        void onM3uSourceSubmitted(@NonNull String name, @NonNull String url);

        void onDirectStreamSubmitted(@NonNull String url);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Listener listener;
    @Nullable
    private ServerSocket serverSocket;
    @Nullable
    private Thread acceptThread;
    private volatile boolean running;
    private int boundPort = -1;

    public LanSourceServer(@NonNull Listener listener) {
        this.listener = listener;
    }

    /**
     * Starts listening on an available LAN port and returns the full URL (e.g., "http://192.168.1.5:8899"),
     * or null if no LAN IPv4 address or port could be bound.
     */
    @Nullable
    public String start() {
        stop();
        String ip = findLocalIpv4Address();
        if (ip == null) {
            return null;
        }
        ServerSocket sock = null;
        for (int p = BASE_PORT; p <= BASE_PORT + 12; p++) {
            try {
                sock = new ServerSocket(p);
                boundPort = p;
                break;
            } catch (IOException ignored) {
            }
        }
        if (sock == null) {
            return null;
        }
        serverSocket = sock;
        running = true;
        final ServerSocket activeSocket = sock;
        acceptThread = new Thread(() -> {
            while (running && !activeSocket.isClosed()) {
                try {
                    Socket client = activeSocket.accept();
                    handleClient(client);
                } catch (IOException ignored) {
                    if (!running) {
                        break;
                    }
                }
            }
        }, "TV4-LanServer");
        acceptThread.start();
        return "http://" + ip + ":" + boundPort;
    }

    public void stop() {
        running = false;
        ServerSocket sock = serverSocket;
        serverSocket = null;
        if (sock != null) {
            try {
                sock.close();
            } catch (IOException ignored) {
            }
        }
        Thread t = acceptThread;
        acceptThread = null;
        if (t != null) {
            t.interrupt();
        }
    }

    @Nullable
    public static String findLocalIpv4Address() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip != null && addr.isSiteLocalAddress()) {
                            return ip;
                        }
                        if (ip != null && fallback == null) {
                            fallback = ip;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private void handleClient(@NonNull Socket socket) {
        try {
            socket.setSoTimeout(5000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            String method = parts.length > 0 ? parts[0].toUpperCase(Locale.US) : "GET";
            String path = parts.length > 1 ? parts[1] : "/";

            int contentLength = 0;
            String header;
            while ((header = readLine(in)) != null && !header.isEmpty()) {
                int colon = header.indexOf(':');
                if (colon > 0) {
                    String k = header.substring(0, colon).trim().toLowerCase(Locale.US);
                    String v = header.substring(colon + 1).trim();
                    if ("content-length".equals(k)) {
                        try {
                            contentLength = Math.min(MAX_BODY_BYTES, Integer.parseInt(v));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }

            if ("POST".equals(method) && path.startsWith("/add")) {
                byte[] bodyBytes = readFixed(in, contentLength);
                Map<String, String> form = parseForm(new String(bodyBytes, StandardCharsets.UTF_8));
                String mode = form.get("mode");
                String name = form.containsKey("name") ? form.get("name").trim() : "";
                String url = form.containsKey("url") ? form.get("url").trim() : "";

                if (url.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://") || url.startsWith("rtsp://"))) {
                    sendHtml(out, buildPage("Link không hợp lệ. Vui lòng nhập link bắt đầu bằng http://, https:// hoặc rtsp://", true));
                } else if ("direct".equals(mode)) {
                    mainHandler.post(() -> listener.onDirectStreamSubmitted(url));
                    sendHtml(out, buildPage("Đã gửi link phát trực tiếp lên TV!", false));
                } else {
                    mainHandler.post(() -> listener.onM3uSourceSubmitted(name, url));
                    sendHtml(out, buildPage("Đã gửi nguồn IPTV lên TV và đang tải danh sách kênh!", false));
                }
            } else {
                sendHtml(out, buildPage(null, false));
            }
        } catch (Exception ignored) {
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    @NonNull
    public static Map<String, String> parseForm(@NonNull String body) {
        Map<String, String> map = new HashMap<>();
        if (body.isEmpty()) {
            return map;
        }
        String[] pairs = body.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = urlDecode(pair.substring(0, eq));
                String v = urlDecode(pair.substring(eq + 1));
                map.put(k, v);
            }
        }
        return map;
    }

    @NonNull
    private static String urlDecode(@NonNull String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    @Nullable
    private static String readLine(@NonNull InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                baos.write(b);
            }
            if (baos.size() > 4096) {
                break;
            }
        }
        if (b == -1 && baos.size() == 0) {
            return null;
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    @NonNull
    private static byte[] readFixed(@NonNull InputStream in, int length) throws IOException {
        if (length <= 0) {
            return new byte[0];
        }
        byte[] buf = new byte[length];
        int offset = 0;
        while (offset < length) {
            int n = in.read(buf, offset, length - offset);
            if (n == -1) {
                break;
            }
            offset += n;
        }
        if (offset < length) {
            byte[] trimmed = new byte[offset];
            System.arraycopy(buf, 0, trimmed, 0, offset);
            return trimmed;
        }
        return buf;
    }

    private static void sendHtml(@NonNull OutputStream out, @NonNull String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/html; charset=UTF-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    @NonNull
    private static String buildPage(@Nullable String bannerMsg, boolean isError) {
        String banner = "";
        if (bannerMsg != null && !bannerMsg.isEmpty()) {
            String bg = isError ? "#5c1f24" : "#15473c";
            String border = isError ? "#ff7b72" : "#4ae6c0";
            banner = "<div style='padding:12px;border-radius:10px;margin-bottom:14px;background:" + bg
                    + ";border:1px solid " + border + ";font-weight:bold'>" + bannerMsg + "</div>";
        }
        return "<!DOCTYPE html><html lang='vi'><head><meta charset='UTF-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>TV4 IPTV — Gửi link lên TV</title>"
                + "<style>"
                + "body{margin:0;padding:20px;font-family:sans-serif;background:#0a1424;color:#f5faff}"
                + ".card{max-width:480px;margin:0 auto;padding:20px;border-radius:16px;"
                + "background:#121e30;border:1px solid #2b4263}"
                + "h2{margin:0 0 6px;color:#4ae6c0}p{margin:0 0 16px;color:#9fb4ca;font-size:14px}"
                + "label{display:block;margin:10px 0 6px;font-size:13px;color:#c9d8e8}"
                + "input,select{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;"
                + "border:1px solid #355075;background:#09111e;color:#fff;font-size:15px}"
                + "button{width:100%;margin-top:16px;padding:13px;border:0;border-radius:10px;"
                + "background:#1f6feb;color:#fff;font-size:16px;font-weight:bold;cursor:pointer}"
                + "</style></head><body><div class='card'>"
                + "<h2>TV4 IPTV</h2>"
                + "<p>Dán link playlist M3U hoặc link kênh trực tiếp để gửi thẳng lên TV.</p>"
                + banner
                + "<form method='POST' action='/add'>"
                + "<label>Chế độ</label>"
                + "<select name='mode'><option value='m3u'>Thêm nguồn Playlist M3U</option>"
                + "<option value='direct'>Phát link stream trực tiếp</option></select>"
                + "<label>Tên nguồn (tùy chọn)</label>"
                + "<input name='name' placeholder='VD: VTV / Bóng đá / Phim'>"
                + "<label>Đường dẫn (URL)</label>"
                + "<input name='url' type='url' required placeholder='https://...'>"
                + "<button type='submit'>Gửi lên TV ngay</button>"
                + "</form></div></body></html>";
    }
}
