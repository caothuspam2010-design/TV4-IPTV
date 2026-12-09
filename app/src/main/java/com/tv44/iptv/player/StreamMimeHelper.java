package com.tv44.iptv.player;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.MimeTypes;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class StreamMimeHelper {
    public static final String MIME_AUTO = "";

    private StreamMimeHelper() {
    }

    @NonNull
    public static List<String> buildMimeCandidates(@NonNull String url) {
        return buildMimeCandidates(url, null);
    }

    @NonNull
    public static List<String> buildMimeCandidates(
            @NonNull String url,
            @Nullable String manifestTypeHint) {
        if (manifestTypeHint != null) {
            String hint = manifestTypeHint.trim().toLowerCase(Locale.US);
            if ("mpd".equals(hint) || "dash".equals(hint)) {
                List<String> list = new ArrayList<>(3);
                list.add(MimeTypes.APPLICATION_MPD);
                list.add(MimeTypes.APPLICATION_M3U8);
                list.add(MIME_AUTO);
                return list;
            }
            if ("hls".equals(hint) || "m3u8".equals(hint)) {
                List<String> list = new ArrayList<>(3);
                list.add(MimeTypes.APPLICATION_M3U8);
                list.add(MimeTypes.APPLICATION_MPD);
                list.add(MIME_AUTO);
                return list;
            }
        }

        String lowerUrl = url.trim().toLowerCase(Locale.US);
        if (lowerUrl.startsWith("rtsp://")) {
            return Collections.singletonList(MIME_AUTO);
        }

        String path = extractLowerPath(url);
        if (path.endsWith(".m3u8") || path.endsWith(".m3u")) {
            return Collections.singletonList(MimeTypes.APPLICATION_M3U8);
        }
        if (path.endsWith(".mpd")) {
            return Collections.singletonList(MimeTypes.APPLICATION_MPD);
        }
        if (path.endsWith(".ism") || path.endsWith(".isml")) {
            return Collections.singletonList(MimeTypes.APPLICATION_SS);
        }
        if (path.endsWith(".mp4")
                || path.endsWith(".m4v")
                || path.endsWith(".mkv")
                || path.endsWith(".ts")
                || path.endsWith(".flv")
                || path.endsWith(".webm")
                || path.endsWith(".mp3")
                || path.endsWith(".aac")) {
            return Collections.singletonList(MIME_AUTO);
        }

        List<String> candidates = new ArrayList<>(3);
        candidates.add(MimeTypes.APPLICATION_M3U8);
        candidates.add(MimeTypes.APPLICATION_MPD);
        candidates.add(MIME_AUTO);
        return candidates;
    }

    @NonNull
    private static String extractLowerPath(@NonNull String url) {
        try {
            String path = URI.create(url.trim()).getPath();
            if (path != null) {
                return path.toLowerCase(Locale.US);
            }
        } catch (Exception ignored) {
        }
        int q = url.indexOf('?');
        String noQuery = q >= 0 ? url.substring(0, q) : url;
        return noQuery.toLowerCase(Locale.US);
    }
}
