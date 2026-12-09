package com.tv44.iptv.network;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.cert.X509Certificate;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

public class TrustBundleTest {

    @Test
    public void decodeBase64_handlesWhitespaceAndPadding() {
        assertArrayEquals(
                "hello".getBytes(StandardCharsets.US_ASCII),
                TrustBundle.decodeBase64("aGVs\nbG8="));
    }

    @Test
    public void parsePemCertificates_loadsBundledMozillaStoreWithIsrgRootX1() throws Exception {
        File pemFile = new File("src/main/res/raw/cacert.pem");
        String pem = new String(Files.readAllBytes(pemFile.toPath()), StandardCharsets.US_ASCII);

        List<X509Certificate> certs = TrustBundle.parsePemCertificates(pem);

        assertTrue("Expected >100 root CAs, got " + certs.size(), certs.size() > 100);
        boolean hasIsrgRootX1 = false;
        for (X509Certificate cert : certs) {
            if (cert.getSubjectX500Principal().getName().contains("CN=ISRG Root X1")) {
                hasIsrgRootX1 = true;
                break;
            }
        }
        assertTrue("Bundle must contain ISRG Root X1 (Let's Encrypt)", hasIsrgRootX1);

        java.security.KeyStore ks = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
        ks.load(null, null);
        int i = 0;
        for (X509Certificate cert : certs) {
            ks.setCertificateEntry("ca_" + (i++), cert);
        }
        javax.net.ssl.TrustManagerFactory tmf = javax.net.ssl.TrustManagerFactory.getInstance(
                javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        assertTrue(tmf.getTrustManagers().length > 0);
    }
}
