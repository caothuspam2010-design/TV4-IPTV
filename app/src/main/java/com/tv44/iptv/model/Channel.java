package com.tv44.iptv.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public final class Channel {
    public final int number;
    @NonNull
    public final String name;
    @NonNull
    public final String group;
    @NonNull
    public final String url;
    @Nullable
    public final String userAgent;
    @Nullable
    public final String referrer;
    @Nullable
    public final String origin;
    @Nullable
    public final String manifestType;
    @Nullable
    public final String drmScheme;
    @Nullable
    public final String drmLicenseKey;
    @Nullable
    public final String tvgId;
    @Nullable
    public final String logoUrl;

    public Channel(
            int number,
            @NonNull String name,
            @NonNull String group,
            @NonNull String url,
            @Nullable String userAgent,
            @Nullable String referrer) {
        this(number, name, group, url, userAgent, referrer, null, null, null, null, null, null);
    }

    public Channel(
            int number,
            @NonNull String name,
            @NonNull String group,
            @NonNull String url,
            @Nullable String userAgent,
            @Nullable String referrer,
            @Nullable String origin,
            @Nullable String manifestType,
            @Nullable String drmScheme,
            @Nullable String drmLicenseKey,
            @Nullable String tvgId,
            @Nullable String logoUrl) {
        this.number = number;
        this.name = name;
        this.group = group;
        this.url = url;
        this.userAgent = userAgent;
        this.referrer = referrer;
        this.origin = origin;
        this.manifestType = manifestType;
        this.drmScheme = drmScheme;
        this.drmLicenseKey = drmLicenseKey;
        this.tvgId = tvgId;
        this.logoUrl = logoUrl;
    }

    @NonNull
    @Override
    public String toString() {
        return name;
    }
}
