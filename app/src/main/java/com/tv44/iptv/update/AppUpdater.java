package com.tv44.iptv.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import com.tv44.iptv.BuildConfig;
import com.tv44.iptv.network.Tls12SocketFactory;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

public final class AppUpdater {
    private static final int MAX_REDIRECTS = 6;
    private static final int MAX_JSON_BYTES = 128 * 1024;
    private static final String USER_AGENT = "TV4IPTV/" + BuildConfig.VERSION_NAME + " (Android)";

    public static final class UpdateInfo {
        public final int versionCode;
        @NonNull
        public final String versionName;
        @NonNull
        public final String apkUrl;
        @NonNull
        public final String changelog;

        public UpdateInfo(
                int versionCode,
                @NonNull String versionName,
                @NonNull String apkUrl,
                @NonNull String changelog) {
            this.versionCode = versionCode;
            this.versionName = versionName;
            this.apkUrl = apkUrl;
            this.changelog = changelog;
        }

        public boolean isNewerThan(int currentVersionCode) {
            return versionCode > currentVersionCode;
        }
    }

    public interface CheckCallback {
        void onResult(@NonNull UpdateInfo info);

        void onError(@NonNull String message);
    }

    public interface DownloadCallback {
        void onProgress(long downloadedBytes, long totalBytes);

        void onSuccess(@NonNull File apkFile);

        void onError(@NonNull String message);
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile AtomicBoolean downloadCancelFlag;
    private volatile Future<?> downloadFuture;

    @Nullable
    public static UpdateInfo parseUpdateJson(@Nullable String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject obj = new JSONObject(jsonText.trim());
            int versionCode = obj.optInt("versionCode", -1);
            String versionName = obj.optString("versionName", "").trim();
            String apkUrl = obj.optString("apkUrl", "").trim();
            String changelog = obj.optString("changelog", "").trim();
            if (versionCode <= 0 || versionName.isEmpty() || apkUrl.isEmpty()) {
                return null;
            }
            return new UpdateInfo(versionCode, versionName, apkUrl, changelog);
        } catch (Exception e) {
            return null;
        }
    }

    public void checkForUpdate(@NonNull String updateUrl, @NonNull CheckCallback callback) {
        executor.submit(() -> {
            HttpURLConnection conn = null;
            try {
                conn = openWithRedirects(updateUrl, new AtomicBoolean(false));
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    postCheckError(callback, "HTTP " + code);
                    return;
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                try (InputStream is = conn.getInputStream()) {
                    while ((n = is.read(buf)) != -1) {
                        if (baos.size() + n > MAX_JSON_BYTES) {
                            throw new IOException("version.json quá lớn");
                        }
                        baos.write(buf, 0, n);
                    }
                }
                String text = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                UpdateInfo info = parseUpdateJson(text);
                if (info == null) {
                    postCheckError(callback, "Định dạng version.json không hợp lệ");
                    return;
                }
                mainHandler.post(() -> callback.onResult(info));
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : "Không thể kiểm tra cập nhật";
                postCheckError(callback, msg);
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
    }

    public void downloadApk(
            @NonNull Context context,
            @NonNull String apkUrl,
            @NonNull DownloadCallback callback) {
        cancelDownload();
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        downloadCancelFlag = cancelFlag;
        final Context appContext = context.getApplicationContext();

        downloadFuture = executor.submit(() -> {
            HttpURLConnection conn = null;
            File partFile = null;
            try {
                conn = openWithRedirects(apkUrl, cancelFlag);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    postDownloadError(callback, "HTTP " + code, cancelFlag);
                    return;
                }
                long totalBytes = conn.getContentLength();
                File dir = resolveUpdatesDir(appContext);
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IOException("Không tạo được thư mục tải về");
                }
                File finalFile = new File(dir, "TV4-IPTV-update.apk");
                partFile = new File(dir, "TV4-IPTV-update.apk.part");
                if (partFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                }

                long downloaded = 0L;
                long lastReportMs = 0L;
                byte[] buf = new byte[16 * 1024];
                int n;
                try (InputStream is = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(partFile)) {
                    while ((n = is.read(buf)) != -1) {
                        if (cancelFlag.get()) {
                            return;
                        }
                        fos.write(buf, 0, n);
                        downloaded += n;
                        long now = System.currentTimeMillis();
                        if (now - lastReportMs >= 150L) {
                            lastReportMs = now;
                            long dl = downloaded;
                            mainHandler.post(() -> {
                                if (!cancelFlag.get()) {
                                    callback.onProgress(dl, totalBytes);
                                }
                            });
                        }
                    }
                    fos.flush();
                }

                if (cancelFlag.get()) {
                    return;
                }
                if (finalFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    finalFile.delete();
                }
                if (!partFile.renameTo(finalFile)) {
                    throw new IOException("Không thể lưu file APK");
                }
                long finalSize = downloaded;
                mainHandler.post(() -> {
                    if (!cancelFlag.get()) {
                        callback.onProgress(finalSize, totalBytes > 0 ? totalBytes : finalSize);
                        callback.onSuccess(finalFile);
                    }
                });
            } catch (Exception e) {
                if (partFile != null && partFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                }
                if (!cancelFlag.get()) {
                    String msg = e.getMessage() != null ? e.getMessage() : "Tải APK thất bại";
                    postDownloadError(callback, msg, cancelFlag);
                }
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
    }

    public void cancelDownload() {
        if (downloadCancelFlag != null) {
            downloadCancelFlag.set(true);
        }
        if (downloadFuture != null) {
            downloadFuture.cancel(true);
        }
    }

    public void shutdown() {
        cancelDownload();
        executor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
    }

    /**
     * Returns true if install intent was launched; returns false if user was sent to enable
     * "Install unknown apps" permission first (Android 8.0+).
     */
    public static boolean installApk(@NonNull Activity activity, @NonNull File apkFile) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!activity.getPackageManager().canRequestPackageInstalls()) {
                Intent permIntent = new Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                permIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(permIntent);
                return false;
            }
        }

        Uri apkUri;
        Intent intent = new Intent(Intent.ACTION_VIEW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            apkUri = FileProvider.getUriForFile(
                    activity,
                    BuildConfig.APPLICATION_ID + ".fileprovider",
                    apkFile);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            apkUri = Uri.fromFile(apkFile);
        }
        intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(intent);
        return true;
    }

    @NonNull
    private static File resolveUpdatesDir(@NonNull Context context) {
        File ext = context.getExternalFilesDir("updates");
        if (ext != null) {
            return ext;
        }
        return new File(context.getCacheDir(), "updates");
    }

    @NonNull
    private HttpURLConnection openWithRedirects(
            @NonNull String urlString,
            @NonNull AtomicBoolean cancelFlag) throws IOException {
        URL currentUrl = new URL(urlString);
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            if (cancelFlag.get()) {
                throw new IOException("Đã hủy");
            }
            HttpURLConnection conn = (HttpURLConnection) currentUrl.openConnection();
            Tls12SocketFactory.applyTo(conn);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(30_000);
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
                    throw new IOException("Redirect không có Location");
                }
                currentUrl = new URL(currentUrl, location.trim());
                continue;
            }
            return conn;
        }
        throw new IOException("Quá nhiều lượt chuyển hướng");
    }

    private void postCheckError(@NonNull CheckCallback callback, @NonNull String message) {
        mainHandler.post(() -> callback.onError(message));
    }

    private void postDownloadError(
            @NonNull DownloadCallback callback,
            @NonNull String message,
            @NonNull AtomicBoolean cancelFlag) {
        mainHandler.post(() -> {
            if (!cancelFlag.get()) {
                callback.onError(message);
            }
        });
    }
}
