package com.tv44.iptv.epg;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Xml;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tv44.iptv.BuildConfig;
import com.tv44.iptv.network.HttpClients;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPInputStream;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Low-memory streaming XMLTV EPG loader & cache (API 19 compatible).
 * Only retains programmes within [now - 1h, now + 10h] matching tvg-id values in the active playlist.
 */
public final class EpgRepository {
    private static final String CACHE_DIR_NAME = "epg_cache";
    private static final long CACHE_TTL_MS = 3 * 60 * 60 * 1000L; // 3 hours
    private static final long WINDOW_PAST_MS = 60 * 60 * 1000L;
    private static final long WINDOW_FUTURE_MS = 10 * 60 * 60 * 1000L;
    private static final String USER_AGENT = "TV4IPTV/" + BuildConfig.VERSION_NAME + " (Android)";

    public static final class EpgProgram {
        @NonNull
        public final String title;
        @NonNull
        public final String desc;
        public final long startMs;
        public final long stopMs;

        public EpgProgram(@NonNull String title, @NonNull String desc, long startMs, long stopMs) {
            this.title = title;
            this.desc = desc;
            this.startMs = startMs;
            this.stopMs = stopMs;
        }
    }

    public static final class NowNext {
        @Nullable
        public final EpgProgram current;
        @Nullable
        public final EpgProgram next;

        public NowNext(@Nullable EpgProgram current, @Nullable EpgProgram next) {
            this.current = current;
            this.next = next;
        }

        public int getProgressPercent(long nowMs) {
            if (current == null || current.stopMs <= current.startMs) {
                return 0;
            }
            long elapsed = Math.max(0L, Math.min(nowMs - current.startMs, current.stopMs - current.startMs));
            return (int) ((elapsed * 100L) / (current.stopMs - current.startMs));
        }
    }

    public interface Listener {
        void onEpgUpdated(int channelCount);
    }

    private final File cacheDir;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ConcurrentHashMap<String, List<EpgProgram>> scheduleByChannel = new ConcurrentHashMap<>();
    private volatile Future<?> currentTask;

    public EpgRepository(@NonNull Context context) {
        this.cacheDir = new File(context.getApplicationContext().getCacheDir(), CACHE_DIR_NAME);
    }

    public void loadEpg(
            @NonNull String epgUrl,
            @NonNull Set<String> neededTvgIds,
            @NonNull Listener listener) {
        if (currentTask != null) {
            currentTask.cancel(true);
        }
        if (epgUrl.isEmpty() || neededTvgIds.isEmpty()) {
            return;
        }
        currentTask = executor.submit(() -> {
            try {
                File cacheFile = new File(cacheDir, sha256Hex(epgUrl) + ".xml");
                long nowMs = System.currentTimeMillis();
                boolean cacheFresh = cacheFile.exists()
                        && cacheFile.length() > 0
                        && (nowMs - cacheFile.lastModified()) < CACHE_TTL_MS;

                if (!cacheFresh) {
                    if (!downloadToCache(epgUrl, cacheFile)) {
                        if (!cacheFile.exists() || cacheFile.length() == 0) {
                            return;
                        }
                    }
                }

                Map<String, List<EpgProgram>> parsed;
                try (BufferedInputStream raw = new BufferedInputStream(new FileInputStream(cacheFile), 16 * 1024);
                     InputStream xmlStream = unwrapGzipIfNeeded(raw)) {
                    XmlPullParser parser = Xml.newPullParser();
                    parser.setInput(xmlStream, "UTF-8");
                    parsed = parseXmltv(parser, neededTvgIds, nowMs);
                }

                if (!Thread.currentThread().isInterrupted() && !parsed.isEmpty()) {
                    scheduleByChannel.clear();
                    scheduleByChannel.putAll(parsed);
                    int count = parsed.size();
                    mainHandler.post(() -> listener.onEpgUpdated(count));
                }
            } catch (Exception ignored) {
                // EPG is optional enhancement; never disrupt playback
            }
        });
    }

    @Nullable
    public NowNext getNowAndNext(@Nullable String tvgId, long nowMs) {
        if (tvgId == null || tvgId.isEmpty()) {
            return null;
        }
        List<EpgProgram> list = scheduleByChannel.get(tvgId.toLowerCase(Locale.US));
        if (list == null || list.isEmpty()) {
            return null;
        }
        EpgProgram current = null;
        EpgProgram next = null;
        for (int i = 0; i < list.size(); i++) {
            EpgProgram p = list.get(i);
            if (p.startMs <= nowMs && p.stopMs > nowMs) {
                current = p;
                if (i + 1 < list.size()) {
                    next = list.get(i + 1);
                }
                break;
            }
            if (p.startMs > nowMs) {
                next = p;
                break;
            }
        }
        if (current == null && next == null) {
            return null;
        }
        return new NowNext(current, next);
    }

    public void clear() {
        scheduleByChannel.clear();
    }

    public void shutdown() {
        if (currentTask != null) {
            currentTask.cancel(true);
        }
        executor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
    }

    @NonNull
    public static String formatTimeRange(long startMs, long stopMs) {
        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        return fmt.format(new Date(startMs)) + "–" + fmt.format(new Date(stopMs));
    }

    @NonNull
    public static Map<String, List<EpgProgram>> parseXmltv(
            @NonNull XmlPullParser parser,
            @NonNull Set<String> neededLowerIds,
            long nowMs) throws Exception {
        long minStop = nowMs - WINDOW_PAST_MS;
        long maxStart = nowMs + WINDOW_FUTURE_MS;

        Map<String, List<EpgProgram>> result = new HashMap<>();
        int eventType = parser.getEventType();

        String activeChannel = null;
        long activeStart = -1L;
        long activeStop = -1L;
        String activeTitle = null;
        String activeDesc = "";
        boolean insideTargetProgramme = false;

        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            if (eventType == XmlPullParser.START_TAG) {
                String tag = parser.getName();
                if ("programme".equals(tag)) {
                    String ch = parser.getAttributeValue(null, "channel");
                    String chKey = ch != null ? ch.trim().toLowerCase(Locale.US) : "";
                    if (neededLowerIds.contains(chKey)) {
                        long st = parseXmltvTimestamp(parser.getAttributeValue(null, "start"));
                        long sp = parseXmltvTimestamp(parser.getAttributeValue(null, "stop"));
                        if (st > 0 && sp > st && sp >= minStop && st <= maxStart) {
                            insideTargetProgramme = true;
                            activeChannel = chKey;
                            activeStart = st;
                            activeStop = sp;
                            activeTitle = null;
                            activeDesc = "";
                        } else {
                            insideTargetProgramme = false;
                        }
                    } else {
                        insideTargetProgramme = false;
                    }
                } else if (insideTargetProgramme && "title".equals(tag)) {
                    String text = safeNextText(parser);
                    if (activeTitle == null && !text.isEmpty()) {
                        activeTitle = text;
                    }
                } else if (insideTargetProgramme && "desc".equals(tag)) {
                    String text = safeNextText(parser);
                    if (activeDesc.isEmpty() && !text.isEmpty()) {
                        activeDesc = text;
                    }
                }
            } else if (eventType == XmlPullParser.END_TAG) {
                if ("programme".equals(parser.getName()) && insideTargetProgramme) {
                    if (activeChannel != null && activeTitle != null && !activeTitle.isEmpty()) {
                        List<EpgProgram> list = result.get(activeChannel);
                        if (list == null) {
                            list = new ArrayList<>();
                            result.put(activeChannel, list);
                        }
                        list.add(new EpgProgram(activeTitle, activeDesc, activeStart, activeStop));
                    }
                    insideTargetProgramme = false;
                    activeChannel = null;
                    activeTitle = null;
                    activeDesc = "";
                }
            }
            eventType = parser.next();
        }

        for (List<EpgProgram> list : result.values()) {
            Collections.sort(list, (a, b) -> Long.compare(a.startMs, b.startMs));
        }
        return result;
    }

    /**
     * Parses XMLTV timestamps like "20261216000144 +0700" or "20261216000144" without
     * SimpleDateFormat allocation overhead per element.
     */
    public static long parseXmltvTimestamp(@Nullable String raw) {
        if (raw == null) {
            return -1L;
        }
        String s = raw.trim();
        if (s.length() < 14) {
            return -1L;
        }
        try {
            int year = Integer.parseInt(s.substring(0, 4));
            int month = Integer.parseInt(s.substring(4, 6));
            int day = Integer.parseInt(s.substring(6, 8));
            int hour = Integer.parseInt(s.substring(8, 10));
            int min = Integer.parseInt(s.substring(10, 12));
            int sec = Integer.parseInt(s.substring(12, 14));

            int tzOffsetMinutes = 0;
            boolean hasTz = false;
            int space = s.indexOf(' ');
            String tzPart = space > 0 ? s.substring(space + 1).trim() : s.substring(14).trim();
            if (tzPart.length() >= 5 && (tzPart.charAt(0) == '+' || tzPart.charAt(0) == '-')) {
                int sign = tzPart.charAt(0) == '-' ? -1 : 1;
                int tzH = Integer.parseInt(tzPart.substring(1, 3));
                int tzM = Integer.parseInt(tzPart.substring(3, 5));
                tzOffsetMinutes = sign * (tzH * 60 + tzM);
                hasTz = true;
            } else if ("Z".equalsIgnoreCase(tzPart) || "UTC".equalsIgnoreCase(tzPart)) {
                tzOffsetMinutes = 0;
                hasTz = true;
            }

            java.util.Calendar cal = java.util.Calendar.getInstance(
                    hasTz ? TimeZone.getTimeZone("UTC") : TimeZone.getDefault());
            cal.clear();
            cal.set(year, month - 1, day, hour, min, sec);
            long utcMs = cal.getTimeInMillis();
            if (hasTz) {
                utcMs -= tzOffsetMinutes * 60_000L;
            }
            return utcMs;
        } catch (Exception e) {
            return -1L;
        }
    }

    @NonNull
    private static String safeNextText(@NonNull XmlPullParser parser) {
        try {
            String t = parser.nextText();
            return t != null ? t.trim() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private boolean downloadToCache(@NonNull String url, @NonNull File targetFile) {
        if (!cacheDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            cacheDir.mkdirs();
        }
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .get()
                .build();
        File tmp = new File(targetFile.getAbsolutePath() + ".tmp");
        try (Response response = HttpClients.getSharedClient().newCall(request).execute()) {
            if (!response.isSuccessful()) {
                return false;
            }
            ResponseBody body = response.body();
            if (body == null) {
                return false;
            }
            try (InputStream is = body.byteStream();
                 FileOutputStream fos = new FileOutputStream(tmp, false)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                long total = 0;
                while ((n = is.read(buf)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        return false;
                    }
                    fos.write(buf, 0, n);
                    total += n;
                    if (total > 25L * 1024 * 1024) {
                        return false; // Safety cap for low-storage TV boxes
                    }
                }
                fos.flush();
            }
            if (targetFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                targetFile.delete();
            }
            return tmp.renameTo(targetFile);
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
    }

    @NonNull
    private static InputStream unwrapGzipIfNeeded(@NonNull BufferedInputStream bis) throws Exception {
        bis.mark(2);
        int b1 = bis.read();
        int b2 = bis.read();
        bis.reset();
        if (b1 == 0x1f && b2 == 0x8b) {
            return new GZIPInputStream(bis);
        }
        return bis;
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
