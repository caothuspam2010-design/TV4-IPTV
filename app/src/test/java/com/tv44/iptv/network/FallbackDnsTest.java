package com.tv44.iptv.network;

import org.junit.Test;

import java.net.InetAddress;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FallbackDnsTest {

    @Test
    public void parseDohJsonAddresses_extractsIpv4Records() {
        String json = "{\"Status\":0,\"Answer\":["
                + "{\"name\":\"example.com.\",\"type\":5,\"TTL\":60,\"data\":\"alias.example.com.\"},"
                + "{\"name\":\"alias.example.com.\",\"type\":1,\"TTL\":60,\"data\":\"104.21.10.5\"},"
                + "{\"name\":\"alias.example.com.\",\"type\":1,\"TTL\":60,\"data\":\"172.67.15.9\"}"
                + "]}";
        List<InetAddress> addrs = FallbackDns.parseDohJsonAddresses(json);
        assertEquals(2, addrs.size());
        assertEquals("104.21.10.5", addrs.get(0).getHostAddress());
        assertEquals("172.67.15.9", addrs.get(1).getHostAddress());
    }

    @Test
    public void isIpLiteral_distinguishesIpsAndDomains() {
        assertTrue(FallbackDns.isIpLiteral("192.168.1.10"));
        assertTrue(FallbackDns.isIpLiteral("1.1.1.1"));
        assertFalse(FallbackDns.isIpLiteral("raw.githubusercontent.com"));
        assertFalse(FallbackDns.isIpLiteral("999.1.1.1"));
    }

    @Test
    public void lanSourceServer_parseFormDecodesUtf8AndUrls() {
        Map<String, String> form = LanSourceServer.parseForm(
                "mode=m3u&name=K%C3%AAnh+Vi%E1%BB%87t&url=https%3A%2F%2Fexample.com%2Flist.m3u%3Fu%3Da%26p%3Db");
        assertEquals("m3u", form.get("mode"));
        assertEquals("Kênh Việt", form.get("name"));
        assertEquals("https://example.com/list.m3u?u=a&p=b", form.get("url"));
    }
}
