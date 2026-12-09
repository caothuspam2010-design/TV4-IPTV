package com.tv44.iptv.player;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CencMp4DecryptorTest {

    @Test
    public void stripMpdContentProtection_removesBothSelfClosingAndBlockTags() {
        String mpd = "<?xml version=\"1.0\"?>\n"
                + "<MPD><Period><AdaptationSet mimeType=\"video/mp4\">\n"
                + "  <ContentProtection schemeIdUri=\"urn:mpeg:dash:mp4protection:2011\" value=\"cenc\" />\n"
                + "  <ContentProtection value=\"Widevine\" schemeIdUri=\"urn:uuid:edef8ba9\">\n"
                + "    <cenc:pssh>AAAA</cenc:pssh>\n"
                + "  </ContentProtection>\n"
                + "  <Representation id=\"V0\" />\n"
                + "</AdaptationSet></Period></MPD>";

        byte[] out = CencMp4Decryptor.transformIfNeeded(
                mpd.getBytes(StandardCharsets.UTF_8),
                new CencMp4Decryptor.CencState(ClearKeyHelper.parseHexKeyMap(
                        "a7c942778e874d43be92b8d0a0cd11b4:6d54358306571658ffdb952c6560688b")));
        String stripped = new String(out, StandardCharsets.UTF_8);

        assertFalse(stripped.contains("ContentProtection"));
        assertFalse(stripped.contains("cenc:pssh"));
        assertTrue(stripped.contains("<Representation id=\"V0\" />"));
    }

    @Test
    public void decryptMediaSegment_recoversSubsampleAndFullSamplePlaintext() throws Exception {
        String pair = "a7c942778e874d43be92b8d0a0cd11b4:6d54358306571658ffdb952c6560688b";
        Map<String, byte[]> keyMap = ClearKeyHelper.parseHexKeyMap(pair);
        byte[] key = keyMap.get("a7c942778e874d43be92b8d0a0cd11b4");
        CencMp4Decryptor.CencState state = new CencMp4Decryptor.CencState(keyMap);

        // Plaintext sample: 8 clear bytes + 32 encrypted bytes = 40 bytes
        byte[] plaintext = new byte[40];
        for (int i = 0; i < plaintext.length; i++) {
            plaintext[i] = (byte) (i + 1);
        }
        byte[] iv8 = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
        byte[] iv16 = new byte[16];
        System.arraycopy(iv8, 0, iv16, 0, 8);

        byte[] encryptedPayload = Arrays.copyOf(plaintext, plaintext.length);
        Cipher enc = Cipher.getInstance("AES/CTR/NoPadding");
        enc.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv16));
        enc.update(encryptedPayload, 8, 32, encryptedPayload, 8);

        // Build minimal moof(traf(trun + senc)) + mdat
        // trun: 16B header + 4B data_offset + 4B sample_size = 24B
        // senc: 16B header + 8B iv + 2B subCount(1) + 2B clear(8) + 4B enc(32) = 32B
        // traf: 8 + 24 + 32 = 64B
        // moof: 8 + 64 = 72B
        // mdat payload starts at 72 + 8 = 80
        ByteArrayOutputStream seg = new ByteArrayOutputStream();
        writeBoxHeader(seg, 72, "moof");
        writeBoxHeader(seg, 64, "traf");
        // trun flags=0x201 (data_offset + sample_size), count=1
        writeBoxHeader(seg, 24, "trun");
        writeInt32(seg, 0x00000201);
        writeInt32(seg, 1);
        writeInt32(seg, 80); // data_offset relative to moof start
        writeInt32(seg, 40); // sample_size
        // senc flags=0x2 (subsamples), count=1
        writeBoxHeader(seg, 32, "senc");
        writeInt32(seg, 0x00000002);
        writeInt32(seg, 1);
        seg.write(iv8);
        writeUint16(seg, 1); // 1 subsample
        writeUint16(seg, 8); // clearBytes
        writeInt32(seg, 32); // encryptedBytes
        // mdat
        writeBoxHeader(seg, 8 + 40, "mdat");
        seg.write(encryptedPayload);

        byte[] segmentBytes = seg.toByteArray();
        CencMp4Decryptor.transformIfNeeded(segmentBytes, state);

        byte[] recovered = Arrays.copyOfRange(segmentBytes, 80, 120);
        assertArrayEquals(plaintext, recovered);
        // senc box type should be neutralized to "free"
        assertEquals("free", new String(segmentBytes, 44, 4, StandardCharsets.US_ASCII));
    }

    private static void writeBoxHeader(ByteArrayOutputStream out, int size, String type) {
        writeInt32(out, size);
        out.write(type.charAt(0));
        out.write(type.charAt(1));
        out.write(type.charAt(2));
        out.write(type.charAt(3));
    }

    private static void writeInt32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeUint16(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }
}
