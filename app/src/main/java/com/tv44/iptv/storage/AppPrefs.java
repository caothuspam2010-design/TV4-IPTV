package com.tv44.iptv.storage;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tv44.iptv.BuildConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class AppPrefs {
    public static final String DEFAULT_PLAYLIST_URL =
            "https://raw.githubusercontent.com/vuminhthanh12/vuminhthanh12/refs/heads/main/vmttv";
    public static final String DEFAULT_SOURCE_NAME = "VMT TV (Mặc định)";
    public static final String DEFAULT_UPDATE_URL =
            "https://raw.githubusercontent.com/caothuspam2010-design/TV4-IPTV/main/version.json";

    private static final String PREFERENCES = "iptv_settings";
    private static final String KEY_PLAYLIST_URL = "playlist_url";
    private static final String KEY_RECENT_PLAYLISTS = "recent_playlists";
    private static final String KEY_SOURCES_JSON = "iptv_sources_json";
    private static final String KEY_FAVORITES = "favorite_urls";
    private static final String KEY_LAST_CHANNEL_URL = "last_channel_url";
    private static final String KEY_ERROR_LOG_ENABLED = "error_log_enabled";
    private static final String KEY_UPDATE_URL = "app_update_url";
    private static final String KEY_AUTO_PLAY_LAST = "auto_play_last_channel";
    private static final String KEY_MAX_VIDEO_HEIGHT = "max_video_height";
    private static final String KEY_SHOW_LOGOS = "show_channel_logos";
    private static final String KEY_EPG_ENABLED = "epg_enabled";
    private static final int MAX_SOURCES = 12;

    public static final class IptvSource {
        @NonNull
        public final String name;
        @NonNull
        public final String url;

        public IptvSource(@NonNull String name, @NonNull String url) {
            this.name = name;
            this.url = url;
        }
    }

    private final SharedPreferences prefs;

    public AppPrefs(@NonNull Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    @NonNull
    public String getPlaylistUrl() {
        String saved = prefs.getString(KEY_PLAYLIST_URL, "").trim();
        return saved.isEmpty() ? DEFAULT_PLAYLIST_URL : saved;
    }

    @NonNull
    public String getActiveSourceName() {
        String currentUrl = getPlaylistUrl();
        String found = findSourceName(currentUrl);
        return found != null && !found.isEmpty() ? found : deriveNameFromUrl(currentUrl);
    }

    public void savePlaylistUrl(@NonNull String url) {
        String existingName = findSourceName(url);
        saveSource(existingName != null ? existingName : deriveNameFromUrl(url), url);
    }

    public void saveSource(@NonNull String name, @NonNull String url) {
        String cleanUrl = url.trim();
        String cleanName = name.trim();
        if (cleanName.isEmpty()) {
            cleanName = deriveNameFromUrl(cleanUrl);
        }

        List<IptvSource> sources = getSources();
        for (int i = sources.size() - 1; i >= 0; i--) {
            if (sources.get(i).url.equals(cleanUrl)) {
                sources.remove(i);
            }
        }
        sources.add(0, new IptvSource(cleanName, cleanUrl));
        while (sources.size() > MAX_SOURCES) {
            sources.remove(sources.size() - 1);
        }

        persistSources(sources, cleanUrl);
    }

    public void removeSource(@NonNull String url) {
        List<IptvSource> sources = getSources();
        for (int i = sources.size() - 1; i >= 0; i--) {
            if (sources.get(i).url.equals(url)) {
                sources.remove(i);
            }
        }
        String current = getPlaylistUrl();
        if (current.equals(url)) {
            current = sources.isEmpty() ? DEFAULT_PLAYLIST_URL : sources.get(0).url;
        }
        persistSources(sources, current);
    }

    @NonNull
    public List<IptvSource> getSources() {
        List<IptvSource> list = new ArrayList<>();
        String jsonRaw = prefs.getString(KEY_SOURCES_JSON, "");
        if (!jsonRaw.isEmpty()) {
            try {
                JSONArray array = new JSONArray(jsonRaw);
                for (int i = 0; i < array.length(); i++) {
                    JSONObject obj = array.optJSONObject(i);
                    if (obj != null) {
                        String u = obj.optString("url", "").trim();
                        String n = obj.optString("name", "").trim();
                        if (!u.isEmpty() && !containsUrl(list, u)) {
                            list.add(new IptvSource(n.isEmpty() ? deriveNameFromUrl(u) : n, u));
                        }
                    }
                }
            } catch (Exception ignored) {
                // Ignore malformed JSON and rebuild below
            }
        }

        // Migrate legacy recent_playlists if present
        String legacyRaw = prefs.getString(KEY_RECENT_PLAYLISTS, "");
        if (!legacyRaw.isEmpty()) {
            String[] parts = legacyRaw.split("\\n");
            for (String p : parts) {
                String trimmed = p.trim();
                if (!trimmed.isEmpty() && !containsUrl(list, trimmed)) {
                    list.add(new IptvSource(deriveNameFromUrl(trimmed), trimmed));
                }
            }
        }

        String current = prefs.getString(KEY_PLAYLIST_URL, "").trim();
        if (!current.isEmpty() && !containsUrl(list, current)) {
            list.add(0, new IptvSource(deriveNameFromUrl(current), current));
        }
        if (!containsUrl(list, DEFAULT_PLAYLIST_URL)) {
            list.add(new IptvSource(DEFAULT_SOURCE_NAME, DEFAULT_PLAYLIST_URL));
        }
        String extraUrl = BuildConfig.EXTRA_SOURCE_URL != null ? BuildConfig.EXTRA_SOURCE_URL.trim() : "";
        String extraName = BuildConfig.EXTRA_SOURCE_NAME != null ? BuildConfig.EXTRA_SOURCE_NAME.trim() : "";
        if (!extraUrl.isEmpty() && !containsUrl(list, extraUrl)) {
            list.add(new IptvSource(extraName.isEmpty() ? deriveNameFromUrl(extraUrl) : extraName, extraUrl));
        }
        return list;
    }

    @NonNull
    public Set<String> getFavoriteUrls() {
        Set<String> stored = prefs.getStringSet(KEY_FAVORITES, null);
        return stored == null ? new HashSet<>() : new HashSet<>(stored);
    }

    public boolean toggleFavorite(@NonNull String channelUrl) {
        Set<String> favs = getFavoriteUrls();
        boolean added;
        if (favs.contains(channelUrl)) {
            favs.remove(channelUrl);
            added = false;
        } else {
            favs.add(channelUrl);
            added = true;
        }
        prefs.edit().putStringSet(KEY_FAVORITES, favs).apply();
        return added;
    }

    @NonNull
    public String getLastChannelUrl() {
        return prefs.getString(KEY_LAST_CHANNEL_URL, "");
    }

    public void saveLastChannelUrl(@NonNull String url) {
        prefs.edit().putString(KEY_LAST_CHANNEL_URL, url).apply();
    }

    public boolean isErrorLogEnabled() {
        return prefs.getBoolean(KEY_ERROR_LOG_ENABLED, true);
    }

    public void setErrorLogEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_ERROR_LOG_ENABLED, enabled).apply();
    }

    public boolean isAutoPlayLastChannel() {
        return prefs.getBoolean(KEY_AUTO_PLAY_LAST, true);
    }

    public void setAutoPlayLastChannel(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_PLAY_LAST, enabled).apply();
    }

    /** 0 = Auto (unlimited), otherwise 1080, 720, or 480. */
    public int getMaxVideoHeight() {
        return prefs.getInt(KEY_MAX_VIDEO_HEIGHT, 0);
    }

    public void setMaxVideoHeight(int maxHeight) {
        prefs.edit().putInt(KEY_MAX_VIDEO_HEIGHT, Math.max(0, maxHeight)).apply();
    }

    public boolean isShowChannelLogos() {
        return prefs.getBoolean(KEY_SHOW_LOGOS, true);
    }

    public void setShowChannelLogos(boolean enabled) {
        prefs.edit().putBoolean(KEY_SHOW_LOGOS, enabled).apply();
    }

    public boolean isEpgEnabled() {
        return prefs.getBoolean(KEY_EPG_ENABLED, true);
    }

    public void setEpgEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_EPG_ENABLED, enabled).apply();
    }

    @NonNull
    public String getUpdateUrl() {
        String saved = prefs.getString(KEY_UPDATE_URL, "").trim();
        return saved.isEmpty() ? DEFAULT_UPDATE_URL : saved;
    }

    public void setUpdateUrl(@NonNull String url) {
        prefs.edit().putString(KEY_UPDATE_URL, url.trim()).apply();
    }

    private void persistSources(@NonNull List<IptvSource> sources, @NonNull String activeUrl) {
        JSONArray array = new JSONArray();
        for (IptvSource src : sources) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("name", src.name);
                obj.put("url", src.url);
                array.put(obj);
            } catch (Exception ignored) {
            }
        }
        prefs.edit()
                .putString(KEY_PLAYLIST_URL, activeUrl)
                .putString(KEY_SOURCES_JSON, array.toString())
                .apply();
    }

    @Nullable
    private String findSourceName(@NonNull String url) {
        for (IptvSource src : getSources()) {
            if (src.url.equals(url)) {
                return src.name;
            }
        }
        return null;
    }

    private static boolean containsUrl(@NonNull List<IptvSource> list, @NonNull String url) {
        for (IptvSource src : list) {
            if (src.url.equals(url)) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private static String deriveNameFromUrl(@NonNull String url) {
        if (DEFAULT_PLAYLIST_URL.equals(url)) {
            return DEFAULT_SOURCE_NAME;
        }
        String extraUrl = BuildConfig.EXTRA_SOURCE_URL != null ? BuildConfig.EXTRA_SOURCE_URL.trim() : "";
        String extraName = BuildConfig.EXTRA_SOURCE_NAME != null ? BuildConfig.EXTRA_SOURCE_NAME.trim() : "";
        if (!extraUrl.isEmpty() && extraUrl.equals(url) && !extraName.isEmpty()) {
            return extraName;
        }
        try {
            String host = new URL(url).getHost();
            if (host != null && !host.isEmpty()) {
                return host;
            }
        } catch (Exception ignored) {
        }
        return "Nguồn IPTV";
    }
}
