package com.instinct.middleman.qr;

/**
 * A small QR encoder: byte mode, error correction level M, version 5 (37x37).
 *
 * Written by hand because the app ships no third-party libraries. Version 5 holds
 * up to 84 bytes at level M, which is more than a pairing code needs, and it keeps
 * the tables tiny enough to check by eye.
 *
 * Returns the module grid; drawing it is the caller's job.
 */
public final class QrCode {

    public static final int SIZE = 37;
    private static final int VERSION = 5;
    /** v5-M: two blocks of 43 data codewords, 24 error correction codewords each. */
    private static final int BLOCKS = 2;
    private static final int DATA_PER_BLOCK = 43;
    private static final int EC_PER_BLOCK = 24;
    private static final int DATA_TOTAL = BLOCKS * DATA_PER_BLOCK; // 86
    public static final int MAX_BYTES = DATA_TOTAL - 2;           // mode + length byte

    private QrCode() {
    }

    /** Null when the text does not fit version 5 at level M. */
    public static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) return null;

        int[] codewords = buildCodewords(bytes);
        boolean[][] best = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] grid = buildMatrix(codewords, mask);
            int penalty = penalty(grid);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                best = grid;
            }
        }
        return best;
    }

    // ---------------- data ----------------

    private static int[] buildCodewords(byte[] data) {
        int[] bits = new int[4 + 8 + data.length * 8 + 4];
        int p = 0;
        // mode 0100 = byte
        bits[p++] = 0; bits[p++] = 1; bits[p++] = 0; bits[p++] = 0;
        for (int i = 7; i >= 0; i--) bits[p++] = (data.length >> i) & 1;
        for (byte b : data) {
            for (int i = 7; i >= 0; i--) bits[p++] = (b >> i) & 1;
        }
        int bitCount = p;
        int capacityBits = DATA_TOTAL * 8;
        int terminator = Math.min(4, capacityBits - bitCount);
        int[] stream = new int[capacityBits];
        System.arraycopy(bits, 0, stream, 0, bitCount);
        int at = bitCount + terminator;
        for (int i = bitCount; i < at; i++) stream[i] = 0;
        // pad to a byte boundary
        while (at % 8 != 0) stream[at++] = 0;

        int[] dataWords = new int[DATA_TOTAL];
        for (int i = 0; i < DATA_TOTAL; i++) {
            int v = 0;
            for (int j = 0; j < 8; j++) v = (v << 1) | stream[i * 8 + j];
            dataWords[i] = v;
        }
        boolean padHigh = true;
        for (int i = at / 8; i < DATA_TOTAL; i++) {
            dataWords[i] = padHigh ? 0xEC : 0x11;
            padHigh = !padHigh;
        }

        // split, add error correction, interleave
        int[][] blocks = new int[BLOCKS][DATA_PER_BLOCK];
        for (int i = 0; i < DATA_TOTAL; i++) blocks[i / DATA_PER_BLOCK][i % DATA_PER_BLOCK] = dataWords[i];
        int[][] ec = new int[BLOCKS][];
        for (int i = 0; i < BLOCKS; i++) ec[i] = reedSolomon(blocks[i], EC_PER_BLOCK);

        int[] out = new int[DATA_TOTAL + BLOCKS * EC_PER_BLOCK];
        int k = 0;
        for (int i = 0; i < DATA_PER_BLOCK; i++) {
            for (int b = 0; b < BLOCKS; b++) out[k++] = blocks[b][i];
        }
        for (int i = 0; i < EC_PER_BLOCK; i++) {
            for (int b = 0; b < BLOCKS; b++) out[k++] = ec[b][i];
        }
        return out;
    }

    // ---------------- Reed-Solomon over GF(256), primitive 0x11D ----------------

    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
    }

    private static int mul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return EXP[LOG[a] + LOG[b]];
    }

    private static int[] generator(int degree) {
        int[] g = new int[]{1};
        for (int i = 0; i < degree; i++) {
            int[] next = new int[g.length + 1];
            for (int j = 0; j < g.length; j++) {
                next[j] ^= g[j];
                next[j + 1] ^= mul(g[j], EXP[i]);
            }
            g = next;
        }
        return g;
    }

    private static int[] reedSolomon(int[] data, int ecLength) {
        int[] gen = generator(ecLength);
        int[] rem = new int[ecLength];
        for (int value : data) {
            int factor = value ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLength - 1);
            rem[ecLength - 1] = 0;
            for (int j = 0; j < ecLength; j++) rem[j] ^= mul(gen[j + 1], factor);
        }
        return rem;
    }

    // ---------------- matrix ----------------

    private static boolean[][] buildMatrix(int[] codewords, int mask) {
        boolean[][] grid = new boolean[SIZE][SIZE];
        boolean[][] reserved = new boolean[SIZE][SIZE];

        placeFinders(grid, reserved);
        placeTiming(grid, reserved);
        placeAlignment(grid, reserved, 30, 30);
        // dark module
        grid[SIZE - 8][8] = true;
        reserved[SIZE - 8][8] = true;
        reserveFormat(reserved);

        int bit = 0;
        int totalBits = codewords.length * 8;
        for (int right = SIZE - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < SIZE; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? SIZE - 1 - vert : vert;
                    if (reserved[y][x]) continue;
                    boolean dark = false;
                    if (bit < totalBits) {
                        dark = ((codewords[bit >> 3] >> (7 - (bit & 7))) & 1) != 0;
                        bit++;
                    }
                    if (maskApplies(mask, y, x)) dark = !dark;
                    grid[y][x] = dark;
                }
            }
        }
        writeFormat(grid, mask);
        return grid;
    }

    private static void placeFinders(boolean[][] grid, boolean[][] reserved) {
        int[][] corners = {{0, 0}, {SIZE - 7, 0}, {0, SIZE - 7}};
        for (int[] c : corners) {
            int row = c[0];
            int col = c[1];
            for (int dy = -1; dy <= 7; dy++) {
                for (int dx = -1; dx <= 7; dx++) {
                    int y = row + dy;
                    int x = col + dx;
                    if (y < 0 || y >= SIZE || x < 0 || x >= SIZE) continue;
                    boolean dark;
                    if (dy >= 0 && dy <= 6 && dx >= 0 && dx <= 6) {
                        boolean edge = dy == 0 || dy == 6 || dx == 0 || dx == 6;
                        boolean core = dy >= 2 && dy <= 4 && dx >= 2 && dx <= 4;
                        dark = edge || core;
                    } else {
                        dark = false; // separator
                    }
                    grid[y][x] = dark;
                    reserved[y][x] = true;
                }
            }
        }
    }

    private static void placeTiming(boolean[][] grid, boolean[][] reserved) {
        for (int i = 8; i < SIZE - 8; i++) {
            boolean dark = i % 2 == 0;
            grid[6][i] = dark;
            grid[i][6] = dark;
            reserved[6][i] = true;
            reserved[i][6] = true;
        }
    }

    private static void placeAlignment(boolean[][] grid, boolean[][] reserved, int row, int col) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int y = row + dy;
                int x = col + dx;
                if (y < 0 || y >= SIZE || x < 0 || x >= SIZE) continue;
                boolean edge = Math.abs(dy) == 2 || Math.abs(dx) == 2;
                grid[y][x] = edge || (dy == 0 && dx == 0);
                reserved[y][x] = true;
            }
        }
    }

    private static void reserveFormat(boolean[][] reserved) {
        for (int i = 0; i < 9; i++) {
            if (i != 6) {
                reserved[8][i] = true;
                reserved[i][8] = true;
            }
        }
        for (int i = 0; i < 8; i++) {
            reserved[8][SIZE - 1 - i] = true;
            reserved[SIZE - 1 - i][8] = true;
        }
    }

    private static boolean maskApplies(int mask, int y, int x) {
        switch (mask) {
            case 0: return (y + x) % 2 == 0;
            case 1: return y % 2 == 0;
            case 2: return x % 3 == 0;
            case 3: return (y + x) % 3 == 0;
            case 4: return (y / 2 + x / 3) % 2 == 0;
            case 5: return (y * x) % 2 + (y * x) % 3 == 0;
            case 6: return ((y * x) % 2 + (y * x) % 3) % 2 == 0;
            default: return ((y + x) % 2 + (y * x) % 3) % 2 == 0;
        }
    }

    /** 15-bit format word: level M (00) plus the mask, BCH protected. */
    private static void writeFormat(boolean[][] grid, int mask) {
        int data = (0x00 << 3) | mask; // level M
        int rem = data << 10;
        for (int i = 14; i >= 10; i--) {
            if (((rem >> i) & 1) != 0) rem ^= 0x537 << (i - 10);
        }
        int format = ((data << 10) | rem) ^ 0x5412;

        for (int i = 0; i <= 5; i++) setFormatModule(grid, i, 8, ((format >> i) & 1) != 0);
        setFormatModule(grid, 7, 8, ((format >> 6) & 1) != 0);
        setFormatModule(grid, 8, 8, ((format >> 7) & 1) != 0);
        setFormatModule(grid, 8, 7, ((format >> 8) & 1) != 0);
        for (int i = 9; i < 15; i++) setFormatModule(grid, 8, 14 - i, ((format >> i) & 1) != 0);

        for (int i = 0; i < 8; i++) setFormatModule(grid, 8, SIZE - 1 - i, ((format >> i) & 1) != 0);
        for (int i = 8; i < 15; i++) setFormatModule(grid, SIZE - 15 + i, 8, ((format >> i) & 1) != 0);
    }

    private static void setFormatModule(boolean[][] grid, int y, int x, boolean dark) {
        if (y < 0 || y >= SIZE || x < 0 || x >= SIZE) return;
        grid[y][x] = dark;
    }

    // ---------------- mask penalty (spec rules 1-4) ----------------

    private static int penalty(boolean[][] grid) {
        int score = 0;
        for (int i = 0; i < SIZE; i++) {
            score += linePenalty(row(grid, i));
            score += linePenalty(column(grid, i));
        }
        for (int y = 0; y < SIZE - 1; y++) {
            for (int x = 0; x < SIZE - 1; x++) {
                boolean v = grid[y][x];
                if (v == grid[y][x + 1] && v == grid[y + 1][x] && v == grid[y + 1][x + 1]) score += 3;
            }
        }
        int dark = 0;
        for (boolean[] row : grid) for (boolean v : row) if (v) dark++;
        int percent = dark * 100 / (SIZE * SIZE);
        score += Math.abs(percent - 50) / 5 * 10;
        return score;
    }

    private static boolean[] row(boolean[][] grid, int y) {
        return grid[y];
    }

    private static boolean[] column(boolean[][] grid, int x) {
        boolean[] out = new boolean[SIZE];
        for (int y = 0; y < SIZE; y++) out[y] = grid[y][x];
        return out;
    }

    private static int linePenalty(boolean[] line) {
        int score = 0;
        int run = 1;
        for (int i = 1; i < line.length; i++) {
            if (line[i] == line[i - 1]) {
                run++;
                if (run == 5) score += 3;
                else if (run > 5) score += 1;
            } else {
                run = 1;
            }
        }
        // 1:1:3:1:1 pattern surrounded by four light modules
        for (int i = 0; i + 10 < line.length; i++) {
            if (line[i] && !line[i + 1] && line[i + 2] && line[i + 3] && line[i + 4]
                    && !line[i + 5] && line[i + 6] && !line[i + 7] && !line[i + 8]
                    && !line[i + 9] && !line[i + 10]) score += 40;
            if (!line[i] && !line[i + 1] && !line[i + 2] && !line[i + 3] && line[i + 4]
                    && !line[i + 5] && line[i + 6] && line[i + 7] && line[i + 8]
                    && !line[i + 9] && line[i + 10]) score += 40;
        }
        return score;
    }
}
