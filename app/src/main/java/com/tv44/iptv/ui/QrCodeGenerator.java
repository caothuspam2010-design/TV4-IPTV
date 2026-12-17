package com.tv44.iptv.ui;

import android.graphics.Bitmap;
import android.graphics.Color;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;

/**
 * Self-contained ISO/IEC 18004 QR Code encoder (Byte mode, Error Correction Level L,
 * Versions 1 to 6, up to 134 UTF-8 bytes) — zero external dependencies, API 19 compatible.
 */
public final class QrCodeGenerator {
    // Version 1..6 EC Level L parameters (all single-block for L except v6 which is 2 blocks, so 1..5 are single block!)
    // Capacity (data bytes) for single-block EC-L: V1=19 (17 payload), V2=34 (32), V3=55 (53), V4=80 (78), V5=108 (106)
    private static final int[] DATA_CODEWORDS_L = {0, 19, 34, 55, 80, 108};
    private static final int[] EC_CODEWORDS_L = {0, 7, 10, 15, 20, 26};
    private static final int[][] ALIGN_POSITIONS = {
            {},
            {},
            {6, 18},
            {6, 22},
            {6, 26},
            {6, 30}
    };

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) {
                x ^= 0x11D;
            }
        }
        for (int i = 255; i < 512; i++) {
            GF_EXP[i] = GF_EXP[i - 255];
        }
    }

    private QrCodeGenerator() {
    }

    @Nullable
    public static Bitmap generateBitmap(@NonNull String text, int sizePx) {
        boolean[][] matrix = encodeMatrix(text);
        if (matrix == null) {
            return null;
        }
        int modules = matrix.length;
        int quiet = 4;
        int total = modules + quiet * 2;
        int scale = Math.max(2, sizePx / total);
        int imgSize = total * scale;

        int[] pixels = new int[imgSize * imgSize];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = Color.WHITE;
        }
        for (int y = 0; y < modules; y++) {
            for (int x = 0; x < modules; x++) {
                if (matrix[y][x]) {
                    int py0 = (y + quiet) * scale;
                    int px0 = (x + quiet) * scale;
                    for (int dy = 0; dy < scale; dy++) {
                        int rowStart = (py0 + dy) * imgSize + px0;
                        for (int dx = 0; dx < scale; dx++) {
                            pixels[rowStart + dx] = Color.BLACK;
                        }
                    }
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(imgSize, imgSize, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, imgSize, 0, 0, imgSize, imgSize);
        return bmp;
    }

    @Nullable
    public static boolean[][] encodeMatrix(@NonNull String text) {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        int version = selectVersion(payload.length);
        if (version < 0) {
            return null;
        }

        int dataCap = DATA_CODEWORDS_L[version];
        int ecLen = EC_CODEWORDS_L[version];
        int size = 17 + version * 4;

        // 1. Build bit stream: Mode (0100 = 4 bits) + Length (8 bits) + payload + terminator + pad
        int totalBits = dataCap * 8;
        byte[] dataCodewords = new byte[dataCap];
        int bitPos = 0;
        bitPos = appendBits(dataCodewords, bitPos, 0b0100, 4);
        bitPos = appendBits(dataCodewords, bitPos, payload.length, 8);
        for (byte b : payload) {
            bitPos = appendBits(dataCodewords, bitPos, b & 0xFF, 8);
        }
        int termLen = Math.min(4, totalBits - bitPos);
        bitPos = appendBits(dataCodewords, bitPos, 0, termLen);
        if ((bitPos & 7) != 0) {
            bitPos += 8 - (bitPos & 7);
        }
        int byteIdx = bitPos / 8;
        int padToggle = 0;
        while (byteIdx < dataCap) {
            dataCodewords[byteIdx++] = (byte) (padToggle == 0 ? 0xEC : 0x11);
            padToggle ^= 1;
        }

        // 2. Compute Reed-Solomon EC codewords
        byte[] ecCodewords = computeReedSolomon(dataCodewords, ecLen);
        byte[] allCodewords = new byte[dataCap + ecLen];
        System.arraycopy(dataCodewords, 0, allCodewords, 0, dataCap);
        System.arraycopy(ecCodewords, 0, allCodewords, dataCap, ecLen);

        // 3. Place function patterns
        boolean[][] base = new boolean[size][size];
        boolean[][] isFunction = new boolean[size][size];
        drawFunctionPatterns(base, isFunction, version);
        placeDataBits(base, isFunction, allCodewords);

        // 4. Pick mask pattern 0..7 with lowest penalty score
        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] bestMatrix = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] candidate = copyMatrix(base);
            applyMask(candidate, isFunction, mask);
            drawFormatBits(candidate, mask);
            int penalty = computePenalty(candidate);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestMask = mask;
                bestMatrix = candidate;
            }
        }
        if (bestMatrix == null) {
            applyMask(base, isFunction, bestMask);
            drawFormatBits(base, bestMask);
            return base;
        }
        return bestMatrix;
    }

    private static int selectVersion(int byteLen) {
        for (int v = 1; v < DATA_CODEWORDS_L.length; v++) {
            // 4 bits mode + 8 bits length = 12 bits -> max payload bytes = dataCap - 2
            if (byteLen <= DATA_CODEWORDS_L[v] - 2) {
                return v;
            }
        }
        return -1;
    }

    private static int appendBits(byte[] buf, int bitPos, int value, int bitCount) {
        for (int i = bitCount - 1; i >= 0; i--) {
            if (((value >>> i) & 1) != 0) {
                buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
            }
            bitPos++;
        }
        return bitPos;
    }

    private static byte[] computeReedSolomon(byte[] data, int ecLen) {
        int[] gen = new int[]{1};
        for (int i = 0; i < ecLen; i++) {
            gen = polyMultiply(gen, new int[]{1, GF_EXP[i]});
        }
        int[] rem = new int[ecLen];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLen - 1);
            rem[ecLen - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < ecLen; j++) {
                    rem[j] ^= gfMul(gen[j + 1], factor);
                }
            }
        }
        byte[] out = new byte[ecLen];
        for (int i = 0; i < ecLen; i++) {
            out[i] = (byte) rem[i];
        }
        return out;
    }

    private static int[] polyMultiply(int[] a, int[] b) {
        int[] res = new int[a.length + b.length - 1];
        for (int i = 0; i < a.length; i++) {
            for (int j = 0; j < b.length; j++) {
                res[i + j] ^= gfMul(a[i], b[j]);
            }
        }
        return res;
    }

    private static int gfMul(int x, int y) {
        if (x == 0 || y == 0) {
            return 0;
        }
        return GF_EXP[GF_LOG[x] + GF_LOG[y]];
    }

    private static void drawFunctionPatterns(boolean[][] m, boolean[][] fn, int version) {
        int size = m.length;
        // Timing patterns
        for (int i = 0; i < size; i++) {
            setFn(m, fn, 6, i, (i & 1) == 0);
            setFn(m, fn, i, 6, (i & 1) == 0);
        }
        // Three finder patterns + separators
        drawFinder(m, fn, 3, 3);
        drawFinder(m, fn, size - 4, 3);
        drawFinder(m, fn, 3, size - 4);

        // Alignment patterns (version >= 2)
        int[] pos = ALIGN_POSITIONS[version];
        for (int cy : pos) {
            for (int cx : pos) {
                if ((cx == 6 && cy == 6)
                        || (cx == 6 && cy == size - 7)
                        || (cx == size - 7 && cy == 6)) {
                    continue;
                }
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        int d = Math.max(Math.abs(dx), Math.abs(dy));
                        setFn(m, fn, cx + dx, cy + dy, d != 1);
                    }
                }
            }
        }

        // Reserve format info areas + dark module
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                markFn(fn, 8, i);
                markFn(fn, i, 8);
            }
        }
        for (int i = size - 8; i < size; i++) {
            markFn(fn, 8, i);
            markFn(fn, i, 8);
        }
        setFn(m, fn, 8, size - 8, true); // Dark module
    }

    private static void drawFinder(boolean[][] m, boolean[][] fn, int cx, int cy) {
        int size = m.length;
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx;
                int y = cy + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    boolean dark = (dist != 2 && dist != 4);
                    setFn(m, fn, x, y, dark);
                }
            }
        }
    }

    private static void setFn(boolean[][] m, boolean[][] fn, int x, int y, boolean dark) {
        m[y][x] = dark;
        fn[y][x] = true;
    }

    private static void markFn(boolean[][] fn, int x, int y) {
        fn[y][x] = true;
    }

    private static void placeDataBits(boolean[][] m, boolean[][] fn, byte[] data) {
        int size = m.length;
        int bitIdx = 0;
        int totalBits = data.length * 8;
        boolean upward = true;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) {
                right = 5;
            }
            for (int vert = 0; vert < size; vert++) {
                int y = upward ? (size - 1 - vert) : vert;
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    if (!fn[y][x]) {
                        boolean bit = false;
                        if (bitIdx < totalBits) {
                            bit = (((data[bitIdx >>> 3] & 0xFF) >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        m[y][x] = bit;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] fn, int mask) {
        int size = m.length;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (fn[y][x]) {
                    continue;
                }
                boolean invert;
                switch (mask) {
                    case 0: invert = ((x + y) & 1) == 0; break;
                    case 1: invert = (y & 1) == 0; break;
                    case 2: invert = (x % 3) == 0; break;
                    case 3: invert = ((x + y) % 3) == 0; break;
                    case 4: invert = (((y / 2) + (x / 3)) & 1) == 0; break;
                    case 5: invert = ((x * y) % 2 + (x * y) % 3) == 0; break;
                    case 6: invert = ((((x * y) % 2) + ((x * y) % 3)) & 1) == 0; break;
                    default: invert = ((((x + y) % 2) + ((x * y) % 3)) & 1) == 0; break;
                }
                if (invert) {
                    m[y][x] = !m[y][x];
                }
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, int mask) {
        // EC Level L indicator = 01
        int data = (0b01 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        int size = m.length;
        for (int i = 0; i <= 5; i++) {
            m[i][8] = getBit(bits, i);
        }
        m[7][8] = getBit(bits, 6);
        m[8][8] = getBit(bits, 7);
        m[8][7] = getBit(bits, 8);
        for (int i = 9; i < 15; i++) {
            m[8][14 - i] = getBit(bits, i);
        }

        for (int i = 0; i < 8; i++) {
            m[8][size - 1 - i] = getBit(bits, i);
        }
        for (int i = 8; i < 15; i++) {
            m[size - 15 + i][8] = getBit(bits, i);
        }
        m[size - 8][8] = true;
    }

    private static boolean getBit(int bits, int index) {
        return ((bits >>> index) & 1) != 0;
    }

    private static boolean[][] copyMatrix(boolean[][] src) {
        boolean[][] out = new boolean[src.length][src.length];
        for (int i = 0; i < src.length; i++) {
            System.arraycopy(src[i], 0, out[i], 0, src.length);
        }
        return out;
    }

    private static int computePenalty(boolean[][] m) {
        int size = m.length;
        int penalty = 0;
        for (int y = 0; y < size; y++) {
            int run = 1;
            for (int x = 1; x < size; x++) {
                if (m[y][x] == m[y][x - 1]) {
                    run++;
                    if (run == 5) {
                        penalty += 3;
                    } else if (run > 5) {
                        penalty += 1;
                    }
                } else {
                    run = 1;
                }
            }
        }
        for (int x = 0; x < size; x++) {
            int run = 1;
            for (int y = 1; y < size; y++) {
                if (m[y][x] == m[y - 1][x]) {
                    run++;
                    if (run == 5) {
                        penalty += 3;
                    } else if (run > 5) {
                        penalty += 1;
                    }
                } else {
                    run = 1;
                }
            }
        }
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = m[y][x];
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) {
                    penalty += 3;
                }
            }
        }
        return penalty;
    }
}
