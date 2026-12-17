package com.tv44.iptv.parser;

import com.tv44.iptv.model.Channel;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class M3uParserTest {

    @Test
    public void parseWithMeta_extractsEpgLogosDrmHeadersAndResetsOrphanedExtinf() throws Exception {
        String m3u = "\uFEFF#EXTM3U url-tvg=\"https://lichphatsong.io.vn/epg.xml\"\n"
                + "#EXTINF:-1 tvg-id=\"broken\" group-title=\"Broken\",Orphan Channel Without URL\n"
                + "#EXTVLCOPT:http-user-agent=LeakedUA/9.9\n"
                + "#KODIPROP:inputstream.adaptive.license_type=clearkey\n"
                + "#KODIPROP:inputstream.adaptive.license_key=dead:beef\n"
                + "#EXTINF:-1 tvg-id=\"vtv1\" tvg-name=\"VTV1 HD\" group-title=\"VTV, Quốc gia\" tvg-logo=\"https://cdn.example.com/vtv1.png\",VTV1 Full HD\n"
                + "#EXTVLCOPT:http-user-agent=CustomAgent/1.0\n"
                + "#EXTVLCOPT:http-referrer=https://example.com/\n"
                + "#EXTVLCOPT:http-origin=https://example.com\n"
                + "live/vtv1.m3u8\n"
                + "#EXTINF:-1 tvg-id=\"tv360_1\" group-title=\"Thể thao\",TV360+1\n"
                + "#KODIPROP:inputstream.adaptive.manifest_type=mpd\n"
                + "#KODIPROP:inputstream.adaptive.license_type=clearkey\n"
                + "#KODIPROP:inputstream.adaptive.license_key=a7c942778e874d43be92b8d0a0cd11b4:6d54358306571658ffdb952c6560688b\n"
                + "#KODIPROP:inputstream.adaptive.stream_headers=Referer=https%3A%2F%2Ftv360.vn%2F&User-Agent=Dalvik%2F2.1.0\n"
                + "https://cdn.example.com/sport/mpd.php?id=1\n"
                + "#EXTINF:-1 group-title=\"Bóng đá\",Match Link 1\n"
                + "https://playback.example.com/live/match.m3u8|Referer=https://site.live/&Origin=https://site.live&User-Agent=ChromeUA\n"
                + "http://192.168.1.10:8080/live/channel4.ts\n";

        M3uParser.ParsedPlaylist parsed = M3uParser.parseWithMeta(
                "https://iptv.example.com/list/channels.m3u",
                new BufferedReader(new StringReader(m3u)),
                new AtomicBoolean(false));

        assertEquals("https://lichphatsong.io.vn/epg.xml", parsed.epgUrl);
        List<Channel> channels = parsed.channels;
        assertEquals(4, channels.size());

        Channel c1 = channels.get(0);
        assertEquals(1, c1.number);
        assertEquals("VTV1 Full HD", c1.name);
        assertEquals("VTV, Quốc gia", c1.group);
        assertEquals("vtv1", c1.tvgId);
        assertEquals("https://cdn.example.com/vtv1.png", c1.logoUrl);
        assertEquals("https://iptv.example.com/list/live/vtv1.m3u8", c1.url);
        assertEquals("CustomAgent/1.0", c1.userAgent);
        assertEquals("https://example.com/", c1.referrer);
        assertEquals("https://example.com", c1.origin);
        assertNull("Orphaned DRM scheme must not leak to next channel", c1.drmScheme);
        assertNull("Orphaned DRM key must not leak to next channel", c1.drmLicenseKey);

        Channel c2 = channels.get(1);
        assertEquals("TV360+1", c2.name);
        assertEquals("mpd", c2.manifestType);
        assertEquals("clearkey", c2.drmScheme);
        assertEquals("a7c942778e874d43be92b8d0a0cd11b4:6d54358306571658ffdb952c6560688b", c2.drmLicenseKey);
        assertEquals("https://tv360.vn/", c2.referrer);
        assertEquals("Dalvik/2.1.0", c2.userAgent);

        Channel c3 = channels.get(2);
        assertEquals("Match Link 1", c3.name);
        assertEquals("https://playback.example.com/live/match.m3u8", c3.url);
        assertEquals("https://site.live/", c3.referrer);
        assertEquals("https://site.live", c3.origin);
        assertEquals("ChromeUA", c3.userAgent);

        Channel c4 = channels.get(3);
        assertEquals("channel4.ts", c4.name);
        assertEquals("", c4.group);
        assertNull(c4.userAgent);
    }
}
