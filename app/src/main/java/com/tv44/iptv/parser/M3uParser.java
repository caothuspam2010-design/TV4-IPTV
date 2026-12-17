package com.tv44.iptv.parser;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tv44.iptv.model.Channel;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class M3uParser {
    private static final Pattern EPG_URL_PATTERN = Pattern.compile(
            "(?:^|\\s)(?:url-tvg|x-tvg-url)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,\\s]*))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TVG_ID_PATTERN = Pattern.compile(
            "(?:^|\\s)tvg-id\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,\\s]*))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TVG_LOGO_PATTERN = Pattern.compile(
            "(?:^|\\s)tvg-logo\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,\\s]*))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NAME_PATTERN = Pattern.compile(
            "(?:^|\\s)tvg-name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,\\s]*))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern GROUP_PATTERN = Pattern.compile(
            "(?:^|\\s)group-title\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,\\s]*))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UA_PATTERN = Pattern.compile(
            "(?:^|\\s)(?:http-)?user-agent\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,\\s]*))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REFERER_PATTERN = Pattern.compile(
            "(?:^|\\s)(?:http-)?referr?er\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,\\s]*))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ORIGIN_PATTERN = Pattern.compile(
            "(?:^|\\s)(?:http-)?origin\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,\\s]*))",
            Pattern.CASE_INSENSITIVE);

    private M3uParser() {
    }

    public static final class CancelledException extends IOException {
    }

    public static final class ParsedPlaylist {
        @NonNull
        public final List<Channel> channels;
        @Nullable
        public final String epgUrl;

        public ParsedPlaylist(@NonNull List<Channel> channels, @Nullable String epgUrl) {
            this.channels = channels;
            this.epgUrl = epgUrl;
        }
    }

    @NonNull
    public static List<Channel> parse(
            @NonNull String playlistUrl,
            @NonNull BufferedReader reader,
            @NonNull AtomicBoolean cancelled) throws IOException {
        return parseWithMeta(playlistUrl, reader, cancelled).channels;
    }

    @NonNull
    public static ParsedPlaylist parseWithMeta(
            @NonNull String playlistUrl,
            @NonNull BufferedReader reader,
            @NonNull AtomicBoolean cancelled) throws IOException {
        List<Channel> result = new ArrayList<>();
        URL baseUrl = new URL(playlistUrl);
        String epgUrl = null;

        String pendingName = null;
        String pendingGroup = "";
        String pendingTvgId = null;
        String pendingLogoUrl = null;
        String pendingUserAgent = null;
        String pendingReferrer = null;
        String pendingOrigin = null;
        String pendingManifestType = null;
        String pendingDrmScheme = null;
        String pendingDrmLicenseKey = null;
        boolean firstLine = true;

        String rawLine;
        while ((rawLine = reader.readLine()) != null) {
            if (cancelled.get()) {
                throw new CancelledException();
            }
            if (firstLine) {
                firstLine = false;
                if (rawLine.startsWith("\uFEFF")) {
                    rawLine = rawLine.substring(1);
                }
            }
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXTM3U")) {
                if (epgUrl == null) {
                    String foundEpg = firstMatch(EPG_URL_PATTERN, line.substring(7), "");
                    if (!foundEpg.isEmpty()) {
                        // Some playlists separate multiple EPG URLs with commas; pick the first HTTP(S) one
                        String[] parts = foundEpg.split(",");
                        for (String p : parts) {
                            String trimmed = p.trim();
                            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                                epgUrl = trimmed;
                                break;
                            }
                        }
                    }
                }
                continue;
            }
            if (line.startsWith("#EXTINF:")) {
                // Reset all pending per-channel overrides to prevent stale metadata leaking across entries
                pendingUserAgent = null;
                pendingReferrer = null;
                pendingOrigin = null;
                pendingManifestType = null;
                pendingDrmScheme = null;
                pendingDrmLicenseKey = null;

                String metadata = line.substring(8);
                int comma = findTitleComma(metadata);
                String attributes = comma >= 0 ? metadata.substring(0, comma) : metadata;
                String fallbackName = comma >= 0 ? metadata.substring(comma + 1).trim() : "";

                String tvgName = firstMatch(NAME_PATTERN, attributes, "");
                pendingName = fallbackName.isEmpty() ? tvgName : fallbackName;
                pendingGroup = firstMatch(GROUP_PATTERN, attributes, "");
                pendingTvgId = emptyToNull(firstMatch(TVG_ID_PATTERN, attributes, ""));
                pendingLogoUrl = emptyToNull(firstMatch(TVG_LOGO_PATTERN, attributes, ""));

                String attrUa = firstMatch(UA_PATTERN, attributes, "");
                if (!attrUa.isEmpty()) {
                    pendingUserAgent = attrUa;
                }
                String attrRef = firstMatch(REFERER_PATTERN, attributes, "");
                if (!attrRef.isEmpty()) {
                    pendingReferrer = attrRef;
                }
                String attrOrigin = firstMatch(ORIGIN_PATTERN, attributes, "");
                if (!attrOrigin.isEmpty()) {
                    pendingOrigin = attrOrigin;
                }
                continue;
            }
            if (line.startsWith("#EXTVLCOPT:")) {
                String opt = line.substring(11).trim();
                String lowerOpt = opt.toLowerCase(Locale.US);
                if (lowerOpt.startsWith("http-user-agent=")) {
                    pendingUserAgent = opt.substring("http-user-agent=".length()).trim();
                } else if (lowerOpt.startsWith("http-referrer=")) {
                    pendingReferrer = opt.substring("http-referrer=".length()).trim();
                } else if (lowerOpt.startsWith("http-referer=")) {
                    pendingReferrer = opt.substring("http-referer=".length()).trim();
                } else if (lowerOpt.startsWith("http-origin=")) {
                    pendingOrigin = opt.substring("http-origin=".length()).trim();
                }
                continue;
            }
            if (line.startsWith("#KODIPROP:")) {
                String prop = line.substring(10).trim();
                String lowerProp = prop.toLowerCase(Locale.US);
                if (lowerProp.startsWith("inputstream.adaptive.manifest_type=")) {
                    pendingManifestType = prop.substring("inputstream.adaptive.manifest_type=".length()).trim();
                } else if (lowerProp.startsWith("inputstream.adaptive.license_type=")) {
                    String rawType = prop.substring("inputstream.adaptive.license_type=".length())
                            .trim()
                            .toLowerCase(Locale.US);
                    if (rawType.contains("clearkey")) {
                        pendingDrmScheme = "clearkey";
                    } else if (!rawType.isEmpty()) {
                        pendingDrmScheme = rawType;
                    }
                } else if (lowerProp.startsWith("inputstream.adaptive.license_key=")) {
                    pendingDrmLicenseKey = prop.substring("inputstream.adaptive.license_key=".length()).trim();
                } else if (lowerProp.startsWith("inputstream.adaptive.stream_headers=")) {
                    String headerStr = prop.substring("inputstream.adaptive.stream_headers=".length()).trim();
                    HeaderOverrides ov = parseInlineHeaders(headerStr);
                    if (ov.userAgent != null) {
                        pendingUserAgent = ov.userAgent;
                    }
                    if (ov.referrer != null) {
                        pendingReferrer = ov.referrer;
                    }
                    if (ov.origin != null) {
                        pendingOrigin = ov.origin;
                    }
                }
                continue;
            }
            if (line.startsWith("#")) {
                continue;
            }

            String urlPart = line;
            int pipeIdx = line.indexOf('|');
            if (pipeIdx > 0) {
                urlPart = line.substring(0, pipeIdx).trim();
                String headerPart = line.substring(pipeIdx + 1).trim();
                HeaderOverrides ov = parseInlineHeaders(headerPart);
                if (ov.userAgent != null) {
                    pendingUserAgent = ov.userAgent;
                }
                if (ov.referrer != null) {
                    pendingReferrer = ov.referrer;
                }
                if (ov.origin != null) {
                    pendingOrigin = ov.origin;
                }
            }

            try {
                URL stream = new URL(baseUrl, urlPart);
                String name = pendingName;
                if (name == null || name.isEmpty()) {
                    name = extractNameFromPath(stream.getPath());
                }
                if (name.isEmpty()) {
                    name = "Kênh " + (result.size() + 1);
                }
                result.add(new Channel(
                        result.size() + 1,
                        name,
                        pendingGroup != null ? pendingGroup : "",
                        stream.toExternalForm(),
                        emptyToNull(pendingUserAgent),
                        emptyToNull(pendingReferrer),
                        emptyToNull(pendingOrigin),
                        emptyToNull(pendingManifestType),
                        emptyToNull(pendingDrmScheme),
                        emptyToNull(pendingDrmLicenseKey),
                        emptyToNull(pendingTvgId),
                        emptyToNull(pendingLogoUrl)));
            } catch (Exception ignored) {
                // Skip malformed stream URL lines rather than failing the whole playlist
            }

            pendingName = null;
            pendingGroup = "";
            pendingTvgId = null;
            pendingLogoUrl = null;
            pendingUserAgent = null;
            pendingReferrer = null;
            pendingOrigin = null;
            pendingManifestType = null;
            pendingDrmScheme = null;
            pendingDrmLicenseKey = null;
        }
        return new ParsedPlaylist(result, epgUrl);
    }

    private static final class HeaderOverrides {
        @Nullable
        String userAgent;
        @Nullable
        String referrer;
        @Nullable
        String origin;
    }

    @NonNull
    private static HeaderOverrides parseInlineHeaders(@NonNull String raw) {
        HeaderOverrides ov = new HeaderOverrides();
        String[] pairs = raw.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = pair.substring(0, eq).trim().toLowerCase(Locale.US);
            String val = safeUrlDecode(pair.substring(eq + 1).trim());
            if (val.isEmpty()) {
                continue;
            }
            if ("user-agent".equals(key) || "http-user-agent".equals(key)) {
                ov.userAgent = val;
            } else if ("referer".equals(key) || "referrer".equals(key)
                    || "http-referer".equals(key) || "http-referrer".equals(key)) {
                ov.referrer = val;
            } else if ("origin".equals(key) || "http-origin".equals(key)) {
                ov.origin = val;
            }
        }
        return ov;
    }

    @NonNull
    private static String safeUrlDecode(@NonNull String value) {
        try {
            return URLDecoder.decode(value, "UTF-8").trim();
        } catch (Exception e) {
            return value.trim();
        }
    }

    private static int findTitleComma(@NonNull String metadata) {
        boolean inDoubleQuote = false;
        boolean inSingleQuote = false;
        for (int i = 0; i < metadata.length(); i++) {
            char c = metadata.charAt(i);
            if (c == '"' && !inSingleQuote) {
                inDoubleQuote = !inDoubleQuote;
            } else if (c == '\'' && !inDoubleQuote) {
                inSingleQuote = !inSingleQuote;
            } else if (c == ',' && !inDoubleQuote && !inSingleQuote) {
                return i;
            }
        }
        return -1;
    }

    @NonNull
    private static String extractNameFromPath(@Nullable String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        int slash = path.lastIndexOf('/');
        if (slash >= 0 && slash < path.length() - 1) {
            return path.substring(slash + 1);
        }
        return path;
    }

    @NonNull
    private static String firstMatch(
            @NonNull Pattern pattern,
            @NonNull String input,
            @NonNull String fallback) {
        Matcher matcher = pattern.matcher(input);
        if (matcher.find()) {
            for (int i = 1; i <= matcher.groupCount(); i++) {
                String g = matcher.group(i);
                if (g != null && !g.trim().isEmpty()) {
                    return g.trim();
                }
            }
        }
        return fallback;
    }

    @Nullable
    private static String emptyToNull(@Nullable String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        return value.trim();
    }
}
