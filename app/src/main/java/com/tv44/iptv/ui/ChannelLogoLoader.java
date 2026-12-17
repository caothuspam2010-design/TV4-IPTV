package com.tv44.iptv.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tv44.iptv.BuildConfig;
import com.tv44.iptv.network.HttpClients;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Lightweight, OOM-safe channel logo loader with bounded RAM LruCache (4 MB)
 * and disk cache (API 19 compatible, no heavy image-loading dependency needed).
 */
public final class ChannelLogoLoader {
    private static final int MAX_MEM_BYTES = 4 * 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 512 * 1024;
    private static final int TARGET_W = 96;
    private static final int TARGET_H = 64;
    private static final String USER_AGENT = "TV4IPTV/" + BuildConfig.VERSION_NAME + " (Android)";

    private final LruCache<String, Bitmap> memCache;
    private final Set<String> failedUrls = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final File diskDir;
    private final ExecutorService executor = Executors.newFixedThreadPool(3);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public ChannelLogoLoader(@NonNull Context context) {
        this.diskDir = new File(context.getApplicationContext().getCacheDir(), "logos");
        this.memCache = new LruCache<String, Bitmap>(MAX_MEM_BYTES) {
            @Override
            protected int sizeOf(@NonNull String key, @NonNull Bitmap value) {
                return value.getByteCount();
            }
        };
    }

    public void load(@Nullable String url, @NonNull ImageView target) {
        if (url == null || url.trim().isEmpty() || failedUrls.contains(url)) {
            target.setTag(null);
            target.setImageDrawable(null);
            target.setVisibility(View.GONE);
            return;
        }
        String cleanUrl = url.trim();
        target.setTag(cleanUrl);

        Bitmap cached = memCache.get(cleanUrl);
        if (cached != null && !cached.isRecycled()) {
            target.setImageBitmap(cached);
            target.setVisibility(View.VISIBLE);
            return;
        }

        target.setImageDrawable(null);
        target.setVisibility(View.INVISIBLE);

        executor.submit(() -> {
            Bitmap bmp = fetchAndDecode(cleanUrl);
            mainHandler.post(() -> {
                Object currentTag = target.getTag();
                if (!cleanUrl.equals(currentTag)) {
                    return;
                }
                if (bmp != null && !bmp.isRecycled()) {
                    target.setImageBitmap(bmp);
                    target.setVisibility(View.VISIBLE);
                } else {
                    target.setVisibility(View.GONE);
                }
            });
        });
    }

    public void shutdown() {
        executor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
        memCache.evictAll();
    }

    @Nullable
    private Bitmap fetchAndDecode(@NonNull String url) {
        File diskFile = new File(diskDir, sha256Hex(url) + ".img");
        if (diskFile.exists() && diskFile.length() > 0) {
            Bitmap fromDisk = decodeSampledFile(diskFile);
            if (fromDisk != null) {
                memCache.put(url, fromDisk);
                return fromDisk;
            }
            //noinspection ResultOfMethodCallIgnored
            diskFile.delete();
        }

        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .get()
                .build();
        try (Response resp = HttpClients.getSharedClient().newCall(req).execute()) {
            if (!resp.isSuccessful()) {
                failedUrls.add(url);
                return null;
            }
            ResponseBody body = resp.body();
            if (body == null) {
                failedUrls.add(url);
                return null;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream(16 * 1024);
            byte[] buf = new byte[8192];
            int n;
            try (InputStream is = body.byteStream()) {
                while ((n = is.read(buf)) != -1) {
                    if (baos.size() + n > MAX_IMAGE_BYTES) {
                        failedUrls.add(url);
                        return null;
                    }
                    baos.write(buf, 0, n);
                }
            }
            byte[] data = baos.toByteArray();
            Bitmap bmp = decodeSampledBytes(data);
            if (bmp == null) {
                failedUrls.add(url);
                return null;
            }
            memCache.put(url, bmp);
            writeDiskSafe(diskFile, data);
            return bmp;
        } catch (Exception e) {
            failedUrls.add(url);
            return null;
        }
    }

    @Nullable
    private static Bitmap decodeSampledBytes(@NonNull byte[] data) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            return null;
        }
        opts.inSampleSize = calcSampleSize(opts.outWidth, opts.outHeight);
        opts.inJustDecodeBounds = false;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try {
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (OutOfMemoryError oom) {
            return null;
        }
    }

    @Nullable
    private static Bitmap decodeSampledFile(@NonNull File file) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            return null;
        }
        opts.inSampleSize = calcSampleSize(opts.outWidth, opts.outHeight);
        opts.inJustDecodeBounds = false;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try {
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (OutOfMemoryError oom) {
            return null;
        }
    }

    private static int calcSampleSize(int width, int height) {
        int inSample = 1;
        while ((width / (inSample * 2)) >= TARGET_W && (height / (inSample * 2)) >= TARGET_H) {
            inSample *= 2;
        }
        return inSample;
    }

    private void writeDiskSafe(@NonNull File file, @NonNull byte[] data) {
        if (!diskDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            diskDir.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(file, false)) {
            fos.write(data);
        } catch (Exception ignored) {
        }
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
}
