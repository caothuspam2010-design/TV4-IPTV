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
import com.tv44.iptv.network.HttpClients;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class AppUpdater {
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
    private volatile Call downloadCall;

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
            Request req = new Request.Builder()
                    .url(updateUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build();
            try (Response resp = HttpClients.getSharedClient().newCall(req).execute()) {
                if (!resp.isSuccessful()) {
                    postCheckError(callback, "HTTP " + resp.code());
                    return;
                }
                ResponseBody body = resp.body();
                if (body == null) {
                    postCheckError(callback, "Phản hồi trống");
                    return;
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                try (InputStream is = body.byteStream()) {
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
            File partFile = null;
            Request req = new Request.Builder()
                    .url(apkUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build();
            Call call = HttpClients.getSharedClient().newCall(req);
            downloadCall = call;

            try (Response resp = call.execute()) {
                if (!resp.isSuccessful()) {
                    postDownloadError(callback, "HTTP " + resp.code(), cancelFlag);
                    return;
                }
                ResponseBody body = resp.body();
                if (body == null) {
                    postDownloadError(callback, "Phản hồi APK trống", cancelFlag);
                    return;
                }
                long totalBytes = body.contentLength();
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
                try (InputStream is = body.byteStream();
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
                if (downloadCall == call) {
                    downloadCall = null;
                }
            }
        });
    }

    public void cancelDownload() {
        if (downloadCancelFlag != null) {
            downloadCancelFlag.set(true);
        }
        Call call = downloadCall;
        if (call != null) {
            call.cancel();
            downloadCall = null;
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
