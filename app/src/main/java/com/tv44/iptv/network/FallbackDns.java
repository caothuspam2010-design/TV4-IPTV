package com.tv44.iptv.network;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

import okhttp3.Dns;

/**
 * Hybrid DNS resolver: uses system DNS first, then falls back to DNS-over-HTTPS
 * (Cloudflare 1.1.1.1 and Google 8.8.8.8 by IP) when ISP DNS blocks or fails to resolve
 * an IPTV domain, with an in-memory TTL cache.
 */
public final class FallbackDns implements Dns {
    private static final long CACHE_TTL_MS = 10 * 60 * 1000L;
    private static final int DOH_TIMEOUT_MS = 4500;
    private static final String[] DOH_ENDPOINTS = {
            "https://1.1.1.1/dns-query?name=%s&type=A",
            "https://8.8.8.8/resolve?name=%s&type=A"
    };

    private static final class CacheEntry {
        final List<InetAddress> addresses;
        final long expiresAtMs;

        CacheEntry(List<InetAddress> addresses, long expiresAtMs) {
            this.addresses = addresses;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();

    @NonNull
    @Override
    public List<InetAddress> lookup(@NonNull String hostname) throws UnknownHostException {
        String key = hostname.trim().toLowerCase(Locale.US);
        if (key.isEmpty()) {
            throw new UnknownHostException("Empty hostname");
        }
        if (isIpLiteral(key)) {
            return Collections.singletonList(InetAddress.getByName(key));
        }

        CacheEntry cached = cache.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && now < cached.expiresAtMs && !cached.addresses.isEmpty()) {
            return cached.addresses;
        }

        UnknownHostException systemError = null;
        try {
            List<InetAddress> sys = Dns.SYSTEM.lookup(hostname);
            if (!sys.isEmpty()) {
                cache.put(key, new CacheEntry(sys, now + CACHE_TTL_MS));
                return sys;
            }
        } catch (UnknownHostException e) {
            systemError = e;
        }

        List<InetAddress> doh = resolveViaDoH(key);
        if (!doh.isEmpty()) {
            cache.put(key, new CacheEntry(doh, now + CACHE_TTL_MS));
            return doh;
        }

        if (cached != null && !cached.addresses.isEmpty()) {
            return cached.addresses;
        }
        if (systemError != null) {
            throw systemError;
        }
        throw new UnknownHostException("Unable to resolve host: " + hostname);
    }

    @NonNull
    private List<InetAddress> resolveViaDoH(@NonNull String hostname) {
        for (String template : DOH_ENDPOINTS) {
            HttpURLConnection conn = null;
            try {
                String encoded = URLEncoder.encode(hostname, "UTF-8");
                URL url = new URL(String.format(Locale.US, template, encoded));
                conn = (HttpURLConnection) url.openConnection();
                Tls12SocketFactory.applyTo(conn);
                conn.setConnectTimeout(DOH_TIMEOUT_MS);
                conn.setReadTimeout(DOH_TIMEOUT_MS);
                conn.setUseCaches(false);
                conn.setRequestProperty("Accept", "application/dns-json");
                conn.connect();
                if (conn.getResponseCode() != 200) {
                    continue;
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
                byte[] buf = new byte[1024];
                int n;
                try (InputStream is = conn.getInputStream()) {
                    while ((n = is.read(buf)) != -1) {
                        baos.write(buf, 0, n);
                        if (baos.size() > 16 * 1024) {
                            break;
                        }
                    }
                }
                String json = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                List<InetAddress> parsed = parseDohJsonAddresses(json);
                if (!parsed.isEmpty()) {
                    return parsed;
                }
            } catch (Exception ignored) {
                // Try next DoH endpoint
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return Collections.emptyList();
    }

    @NonNull
    static List<InetAddress> parseDohJsonAddresses(@NonNull String jsonText) {
        List<InetAddress> result = new ArrayList<>();
        try {
            JSONObject obj = new JSONObject(jsonText);
            JSONArray answers = obj.optJSONArray("Answer");
            if (answers == null) {
                return result;
            }
            for (int i = 0; i < answers.length(); i++) {
                JSONObject ans = answers.optJSONObject(i);
                if (ans == null) {
                    continue;
                }
                // DNS type 1 = A (IPv4), type 28 = AAAA (IPv6)
                int type = ans.optInt("type", -1);
                String data = ans.optString("data", "").trim();
                if ((type == 1 || type == 28) && isIpLiteral(data)) {
                    try {
                        result.add(InetAddress.getByName(data));
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    static boolean isIpLiteral(@NonNull String host) {
        if (host.isEmpty()) {
            return false;
        }
        if (host.contains(":")) {
            return true; // IPv6 literal
        }
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) {
                return false;
            }
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            int val = Integer.parseInt(p);
            if (val < 0 || val > 255) {
                return false;
            }
        }
        return true;
    }
}
