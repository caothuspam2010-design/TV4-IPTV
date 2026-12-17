package com.tv44.iptv.player;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java ISO BMFF CENC (AES-128-CTR) software decryptor for ClearKey DASH streams.
 * Enables playback of ClearKey-encrypted DASH channels (such as In The Box, TV360, VTVPrime)
 * on Android 4.4 (API 19) where platform ClearKey MediaDrm is unavailable, and on newer Android
 * devices when the MPD only advertises Widevine ContentProtection tags.
 */
public final class CencMp4Decryptor {
    private static final Pattern CONTENT_PROTECTION_BLOCK = Pattern.compile(
            "<(?:[a-zA-Z0-9_]+:)?ContentProtection\\b[^>]*>.*?</(?:[a-zA-Z0-9_]+:)?ContentProtection>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTENT_PROTECTION_SELF_CLOSING = Pattern.compile(
            "<(?:[a-zA-Z0-9_]+:)?ContentProtection\\b[^>]*/>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final byte[] PSSH_SENC_UUID = new byte[]{
            (byte) 0xA2, 0x39, 0x4F, 0x52, 0x5A, (byte) 0x9B, 0x4F, 0x14,
            (byte) 0xA2, 0x44, 0x6C, 0x42, 0x7C, 0x64, (byte) 0x8D, (byte) 0xF4
    };

    public static final class TrackInfo {
        public final int ivSize;
        public final int defaultSampleSize;
        @Nullable
        public final String kidHex;

        public TrackInfo(int ivSize, int defaultSampleSize, @Nullable String kidHex) {
            this.ivSize = ivSize;
            this.defaultSampleSize = defaultSampleSize;
            this.kidHex = kidHex;
        }
    }

    public static final class CencState {
        @NonNull
        public final ConcurrentHashMap<String, byte[]> kidToKey = new ConcurrentHashMap<>();
        @NonNull
        public final ConcurrentHashMap<String, TrackInfo> trackByPrefix = new ConcurrentHashMap<>();
        @Nullable
        public volatile byte[] fallbackKey;
        public volatile int defaultIvSize = 8;
        public volatile int defaultSampleSize = 0;
        @Nullable
        public volatile String activeKidHex = null;

        public CencState(@NonNull Map<String, byte[]> initialKeys) {
            addKeys(initialKeys);
        }

        public void addKeys(@NonNull Map<String, byte[]> keys) {
            kidToKey.putAll(keys);
            if (fallbackKey == null) {
                for (byte[] v : keys.values()) {
                    fallbackKey = v;
                    break;
                }
            }
        }

        @Nullable
        public byte[] resolveKey(@Nullable String trackPrefix) {
            if (trackPrefix != null) {
                TrackInfo info = trackByPrefix.get(trackPrefix);
                if (info != null && info.kidHex != null) {
                    byte[] matched = kidToKey.get(info.kidHex);
                    if (matched != null) {
                        return matched;
                    }
                }
            }
            String kid = activeKidHex;
            if (kid != null) {
                byte[] matched = kidToKey.get(kid);
                if (matched != null) {
                    return matched;
                }
            }
            return fallbackKey;
        }

        public int resolveIvSize(@Nullable String trackPrefix) {
            if (trackPrefix != null) {
                TrackInfo info = trackByPrefix.get(trackPrefix);
                if (info != null && (info.ivSize == 8 || info.ivSize == 16)) {
                    return info.ivSize;
                }
            }
            return defaultIvSize;
        }

        public int resolveDefaultSampleSize(@Nullable String trackPrefix) {
            if (trackPrefix != null) {
                TrackInfo info = trackByPrefix.get(trackPrefix);
                if (info != null && info.defaultSampleSize > 0) {
                    return info.defaultSampleSize;
                }
            }
            return defaultSampleSize;
        }
    }

    private CencMp4Decryptor() {
    }

    @NonNull
    public static byte[] transformIfNeeded(@NonNull byte[] data, @NonNull CencState state) {
        return transformIfNeeded(data, state, null);
    }

    @NonNull
    public static byte[] transformIfNeeded(
            @NonNull byte[] data,
            @NonNull CencState state,
            @Nullable String uriString) {
        if (data.length < 8) {
            return data;
        }
        if (looksLikeMpdXml(data)) {
            return stripMpdContentProtection(data);
        }
        String trackPrefix = extractTrackPrefix(uriString);
        if (hasTopLevelBox(data, "moov")) {
            decryptInitSegmentInPlace(data, state, trackPrefix);
            return data;
        }
        if (hasTopLevelBox(data, "moof")) {
            decryptMediaSegmentInPlace(data, state, trackPrefix);
            return data;
        }
        return data;
    }

    @Nullable
    static String extractTrackPrefix(@Nullable String uriString) {
        if (uriString == null || uriString.isEmpty()) {
            return null;
        }
        int q = uriString.indexOf('?');
        String path = q >= 0 ? uriString.substring(0, q) : uriString;
        int slash = path.lastIndexOf('/');
        String file = slash >= 0 ? path.substring(slash + 1) : path;
        int sep = file.indexOf('_');
        if (sep <= 0) {
            sep = file.indexOf('-');
        }
        if (sep > 0) {
            return file.substring(0, sep).toLowerCase(Locale.US);
        }
        return slash > 0 ? path.substring(0, slash).toLowerCase(Locale.US) : null;
    }

    @NonNull
    public static byte[] stripMpdContentProtection(@NonNull byte[] xmlBytes) {
        String xml = new String(xmlBytes, StandardCharsets.UTF_8);
        String stripped = CONTENT_PROTECTION_SELF_CLOSING.matcher(xml).replaceAll("");
        stripped = CONTENT_PROTECTION_BLOCK.matcher(stripped).replaceAll("");
        return stripped.getBytes(StandardCharsets.UTF_8);
    }

    public static void decryptInitSegmentInPlace(
            @NonNull byte[] data,
            @NonNull CencState state,
            @Nullable String trackPrefix) {
        int[] parsedMeta = new int[]{state.defaultIvSize, 0};
        String[] parsedKid = new String[]{null};
        int pos = 0;
        while (pos + 8 <= data.length) {
            int size = readBoxSize(data, pos, data.length);
            if (size < 8) {
                break;
            }
            String type = readType(data, pos + 4);
            if ("moov".equals(type)) {
                processMoov(data, pos + 8, pos + size, state, parsedMeta, parsedKid);
            } else if ("pssh".equals(type)) {
                writeType(data, pos + 4, "free");
            }
            pos += size;
        }
        if (trackPrefix != null) {
            state.trackByPrefix.put(
                    trackPrefix,
                    new TrackInfo(parsedMeta[0], parsedMeta[1], parsedKid[0]));
        }
    }

    public static void decryptMediaSegmentInPlace(
            @NonNull byte[] data,
            @NonNull CencState state,
            @Nullable String trackPrefix) {
        byte[] key = state.resolveKey(trackPrefix);
        if (key == null || key.length != 16) {
            return;
        }
        int pos = 0;
        int currentMoofStart = -1;
        int currentMoofEnd = -1;

        while (pos + 8 <= data.length) {
            int size = readBoxSize(data, pos, data.length);
            if (size < 8) {
                break;
            }
            String type = readType(data, pos + 4);
            if ("moof".equals(type)) {
                currentMoofStart = pos;
                currentMoofEnd = pos + size;
            } else if ("mdat".equals(type) && currentMoofStart >= 0) {
                decryptMoofMdat(data, currentMoofStart, currentMoofEnd, pos, pos + size, key, state, trackPrefix);
                currentMoofStart = -1;
            } else if ("pssh".equals(type)) {
                writeType(data, pos + 4, "free");
            }
            pos += size;
        }
    }

    private static void processMoov(
            @NonNull byte[] data,
            int start,
            int end,
            @NonNull CencState state,
            @NonNull int[] parsedMeta,
            @NonNull String[] parsedKid) {
        int p = start;
        while (p + 8 <= end) {
            int sz = readBoxSize(data, p, end);
            if (sz < 8) {
                break;
            }
            String typ = readType(data, p + 4);
            if ("trak".equals(typ) || "mdia".equals(typ) || "minf".equals(typ) || "stbl".equals(typ)) {
                processMoov(data, p + 8, p + sz, state, parsedMeta, parsedKid);
            } else if ("mvex".equals(typ)) {
                processMvex(data, p + 8, p + sz, state, parsedMeta);
            } else if ("stsd".equals(typ) && sz >= 16) {
                processStsd(data, p + 16, p + sz, state, parsedMeta, parsedKid);
            } else if ("pssh".equals(typ)) {
                writeType(data, p + 4, "free");
            }
            p += sz;
        }
    }

    private static void processMvex(
            @NonNull byte[] data,
            int start,
            int end,
            @NonNull CencState state,
            @NonNull int[] parsedMeta) {
        int p = start;
        while (p + 8 <= end) {
            int sz = readBoxSize(data, p, end);
            if (sz < 8) {
                break;
            }
            String typ = readType(data, p + 4);
            // trex: fullbox(12) + track_id(4) + default_sample_desc_idx(4) + default_dur(4) + default_size(4)
            if ("trex".equals(typ) && sz >= 28) {
                int defSize = readInt32(data, p + 24);
                if (defSize > 0) {
                    state.defaultSampleSize = defSize;
                    parsedMeta[1] = defSize;
                }
            }
            p += sz;
        }
    }

    private static void processStsd(
            @NonNull byte[] data,
            int start,
            int end,
            @NonNull CencState state,
            @NonNull int[] parsedMeta,
            @NonNull String[] parsedKid) {
        int p = start;
        while (p + 8 <= end) {
            int sz = readBoxSize(data, p, end);
            if (sz < 8) {
                break;
            }
            String typ = readType(data, p + 4);
            int childStart = -1;
            if ("encv".equals(typ)) {
                childStart = p + 8 + 78; // VisualSampleEntry header = 78 bytes
            } else if ("enca".equals(typ)) {
                childStart = p + 8 + 28; // AudioSampleEntry header = 28 bytes
            }
            if (childStart > 0 && childStart < p + sz) {
                String originalFormat = findAndStripSinf(data, childStart, p + sz, state, parsedMeta, parsedKid);
                if (originalFormat != null && originalFormat.length() == 4) {
                    writeType(data, p + 4, originalFormat);
                }
            }
            p += sz;
        }
    }

    @Nullable
    private static String findAndStripSinf(
            @NonNull byte[] data,
            int start,
            int end,
            @NonNull CencState state,
            @NonNull int[] parsedMeta,
            @NonNull String[] parsedKid) {
        String originalFormat = null;
        int p = start;
        while (p + 8 <= end) {
            int sz = readBoxSize(data, p, end);
            if (sz < 8) {
                break;
            }
            String typ = readType(data, p + 4);
            if ("sinf".equals(typ)) {
                originalFormat = parseSinf(data, p + 8, p + sz, state, parsedMeta, parsedKid);
                // Neutralize sinf in-place so box offsets stay 100% unchanged
                writeType(data, p + 4, "free");
            }
            p += sz;
        }
        return originalFormat;
    }

    @Nullable
    private static String parseSinf(
            @NonNull byte[] data,
            int start,
            int end,
            @NonNull CencState state,
            @NonNull int[] parsedMeta,
            @NonNull String[] parsedKid) {
        String frma = null;
        int p = start;
        while (p + 8 <= end) {
            int sz = readBoxSize(data, p, end);
            if (sz < 8) {
                break;
            }
            String typ = readType(data, p + 4);
            if ("frma".equals(typ) && sz >= 12) {
                frma = readType(data, p + 8);
            } else if ("schi".equals(typ)) {
                parseSchi(data, p + 8, p + sz, state, parsedMeta, parsedKid);
            }
            p += sz;
        }
        return frma;
    }

    private static void parseSchi(
            @NonNull byte[] data,
            int start,
            int end,
            @NonNull CencState state,
            @NonNull int[] parsedMeta,
            @NonNull String[] parsedKid) {
        int p = start;
        while (p + 8 <= end) {
            int sz = readBoxSize(data, p, end);
            if (sz < 8) {
                break;
            }
            String typ = readType(data, p + 4);
            if ("tenc".equals(typ) && sz >= 32) {
                int ivSize = data[p + 15] & 0xFF;
                if (ivSize == 8 || ivSize == 16) {
                    state.defaultIvSize = ivSize;
                    parsedMeta[0] = ivSize;
                }
                String kidHex = bytesToHex(data, p + 16, 16);
                state.activeKidHex = kidHex;
                parsedKid[0] = kidHex;
            }
            p += sz;
        }
    }

    private static void decryptMoofMdat(
            @NonNull byte[] data,
            int moofStart,
            int moofEnd,
            int mdatStart,
            int mdatEnd,
            @NonNull byte[] key,
            @NonNull CencState state,
            @Nullable String trackPrefix) {
        int p = moofStart + 8;
        while (p + 8 <= moofEnd) {
            int sz = readBoxSize(data, p, moofEnd);
            if (sz < 8) {
                break;
            }
            String typ = readType(data, p + 4);
            if ("traf".equals(typ)) {
                decryptTraf(data, moofStart, p + 8, p + sz, mdatStart + 8, mdatEnd, key, state, trackPrefix);
            } else if ("pssh".equals(typ)) {
                writeType(data, p + 4, "free");
            }
            p += sz;
        }
    }

    private static void decryptTraf(
            @NonNull byte[] data,
            int moofStart,
            int trafStart,
            int trafEnd,
            int mdatPayloadStart,
            int mdatEnd,
            @NonNull byte[] key,
            @NonNull CencState state,
            @Nullable String trackPrefix) {
        int tfhdDefaultSampleSize = state.resolveDefaultSampleSize(trackPrefix);
        long baseDataOffset = moofStart;

        int sencStart = -1;
        int sencEnd = -1;
        int sencFlags = 0;
        int sencPayloadStart = -1;

        List<int[]> truns = new ArrayList<>(); // {start, end}
        List<Integer> boxesToFree = new ArrayList<>();

        int p = trafStart;
        while (p + 8 <= trafEnd) {
            int sz = readBoxSize(data, p, trafEnd);
            if (sz < 8) {
                break;
            }
            String typ = readType(data, p + 4);
            if ("tfhd".equals(typ) && sz >= 16) {
                int flags = readUint24(data, p + 9);
                int off = p + 16; // after fullbox(12) + track_id(4)
                if ((flags & 0x000001) != 0 && off + 8 <= p + sz) {
                    baseDataOffset = readInt64(data, off);
                    off += 8;
                }
                if ((flags & 0x000002) != 0) {
                    off += 4; // sample_description_index
                }
                if ((flags & 0x000008) != 0) {
                    off += 4; // default_sample_duration
                }
                if ((flags & 0x000010) != 0 && off + 4 <= p + sz) {
                    tfhdDefaultSampleSize = readInt32(data, off);
                }
            } else if ("trun".equals(typ) && sz >= 16) {
                truns.add(new int[]{p, p + sz});
            } else if ("senc".equals(typ) && sz >= 16) {
                sencStart = p;
                sencEnd = p + sz;
                sencFlags = readUint24(data, p + 9);
                sencPayloadStart = p + 12; // sample_count starts at p+12
                boxesToFree.add(p);
            } else if ("uuid".equals(typ) && sz >= 32 && matchesSencUuid(data, p + 8)) {
                sencStart = p;
                sencEnd = p + sz;
                sencFlags = readUint24(data, p + 25);
                sencPayloadStart = p + 28; // after header(8)+uuid(16)+ver(1)+flags(3)
                boxesToFree.add(p);
            } else if ("saiz".equals(typ) || "saio".equals(typ) || "pssh".equals(typ)) {
                boxesToFree.add(p);
            }
            p += sz;
        }

        if (sencStart < 0 || truns.isEmpty()) {
            return;
        }

        // Gather all sample offsets & sizes from trun boxes
        List<int[]> samples = new ArrayList<>(); // {offsetInData, sampleSize}
        int runningOffset = mdatPayloadStart;
        for (int[] trun : truns) {
            int tp = trun[0];
            int tend = trun[1];
            int flags = readUint24(data, tp + 9);
            int count = readInt32(data, tp + 12);
            int off = tp + 16;
            if ((flags & 0x000001) != 0 && off + 4 <= tend) {
                int dataOffset = readInt32(data, off);
                off += 4;
                runningOffset = (int) (baseDataOffset + dataOffset);
            }
            if ((flags & 0x000004) != 0) {
                off += 4; // first_sample_flags
            }
            boolean hasDuration = (flags & 0x000100) != 0;
            boolean hasSize = (flags & 0x000200) != 0;
            boolean hasFlags = (flags & 0x000400) != 0;
            boolean hasCto = (flags & 0x000800) != 0;
            for (int i = 0; i < count; i++) {
                if (hasDuration) {
                    off += 4;
                }
                int sampleSize = tfhdDefaultSampleSize;
                if (hasSize && off + 4 <= tend) {
                    sampleSize = readInt32(data, off);
                    off += 4;
                }
                if (hasFlags) {
                    off += 4;
                }
                if (hasCto) {
                    off += 4;
                }
                samples.add(new int[]{runningOffset, sampleSize});
                runningOffset += sampleSize;
            }
        }

        int sencCount = readInt32(data, sencPayloadStart);
        int sencCursor = sencPayloadStart + 4;
        boolean useSubsamples = (sencFlags & 0x02) != 0;
        int ivSize = state.resolveIvSize(trackPrefix);
        if (!useSubsamples && sencCount > 0) {
            int remaining = sencEnd - sencCursor;
            if (remaining == sencCount * 16) {
                ivSize = 16;
            } else if (remaining == sencCount * 8) {
                ivSize = 8;
            }
        }

        try {
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            SecretKeySpec keySpec = new SecretKeySpec(key, "AES");
            byte[] iv16 = new byte[16];

            int n = Math.min(sencCount, samples.size());
            for (int i = 0; i < n; i++) {
                if (sencCursor + ivSize > sencEnd) {
                    break;
                }
                Arrays.fill(iv16, (byte) 0);
                System.arraycopy(data, sencCursor, iv16, 0, ivSize);
                sencCursor += ivSize;

                int sampleOffset = samples.get(i)[0];
                int sampleSize = samples.get(i)[1];
                if (sampleOffset < 0 || sampleOffset + sampleSize > mdatEnd) {
                    break;
                }

                cipher.init(Cipher.DECRYPT_MODE, keySpec, new IvParameterSpec(iv16));

                if (useSubsamples) {
                    if (sencCursor + 2 > sencEnd) {
                        break;
                    }
                    int subCount = readUint16(data, sencCursor);
                    sencCursor += 2;
                    int cur = sampleOffset;
                    for (int s = 0; s < subCount; s++) {
                        if (sencCursor + 6 > sencEnd) {
                            break;
                        }
                        int clearBytes = readUint16(data, sencCursor);
                        int encryptedBytes = readInt32(data, sencCursor + 2);
                        sencCursor += 6;
                        cur += clearBytes;
                        if (encryptedBytes > 0 && cur + encryptedBytes <= mdatEnd) {
                            cipher.update(data, cur, encryptedBytes, data, cur);
                            cur += encryptedBytes;
                        }
                    }
                } else if (sampleSize > 0) {
                    cipher.update(data, sampleOffset, sampleSize, data, sampleOffset);
                }
            }

            for (int boxPos : boxesToFree) {
                writeType(data, boxPos + 4, "free");
            }
        } catch (Exception ignored) {
            // Leave data untouched if cipher fails unexpectedly
        }
    }

    private static boolean looksLikeMpdXml(@NonNull byte[] data) {
        int i = 0;
        while (i < data.length && i < 64) {
            byte b = data[i];
            if (b == ' ' || b == '\t' || b == '\r' || b == '\n'
                    || (i == 0 && (b & 0xFF) == 0xEF)) {
                if (i == 0 && data.length >= 3
                        && (data[0] & 0xFF) == 0xEF
                        && (data[1] & 0xFF) == 0xBB
                        && (data[2] & 0xFF) == 0xBF) {
                    i = 3;
                    continue;
                }
                i++;
                continue;
            }
            return b == '<';
        }
        return false;
    }

    private static boolean hasTopLevelBox(@NonNull byte[] data, @NonNull String targetType) {
        int pos = 0;
        while (pos + 8 <= data.length) {
            int size = readBoxSize(data, pos, data.length);
            if (size < 8) {
                return false;
            }
            if (targetType.equals(readType(data, pos + 4))) {
                return true;
            }
            pos += size;
        }
        return false;
    }

    private static boolean matchesSencUuid(@NonNull byte[] data, int offset) {
        for (int i = 0; i < 16; i++) {
            if (data[offset + i] != PSSH_SENC_UUID[i]) {
                return false;
            }
        }
        return true;
    }

    private static int readBoxSize(@NonNull byte[] data, int offset, int limit) {
        int size = readInt32(data, offset);
        if (size == 0) {
            return limit - offset;
        }
        if (size < 8 || offset + size > limit) {
            return -1;
        }
        return size;
    }

    @NonNull
    private static String readType(@NonNull byte[] data, int offset) {
        return new String(data, offset, 4, StandardCharsets.US_ASCII);
    }

    private static void writeType(@NonNull byte[] data, int offset, @NonNull String fourCc) {
        data[offset] = (byte) fourCc.charAt(0);
        data[offset + 1] = (byte) fourCc.charAt(1);
        data[offset + 2] = (byte) fourCc.charAt(2);
        data[offset + 3] = (byte) fourCc.charAt(3);
    }

    private static int readUint16(@NonNull byte[] data, int off) {
        return ((data[off] & 0xFF) << 8) | (data[off + 1] & 0xFF);
    }

    private static int readUint24(@NonNull byte[] data, int off) {
        return ((data[off] & 0xFF) << 16)
                | ((data[off + 1] & 0xFF) << 8)
                | (data[off + 2] & 0xFF);
    }

    private static int readInt32(@NonNull byte[] data, int off) {
        return ((data[off] & 0xFF) << 24)
                | ((data[off + 1] & 0xFF) << 16)
                | ((data[off + 2] & 0xFF) << 8)
                | (data[off + 3] & 0xFF);
    }

    private static long readInt64(@NonNull byte[] data, int off) {
        return (((long) readInt32(data, off)) << 32) | (readInt32(data, off + 4) & 0xFFFFFFFFL);
    }

    @NonNull
    private static String bytesToHex(@NonNull byte[] data, int off, int len) {
        StringBuilder sb = new StringBuilder(len * 2);
        for (int i = 0; i < len; i++) {
            sb.append(String.format(Locale.US, "%02x", data[off + i] & 0xFF));
        }
        return sb.toString();
    }
}
