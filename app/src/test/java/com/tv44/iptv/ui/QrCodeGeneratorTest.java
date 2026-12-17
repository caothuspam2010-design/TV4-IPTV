package com.tv44.iptv.ui;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class QrCodeGeneratorTest {

    @Test
    public void encodeMatrix_generatesValidVersion2QrForLanUrl() {
        boolean[][] m = QrCodeGenerator.encodeMatrix("http://192.168.1.15:8899");
        assertNotNull(m);
        // 24 bytes fits QR Version 2 (25x25 modules)
        assertEquals(25, m.length);
        assertEquals(25, m[0].length);

        // Top-left finder center (3,3) and outer ring (0,0) must be dark, inner white ring (1,1) light
        assertTrue(m[0][0]);
        assertTrue(m[3][3]);
        assertTrue(!m[1][1]);
        // Dark module at (x=8, y=size-8)
        assertTrue(m[m.length - 8][8]);
    }
}
