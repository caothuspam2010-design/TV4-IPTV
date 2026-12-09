package com.tv44.iptv.network;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tv44.iptv.R;
import com.tv44.iptv.logging.ErrorLogger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Bundles the up-to-date Mozilla root CA store (res/raw/cacert.pem) so that old devices
 * (Android 4.4 - 7.0) can validate modern certificate chains such as Let's Encrypt
 * ISRG Root X1, which are missing from their outdated system trust store.
 */
public final class TrustBundle {
    private static final String PEM_BEGIN = "-----BEGIN CERTIFICATE-----";
    private static final String PEM_END = "-----END CERTIFICATE-----";

    private TrustBundle() {
    }

    /**
     * Returns a trust manager that accepts a chain if either the system trust store
     * or the bundled Mozilla CA store trusts it. Falls back to system-only on failure.
     */
    @Nullable
    public static X509TrustManager createCompositeTrustManager(@NonNull Context context) {
        X509TrustManager system = null;
        X509TrustManager bundled = null;
        try {
            system = trustManagerFor(null);
        } catch (Exception ignored) {
        }
        try {
            byte[] pem = readRaw(context, R.raw.cacert);
            List<X509Certificate> certs = parsePemCertificates(new String(pem, StandardCharsets.UTF_8));
            if (!certs.isEmpty()) {
                KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
                ks.load(null, null);
                int i = 0;
                for (X509Certificate cert : certs) {
                    ks.setCertificateEntry("tv4ca_" + (i++), cert);
                }
                bundled = trustManagerFor(ks);
            }
        } catch (Exception e) {
            ErrorLogger.logError(context, "TLS", "Failed to load bundled CA store", e);
        }
        if (system == null && bundled == null) {
            return null;
        }
        if (system == null) {
            return bundled;
        }
        if (bundled == null) {
            return system;
        }
        return new CompositeTrustManager(system, bundled);
    }

    @NonNull
    public static List<X509Certificate> parsePemCertificates(@NonNull String pemText) throws CertificateException {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        List<X509Certificate> result = new ArrayList<>();
        int searchFrom = 0;
        while (true) {
            int begin = pemText.indexOf(PEM_BEGIN, searchFrom);
            if (begin < 0) {
                break;
            }
            int end = pemText.indexOf(PEM_END, begin);
            if (end < 0) {
                break;
            }
            String body = pemText.substring(begin + PEM_BEGIN.length(), end);
            searchFrom = end + PEM_END.length();
            byte[] der = decodeBase64(body);
            if (der == null || der.length == 0) {
                continue;
            }
            try {
                result.add((X509Certificate) factory.generateCertificate(new ByteArrayInputStream(der)));
            } catch (Exception ignored) {
                // Skip a single malformed certificate rather than failing the whole bundle
            }
        }
        return result;
    }

    @Nullable
    static byte[] decodeBase64(@NonNull String input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(input.length() * 3 / 4);
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            int value;
            if (c >= 'A' && c <= 'Z') {
                value = c - 'A';
            } else if (c >= 'a' && c <= 'z') {
                value = c - 'a' + 26;
            } else if (c >= '0' && c <= '9') {
                value = c - '0' + 52;
            } else if (c == '+' || c == '-') {
                value = 62;
            } else if (c == '/' || c == '_') {
                value = 63;
            } else if (c == '=') {
                break;
            } else if (Character.isWhitespace(c)) {
                continue;
            } else {
                return null;
            }
            buffer = (buffer << 6) | value;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    @NonNull
    private static X509TrustManager trustManagerFor(@Nullable KeyStore keyStore) throws Exception {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(keyStore);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) {
                return (X509TrustManager) tm;
            }
        }
        throw new IllegalStateException("No X509TrustManager available");
    }

    @NonNull
    private static byte[] readRaw(@NonNull Context context, int resId) throws Exception {
        try (InputStream is = context.getResources().openRawResource(resId);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }
    }

    private static final class CompositeTrustManager implements X509TrustManager {
        private final X509TrustManager primary;
        private final X509TrustManager secondary;

        CompositeTrustManager(@NonNull X509TrustManager primary, @NonNull X509TrustManager secondary) {
            this.primary = primary;
            this.secondary = secondary;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkClientTrusted(chain, authType);
            } catch (CertificateException e) {
                secondary.checkClientTrusted(chain, authType);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkServerTrusted(chain, authType);
            } catch (CertificateException primaryError) {
                try {
                    secondary.checkServerTrusted(chain, authType);
                } catch (CertificateException secondaryError) {
                    throw primaryError;
                }
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            Set<X509Certificate> merged = new LinkedHashSet<>();
            merged.addAll(Arrays.asList(primary.getAcceptedIssuers()));
            merged.addAll(Arrays.asList(secondary.getAcceptedIssuers()));
            return merged.toArray(new X509Certificate[0]);
        }
    }
}
