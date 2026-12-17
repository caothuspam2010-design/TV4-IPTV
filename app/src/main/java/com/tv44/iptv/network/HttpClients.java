package com.tv44.iptv.network;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.X509TrustManager;

import okhttp3.ConnectionSpec;
import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

/**
 * Shared OkHttp 3.12 client (API 19 compatible) configured with FallbackDns (DoH),
 * Conscrypt + Mozilla CA TrustBundle, cross-protocol redirects, and in-memory cookies.
 */
public final class HttpClients {
    private static volatile OkHttpClient sharedClient;

    private HttpClients() {
    }

    @NonNull
    public static OkHttpClient getSharedClient() {
        OkHttpClient local = sharedClient;
        if (local == null) {
            synchronized (HttpClients.class) {
                local = sharedClient;
                if (local == null) {
                    local = buildClient();
                    sharedClient = local;
                }
            }
        }
        return local;
    }

    @NonNull
    private static OkHttpClient buildClient() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .dns(new FallbackDns())
                .cookieJar(new MemoryCookieJar())
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .connectionSpecs(Arrays.asList(
                        ConnectionSpec.MODERN_TLS,
                        ConnectionSpec.COMPATIBLE_TLS,
                        ConnectionSpec.CLEARTEXT));

        SSLSocketFactory sf = Tls12SocketFactory.getInstalledFactory();
        X509TrustManager tm = Tls12SocketFactory.getInstalledTrustManager();
        if (sf != null && tm != null) {
            builder.sslSocketFactory(sf, tm);
        }
        return builder.build();
    }

    private static final class MemoryCookieJar implements CookieJar {
        private final Map<String, List<Cookie>> store = new ConcurrentHashMap<>();

        @Override
        public void saveFromResponse(@NonNull HttpUrl url, @NonNull List<Cookie> cookies) {
            if (cookies.isEmpty()) {
                return;
            }
            String host = url.host();
            List<Cookie> existing = store.get(host);
            List<Cookie> merged = existing != null ? new ArrayList<>(existing) : new ArrayList<>();
            for (Cookie incoming : cookies) {
                for (int i = merged.size() - 1; i >= 0; i--) {
                    if (merged.get(i).name().equals(incoming.name())) {
                        merged.remove(i);
                    }
                }
                if (incoming.expiresAt() > System.currentTimeMillis()) {
                    merged.add(incoming);
                }
            }
            store.put(host, merged);
        }

        @NonNull
        @Override
        public List<Cookie> loadForRequest(@NonNull HttpUrl url) {
            List<Cookie> list = store.get(url.host());
            if (list == null || list.isEmpty()) {
                return Collections.emptyList();
            }
            long now = System.currentTimeMillis();
            List<Cookie> valid = new ArrayList<>();
            for (Cookie c : list) {
                if (c.expiresAt() > now && c.matches(url)) {
                    valid.add(c);
                }
            }
            return valid;
        }
    }
}
