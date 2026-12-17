package com.tv44.iptv.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ClearKeyHelperTest {

    @Test
    public void buildClearKeyJwkJson_convertsHexPairToBase64UrlJwk() {
        String jwk = ClearKeyHelper.buildClearKeyJwkJson(
                "a7c942778e874d43be92b8d0a0cd11b4:6d54358306571658ffdb952c6560688b");
        assertEquals(
                "{\"keys\":[{\"kty\":\"oct\",\"k\":\"bVQ1gwZXFlj_25UsZWBoiw\",\"kid\":\"p8lCd46HTUO-krjQoM0RtA\"}],\"type\":\"temporary\"}",
                jwk);
    }

    @Test
    public void buildClearKeyJwkJson_passesThroughRawJsonAndRejectsInvalid() {
        String raw = "{\"keys\":[{\"kty\":\"oct\",\"k\":\"abc\",\"kid\":\"def\"}]}";
        assertEquals(raw, ClearKeyHelper.buildClearKeyJwkJson(raw));
        assertNull(ClearKeyHelper.buildClearKeyJwkJson("not-a-key"));
        assertTrue(ClearKeyHelper.isHttpLicenseUrl("https://license.example.com/ck"));
        assertFalse(ClearKeyHelper.isHttpLicenseUrl("a7c942778e874d43be92b8d0a0cd11b4:6d54358306571658ffdb952c6560688b"));

        String jwkPayload = "{\"keys\":[{\"kty\":\"oct\",\"kid\":\"pOWHzfzITZancmgEkMMfJQ\",\"k\":\"L5X4vft1TPGiVmsLDHbMhg\"}],\"type\":\"temporary\"}";
        java.util.Map<String, byte[]> parsed = ClearKeyHelper.parseJwkKeyMap(jwkPayload);
        assertEquals(1, parsed.size());
        assertEquals(16, parsed.values().iterator().next().length);
    }
}
