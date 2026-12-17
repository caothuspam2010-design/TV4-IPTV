package com.tv44.iptv.player;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class ClearKeyHelper {
    private static final char[] BASE64_URL_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

    private ClearKeyHelper() {
    }

    public static boolean isHttpLicenseUrl(@Nullable String licenseKey) {
        if (licenseKey == null) {
            return false;
        }
        String lower = licenseKey.trim().toLowerCase(Locale.US);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    /**
     * Converts a ClearKey license_key value ("kidHex:keyHex", comma-separated pairs, or raw JWK JSON)
     * into a standard W3C ClearKey JWK Set JSON string for Media3 LocalMediaDrmCallback.
     */
    @Nullable
    public static String buildClearKeyJwkJson(@Nullable String licenseKey) {
        if (licenseKey == null) {
            return null;
        }
        String trimmed = licenseKey.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("{")) {
            return trimmed;
        }

        String[] pairs = trimmed.split(",");
        StringBuilder keysJson = new StringBuilder();
        keysJson.append("{\"keys\":[");
        int count = 0;

        for (String pair : pairs) {
            int colon = pair.indexOf(':');
            if (colon <= 0 || colon >= pair.length() - 1) {
                continue;
            }
            String kidHex = pair.substring(0, colon).trim().replace("-", "");
            String keyHex = pair.substring(colon + 1).trim().replace("-", "");
            byte[] kidBytes = hexToBytes(kidHex);
            byte[] keyBytes = hexToBytes(keyHex);
            if (kidBytes == null || keyBytes == null || kidBytes.length == 0 || keyBytes.length == 0) {
                continue;
            }
            if (count > 0) {
                keysJson.append(',');
            }
            keysJson.append("{\"kty\":\"oct\",\"k\":\"")
                    .append(encodeBase64UrlNoPad(keyBytes))
                    .append("\",\"kid\":\"")
                    .append(encodeBase64UrlNoPad(kidBytes))
                    .append("\"}");
            count++;
        }

        if (count == 0) {
            return null;
        }
        keysJson.append("],\"type\":\"temporary\"}");
        return keysJson.toString();
    }

    /**
     * Parses ClearKey "kidHex:keyHex" (or comma-separated pairs) into a map of lowercase 32-char
     * hex KID -> 16-byte AES-128 key.
     */
    @NonNull
    public static Map<String, byte[]> parseHexKeyMap(@Nullable String licenseKey) {
        Map<String, byte[]> map = new LinkedHashMap<>();
        if (licenseKey == null) {
            return map;
        }
        String trimmed = licenseKey.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("{") || isHttpLicenseUrl(trimmed)) {
            return map;
        }
        String[] pairs = trimmed.split(",");
        for (String pair : pairs) {
            int colon = pair.indexOf(':');
            if (colon <= 0 || colon >= pair.length() - 1) {
                continue;
            }
            String kidHex = pair.substring(0, colon).trim().replace("-", "").toLowerCase(Locale.US);
            String keyHex = pair.substring(colon + 1).trim().replace("-", "").toLowerCase(Locale.US);
            byte[] kidBytes = hexToBytes(kidHex);
            byte[] keyBytes = hexToBytes(keyHex);
            if (kidBytes != null && keyBytes != null && keyBytes.length == 16) {
                map.put(kidHex, keyBytes);
            }
        }
        return map;
    }

    /**
     * Parses a W3C ClearKey JWK Set JSON ("{"keys":[{"kid":"...","k":"..."}]}")
     * into a map of lowercase hex KID -> 16-byte AES-128 key.
     */
    @NonNull
    public static Map<String, byte[]> parseJwkKeyMap(@Nullable String jwkJson) {
        Map<String, byte[]> map = new LinkedHashMap<>();
        if (jwkJson == null) {
            return map;
        }
        String trimmed = jwkJson.trim();
        if (!trimmed.startsWith("{")) {
            return map;
        }
        try {
            JSONObject root = new JSONObject(trimmed);
            JSONArray keys = root.optJSONArray("keys");
            if (keys == null) {
                return map;
            }
            for (int i = 0; i < keys.length(); i++) {
                JSONObject item = keys.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String kidB64 = item.optString("kid", "").trim();
                String keyB64 = item.optString("k", "").trim();
                byte[] kidBytes = decodeBase64Url(kidB64);
                byte[] keyBytes = decodeBase64Url(keyB64);
                if (kidBytes != null && keyBytes != null && keyBytes.length == 16) {
                    map.put(bytesToHex(kidBytes), keyBytes);
                }
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    @NonNull
    public static Map<String, byte[]> parseAnyLocalKeyMap(@Nullable String licenseKey) {
        if (licenseKey == null) {
            return new LinkedHashMap<>();
        }
        String trimmed = licenseKey.trim();
        if (trimmed.startsWith("{")) {
            return parseJwkKeyMap(trimmed);
        }
        return parseHexKeyMap(trimmed);
    }

    @Nullable
    static byte[] decodeBase64Url(@Nullable String input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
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
    private static String bytesToHex(@NonNull byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    @Nullable
    static byte[] hexToBytes(@NonNull String hex) {
        int len = hex.length();
        if (len == 0 || (len % 2) != 0) {
            return null;
        }
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int hi = Character.digit(hex.charAt(i), 16);
            int lo = Character.digit(hex.charAt(i + 1), 16);
            if (hi < 0 || lo < 0) {
                return null;
            }
            out[i / 2] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    @NonNull
    static String encodeBase64UrlNoPad(@NonNull byte[] data) {
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i < data.length) {
            int b0 = data[i++] & 0xFF;
            int remaining = data.length - i;
            if (remaining >= 2) {
                int b1 = data[i++] & 0xFF;
                int b2 = data[i++] & 0xFF;
                sb.append(BASE64_URL_ALPHABET[b0 >>> 2]);
                sb.append(BASE64_URL_ALPHABET[((b0 & 0x03) << 4) | (b1 >>> 4)]);
                sb.append(BASE64_URL_ALPHABET[((b1 & 0x0F) << 2) | (b2 >>> 6)]);
                sb.append(BASE64_URL_ALPHABET[b2 & 0x3F]);
            } else if (remaining == 1) {
                int b1 = data[i++] & 0xFF;
                sb.append(BASE64_URL_ALPHABET[b0 >>> 2]);
                sb.append(BASE64_URL_ALPHABET[((b0 & 0x03) << 4) | (b1 >>> 4)]);
                sb.append(BASE64_URL_ALPHABET[(b1 & 0x0F) << 2]);
            } else {
                sb.append(BASE64_URL_ALPHABET[b0 >>> 2]);
                sb.append(BASE64_URL_ALPHABET[(b0 & 0x03) << 4]);
            }
        }
        return sb.toString();
    }
}
