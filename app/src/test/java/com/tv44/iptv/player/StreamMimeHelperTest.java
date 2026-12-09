package com.tv44.iptv.player;

import androidx.media3.common.MimeTypes;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;

public class StreamMimeHelperTest {

    @Test
    public void buildMimeCandidates_detectsExplicitAndDynamicGatewayUrls() {
        assertEquals(
                Collections.singletonList(MimeTypes.APPLICATION_M3U8),
                StreamMimeHelper.buildMimeCandidates("https://cdn.example.com/live/vtv1.m3u8?sign=abc"));

        assertEquals(
                Collections.singletonList(MimeTypes.APPLICATION_MPD),
                StreamMimeHelper.buildMimeCandidates("https://vod.example.com/stream.mpd?expires=123"));

        assertEquals(
                Collections.singletonList(StreamMimeHelper.MIME_AUTO),
                StreamMimeHelper.buildMimeCandidates("https://vmttv.dpdns.org/Error.mp4"));

        assertEquals(
                Collections.singletonList(StreamMimeHelper.MIME_AUTO),
                StreamMimeHelper.buildMimeCandidates("rtsp://192.168.1.50:554/stream1"));

        assertEquals(
                Arrays.asList(
                        MimeTypes.APPLICATION_M3U8,
                        MimeTypes.APPLICATION_MPD,
                        StreamMimeHelper.MIME_AUTO),
                StreamMimeHelper.buildMimeCandidates(
                        "https://tv.vietanhtv.top/fptplay/getlink.php?id=vtv1&expires=1796858406&token=99bb"));
    }
}
