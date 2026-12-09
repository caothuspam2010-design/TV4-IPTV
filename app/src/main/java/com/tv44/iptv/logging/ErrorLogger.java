package com.tv44.iptv.logging;

import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tv44.iptv.BuildConfig;
import com.tv44.iptv.storage.AppPrefs;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class ErrorLogger {
    private static final String LOG_FILE_NAME = "tv4_error_log.txt";
    private static final String EXPORT_FILE_NAME = "TV4-IPTV-error-log.txt";
    private static final int MAX_LOG_BYTES = 64 * 1024;
    private static final Object LOCK = new Object();

    private ErrorLogger() {
    }

    public static void installCrashHandler(@NonNull Context context) {
        final Context appContext = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            logError(appContext, "CRASH", "Uncaught exception on thread " + thread.getName(), throwable);
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        });
    }

    public static void logError(
            @NonNull Context context,
            @NonNull String tag,
            @NonNull String message,
            @Nullable Throwable throwable) {
        AppPrefs prefs = new AppPrefs(context);
        if (!prefs.isErrorLogEnabled()) {
            return;
        }
        String timestamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        StringBuilder entry = new StringBuilder();
        entry.append('[').append(timestamp).append("] [").append(tag).append("] ")
                .append(message).append('\n');
        if (throwable != null) {
            StringWriter sw = new StringWriter();
            throwable.printStackTrace(new PrintWriter(sw));
            entry.append(sw.toString()).append('\n');
        }

        synchronized (LOCK) {
            File file = getLogFile(context);
            try {
                byte[] newBytes = entry.toString().getBytes(StandardCharsets.UTF_8);
                if (file.exists() && file.length() + newBytes.length > MAX_LOG_BYTES) {
                    String existing = readFileUtf8(file);
                    int cut = Math.max(0, existing.length() / 2);
                    int nextLine = existing.indexOf('\n', cut);
                    String trimmed = nextLine >= 0 ? existing.substring(nextLine + 1) : "";
                    writeFileUtf8(file, trimmed + entry, false);
                } else {
                    try (FileOutputStream fos = new FileOutputStream(file, true)) {
                        fos.write(newBytes);
                    }
                }
            } catch (Exception ignored) {
                // Avoid recursive failure while logging
            }
        }
    }

    @NonNull
    public static String readLogs(@NonNull Context context) {
        synchronized (LOCK) {
            File file = getLogFile(context);
            if (!file.exists()) {
                return "";
            }
            return readFileUtf8(file);
        }
    }

    public static void clearLogs(@NonNull Context context) {
        synchronized (LOCK) {
            File file = getLogFile(context);
            if (file.exists()) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    @Nullable
    public static String exportLogs(@NonNull Context context) {
        String content = readLogs(context);
        if (content.trim().isEmpty()) {
            return null;
        }
        File dir = context.getExternalFilesDir(null);
        if (dir == null) {
            dir = context.getFilesDir();
        }
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File outFile = new File(dir, EXPORT_FILE_NAME);
        String header = "TV4 IPTV v" + BuildConfig.VERSION_NAME
                + " | Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "Model: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "----------------------------------------\n";
        try {
            writeFileUtf8(outFile, header + content, false);
            return outFile.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }

    @NonNull
    private static File getLogFile(@NonNull Context context) {
        return new File(context.getFilesDir(), LOG_FILE_NAME);
    }

    @NonNull
    private static String readFileUtf8(@NonNull File file) {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeFileUtf8(@NonNull File file, @NonNull String text, boolean append)
            throws Exception {
        try (FileOutputStream fos = new FileOutputStream(file, append)) {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
