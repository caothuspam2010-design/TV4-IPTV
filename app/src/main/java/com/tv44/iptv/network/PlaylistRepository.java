package com.tv44.iptv.network;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tv44.iptv.BuildConfig;
import com.tv44.iptv.parser.M3uParser;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Loads M3U playlists via OkHttp (FallbackDns + transparent GZIP + Conscrypt TLS/Mozilla CA)
 * with instant disk-cache bootstrap and background refresh.
 */
public final class PlaylistRepository {
    public static final int MAX_PLAYLIST_BYTES = 15 * 1024 * 1024;
    private static final String CACHE_DIR_NAME = "playlist_cache";
    private static final String USER_AGENT = "TV4IPTV/" + BuildConfig.VERSION_NAME + " (Android)";

    public interface Callback {
        void onSuccess(
                @NonNull String playlistUrl,
                @NonNull M3uParser.ParsedPlaylist playlist,
                boolean fromCache);

        void onError(@NonNull String playlistUrl, @NonNull ErrorType type, @Nullable String detail);
    }

    public enum ErrorType {
        CANCELLED,
        TOO_LARGE,
        EMPTY,
        HTTP,
        FAILED
    }

    @Nullable
    private final File cacheDir;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile AtomicBoolean currentCancelFlag;
    private volatile Future<?> currentFuture;
    private volatile Call currentCall;

    public PlaylistRepository(@NonNull Context context) {
        this.cacheDir = new File(context.getApplicationContext().getFilesDir(), CACHE_DIR_NAME);
    }

    public void loadPlaylist(
            @NonNull String playlistUrl,
            boolean allowCacheFirst,
            @NonNull Callback callback) {
        cancel();
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        currentCancelFlag = cancelFlag;

        currentFuture = executor.submit(() -> {
            boolean deliveredCache = false;
            if (allowCacheFirst) {
                M3uParser.ParsedPlaylist cached = readCachedPlaylist(playlistUrl, cancelFlag);
                if (cached != null && !cached.channels.isEmpty() && !cancelFlag.get()) {
                    deliveredCache = true;
                    postSuccess(callback, playlistUrl, cached, true, cancelFlag);
                }
            }

            try {
                Request request = new Request.Builder()
                        .url(playlistUrl)
                        .header("User-Agent", USER_AGENT)
                        .header("Cache-Control", "no-cache")
                        .get()
                        .build();
                Call call = HttpClients.getSharedClient().newCall(request);
                currentCall = call;

                byte[] bodyBytes;
                try (Response response = call.execute()) {
                    if (!response.isSuccessful()) {
                        if (!deliveredCache) {
                            postError(callback, playlistUrl, ErrorType.HTTP,
                                    String.valueOf(response.code()), cancelFlag);
                        }
                        return;
                    }
                    ResponseBody body = response.body();
                    if (body == null) {
                        if (!deliveredCache) {
                            postError(callback, playlistUrl, ErrorType.EMPTY, null, cancelFlag);
                        }
                        return;
                    }
                    bodyBytes = readLimited(body.byteStream(), cancelFlag);
                } finally {
                    if (currentCall == call) {
                        currentCall = null;
                    }
                }

                if (cancelFlag.get()) {
                    if (!deliveredCache) {
                        postError(callback, playlistUrl, ErrorType.CANCELLED, null, cancelFlag);
                    }
                    return;
                }

                M3uParser.ParsedPlaylist parsed;
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new ByteArrayInputStream(bodyBytes), StandardCharsets.UTF_8),
                        16 * 1024)) {
                    parsed = M3uParser.parseWithMeta(playlistUrl, reader, cancelFlag);
                }

                if (cancelFlag.get()) {
                    if (!deliveredCache) {
                        postError(callback, playlistUrl, ErrorType.CANCELLED, null, cancelFlag);
                    }
                    return;
                }
                if (parsed.channels.isEmpty()) {
                    if (!deliveredCache) {
                        postError(callback, playlistUrl, ErrorType.EMPTY, null, cancelFlag);
                    }
                    return;
                }

                writeCache(playlistUrl, bodyBytes);
                postSuccess(callback, playlistUrl, parsed, false, cancelFlag);
            } catch (M3uParser.CancelledException e) {
                if (!deliveredCache) {
                    postError(callback, playlistUrl, ErrorType.CANCELLED, null, cancelFlag);
                }
            } catch (PlaylistTooLargeException e) {
                if (!deliveredCache) {
                    postError(callback, playlistUrl, ErrorType.TOO_LARGE, null, cancelFlag);
                }
            } catch (Exception e) {
                if (cancelFlag.get()) {
                    if (!deliveredCache) {
                        postError(callback, playlistUrl, ErrorType.CANCELLED, null, cancelFlag);
                    }
                } else if (!deliveredCache) {
                    postError(callback, playlistUrl, ErrorType.FAILED, e.getMessage(), cancelFlag);
                }
            }
        });
    }

    public void cancel() {
        if (currentCancelFlag != null) {
            currentCancelFlag.set(true);
        }
        Call call = currentCall;
        if (call != null) {
            call.cancel();
            currentCall = null;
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
    private byte[] readLimited(@NonNull InputStream input, @NonNull AtomicBoolean cancelFlag)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = input.read(buf)) != -1) {
            if (cancelFlag.get()) {
                throw new M3uParser.CancelledException();
            }
            if (out.size() + n > MAX_PLAYLIST_BYTES) {
                throw new PlaylistTooLargeException();
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    @Nullable
    private M3uParser.ParsedPlaylist readCachedPlaylist(
            @NonNull String playlistUrl,
            @NonNull AtomicBoolean cancelFlag) {
        File file = cacheFileFor(playlistUrl);
        if (file == null || !file.exists() || file.length() <= 0) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(file);
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(fis, StandardCharsets.UTF_8), 16 * 1024)) {
            return M3uParser.parseWithMeta(playlistUrl, reader, cancelFlag);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void writeCache(@NonNull String playlistUrl, @NonNull byte[] bytes) {
        File file = cacheFileFor(playlistUrl);
        if (file == null) {
            return;
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        File tmp = new File(file.getAbsolutePath() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
            fos.write(bytes);
            fos.flush();
        } catch (Exception ignored) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        if (file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(file);
    }

    @Nullable
    private File cacheFileFor(@NonNull String url) {
        if (cacheDir == null) {
            return null;
        }
        return new File(cacheDir, sha256Hex(url) + ".m3u");
    }

    @NonNull
    private static String sha256Hex(@NonNull String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(Math.abs(input.hashCode()));
        }
    }

    private void postSuccess(
            @NonNull Callback callback,
            @NonNull String url,
            @NonNull M3uParser.ParsedPlaylist playlist,
            boolean fromCache,
            @NonNull AtomicBoolean cancelFlag) {
        mainHandler.post(() -> {
            if (!cancelFlag.get()) {
                callback.onSuccess(url, playlist, fromCache);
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
}
