package com.tv44.iptv.network;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tv44.iptv.BuildConfig;
import com.tv44.iptv.model.Channel;
import com.tv44.iptv.parser.M3uParser;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

public final class PlaylistRepository {
    public static final int MAX_PLAYLIST_BYTES = 15 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final String USER_AGENT = "TV4IPTV/" + BuildConfig.VERSION_NAME + " (Android)";

    public interface Callback {
        void onSuccess(@NonNull String playlistUrl, @NonNull List<Channel> channels);

        void onError(@NonNull String playlistUrl, @NonNull ErrorType type, @Nullable String detail);
    }

    public enum ErrorType {
        CANCELLED,
        TOO_LARGE,
        EMPTY,
        HTTP,
        FAILED
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile AtomicBoolean currentCancelFlag;
    private volatile Future<?> currentFuture;

    public void loadPlaylist(@NonNull String playlistUrl, @NonNull Callback callback) {
        cancel();
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        currentCancelFlag = cancelFlag;

        currentFuture = executor.submit(() -> {
            HttpURLConnection connection = null;
            try {
                connection = openWithRedirects(playlistUrl, cancelFlag);
                int responseCode = connection.getResponseCode();
                if (responseCode < 200 || responseCode >= 300) {
                    postError(callback, playlistUrl, ErrorType.HTTP, String.valueOf(responseCode), cancelFlag);
                    return;
                }

                List<Channel> parsed;
                try (InputStream raw = connection.getInputStream();
                     LimitedInputStream limited = new LimitedInputStream(raw, MAX_PLAYLIST_BYTES);
                     BufferedReader reader = new BufferedReader(
                             new InputStreamReader(limited, StandardCharsets.UTF_8), 16 * 1024)) {
                    parsed = M3uParser.parse(playlistUrl, reader, cancelFlag);
                }

                if (cancelFlag.get()) {
                    postError(callback, playlistUrl, ErrorType.CANCELLED, null, cancelFlag);
                    return;
                }
                if (parsed.isEmpty()) {
                    postError(callback, playlistUrl, ErrorType.EMPTY, null, cancelFlag);
                    return;
                }
                postSuccess(callback, playlistUrl, parsed, cancelFlag);
            } catch (M3uParser.CancelledException e) {
                postError(callback, playlistUrl, ErrorType.CANCELLED, null, cancelFlag);
            } catch (PlaylistTooLargeException e) {
                postError(callback, playlistUrl, ErrorType.TOO_LARGE, null, cancelFlag);
            } catch (Exception e) {
                if (cancelFlag.get()) {
                    postError(callback, playlistUrl, ErrorType.CANCELLED, null, cancelFlag);
                } else {
                    postError(callback, playlistUrl, ErrorType.FAILED, e.getMessage(), cancelFlag);
                }
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        });
    }

    public void cancel() {
        if (currentCancelFlag != null) {
            currentCancelFlag.set(true);
        }
        if (currentFuture != null) {
            currentFuture.cancel(true);
        }
    }

    public void shutdown() {
        cancel();
        executor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
    }

    @NonNull
    private HttpURLConnection openWithRedirects(@NonNull String urlString, @NonNull AtomicBoolean cancelFlag)
            throws IOException {
        URL currentUrl = new URL(urlString);
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            if (cancelFlag.get()) {
                throw new M3uParser.CancelledException();
            }
            HttpURLConnection conn = (HttpURLConnection) currentUrl.openConnection();
            Tls12SocketFactory.applyTo(conn);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.connect();

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("Redirect without Location");
                }
                currentUrl = new URL(currentUrl, location.trim());
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private void postSuccess(
            @NonNull Callback callback,
            @NonNull String url,
            @NonNull List<Channel> channels,
            @NonNull AtomicBoolean cancelFlag) {
        mainHandler.post(() -> {
            if (!cancelFlag.get()) {
                callback.onSuccess(url, channels);
            }
        });
    }

    private void postError(
            @NonNull Callback callback,
            @NonNull String url,
            @NonNull ErrorType type,
            @Nullable String detail,
            @NonNull AtomicBoolean cancelFlag) {
        mainHandler.post(() -> {
            if (!cancelFlag.get() || type == ErrorType.CANCELLED) {
                callback.onError(url, type, detail);
            }
        });
    }

    private static final class PlaylistTooLargeException extends IOException {
    }

    private static final class LimitedInputStream extends FilterInputStream {
        private final int maxBytes;
        private int totalRead;

        LimitedInputStream(@NonNull InputStream in, int maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) {
                totalRead++;
                if (totalRead > maxBytes) {
                    throw new PlaylistTooLargeException();
                }
            }
            return b;
        }

        @Override
        public int read(@NonNull byte[] b, int off, int len) throws IOException {
            int count = super.read(b, off, len);
            if (count > 0) {
                totalRead += count;
                if (totalRead > maxBytes) {
                    throw new PlaylistTooLargeException();
                }
            }
            return count;
        }
    }
}
