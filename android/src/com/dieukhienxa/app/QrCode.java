package com.dieukhienxa.app;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Bộ mã hóa QR tối thiểu tự viết (không thư viện ngoài):
 * chế độ byte, mức sửa lỗi M, phiên bản 1-6 (tối đa 106 byte,
 * đủ cho link kết nối kèm mã + mật khẩu). Thuật toán chuẩn QR:
 * Reed-Solomon trên GF(256), chia khối/xen kẽ, 8 mặt nạ chọn theo
 * điểm phạt, thông tin định dạng BCH.
 */
final class QrCode {

    private QrCode() { }

    private static final int[] TOTAL_CW = {26, 44, 70, 100, 134, 172};
    private static final int[] EC_PER_BLOCK = {10, 16, 26, 18, 24, 16};
    private static final int[] NUM_BLOCKS = {1, 1, 1, 2, 2, 4};
    private static final int[][] ALIGN = {
            {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34}};
    private static final int[] REMAINDER_BITS = {0, 7, 7, 7, 7, 7};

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

    private static int gmul(int a, int b) {
        return (a == 0 || b == 0) ? 0 : EXP[LOG[a] + LOG[b]];
    }

    /** Trả ma trận module [y][x], true = ô đen; null nếu nội dung quá dài. */
    static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int version = -1;
        int dataCw = 0;
        for (int v = 1; v <= 6; v++) {
            int dcw = TOTAL_CW[v - 1] - EC_PER_BLOCK[v - 1] * NUM_BLOCKS[v - 1];
            if (4 + 8 + bytes.length * 8 <= dcw * 8) {
                version = v;
                dataCw = dcw;
                break;
            }
        }
        if (version < 0) return null;

        List<Integer> bits = new ArrayList<>();
        putBits(bits, 0b0100, 4);
        putBits(bits, bytes.length, 8);
        for (byte b : bytes) putBits(bits, b & 0xFF, 8);
        int cap = dataCw * 8;
        putBits(bits, 0, Math.min(4, cap - bits.size()));
        while (bits.size() % 8 != 0) bits.add(0);
        int pad = 0;
        while (bits.size() < cap) {
            putBits(bits, (pad++ % 2 == 0) ? 0xEC : 0x11, 8);
        }
        int[] data = new int[dataCw];
        for (int i = 0; i < dataCw; i++) {
            int v = 0;
            for (int j = 0; j < 8; j++) v = (v << 1) | bits.get(i * 8 + j);
            data[i] = v;
        }

        // Chia khối, tính EC, xen kẽ.
        int nb = NUM_BLOCKS[version - 1];
        int ec = EC_PER_BLOCK[version - 1];
        int total = TOTAL_CW[version - 1];
        int shortCount = nb - (total % nb);
        int dShort = dataCw / nb;
        int[][] blockData = new int[nb][];
        int[][] blockEc = new int[nb][];
        int pos = 0;
        int maxLen = 0;
        for (int i = 0; i < nb; i++) {
            int len = (i < shortCount) ? dShort : dShort + 1;
            blockData[i] = new int[len];
            System.arraycopy(data, pos, blockData[i], 0, len);
            pos += len;
            blockEc[i] = rsCompute(blockData[i], ec);
            maxLen = Math.max(maxLen, len);
        }
        List<Integer> finalBits = new ArrayList<>();
        for (int i = 0; i < maxLen; i++) {
            for (int b = 0; b < nb; b++) {
                if (i < blockData[b].length) putBits(finalBits, blockData[b][i], 8);
            }
        }
        for (int i = 0; i < ec; i++) {
            for (int b = 0; b < nb; b++) putBits(finalBits, blockEc[b][i], 8);
        }
        for (int i = 0; i < REMAINDER_BITS[version - 1]; i++) finalBits.add(0);

        int size = 17 + 4 * version;
        // -1 = chưa đặt, 0 = trắng, 1 = đen.
        int[][] m = new int[size][size];
        boolean[][] func = new boolean[size][size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) m[y][x] = -1;
        }
        drawFunctionPatterns(m, func, version, size);
        placeData(m, func, finalBits, size);

        boolean[][] best = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] cand = new boolean[size][size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    boolean dark = m[y][x] == 1;
                    if (!func[y][x] && maskBit(mask, x, y)) dark = !dark;
                    cand[y][x] = dark;
                }
            }
            drawFormat(cand, mask, size);
            int pen = penalty(cand, size);
            if (pen < bestPenalty) {
                bestPenalty = pen;
                best = cand;
            }
        }
        return best;
    }

    private static void putBits(List<Integer> bits, int val, int n) {
        for (int i = n - 1; i >= 0; i--) bits.add((val >>> i) & 1);
    }

    private static int[] rsCompute(int[] data, int n) {
        int[] div = new int[n];
        div[n - 1] = 1;
        int root = 1;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < div.length; j++) {
                div[j] = gmul(div[j], root);
                if (j + 1 < div.length) div[j] ^= div[j + 1];
            }
            root = gmul(root, 0x02);
        }
        int[] res = new int[n];
        for (int b : data) {
            int factor = b ^ res[0];
            System.arraycopy(res, 1, res, 0, n - 1);
            res[n - 1] = 0;
            for (int i = 0; i < n; i++) res[i] ^= gmul(div[i], factor);
        }
        return res;
    }

    private static void setFunc(int[][] m, boolean[][] func, int x, int y, int val) {
        if (x < 0 || y < 0 || x >= m.length || y >= m.length) return;
        m[y][x] = val;
        func[y][x] = true;
    }

    private static void drawFunctionPatterns(int[][] m, boolean[][] func,
                                             int version, int size) {
        for (int i = 0; i < size; i++) {
            setFunc(m, func, i, 6, i % 2 == 0 ? 1 : 0);
            setFunc(m, func, 6, i, i % 2 == 0 ? 1 : 0);
        }
        drawFinder(m, func, 3, 3);
        drawFinder(m, func, size - 4, 3);
        drawFinder(m, func, 3, size - 4);
        int[] centers = ALIGN[version - 1];
        for (int cy : centers) {
            for (int cx : centers) {
                if ((cx == 6 && cy == 6) || (cx == 6 && cy == size - 7)
                        || (cx == size - 7 && cy == 6)) continue;
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        int d = Math.max(Math.abs(dx), Math.abs(dy));
                        setFunc(m, func, cx + dx, cy + dy, d != 1 ? 1 : 0);
                    }
                }
            }
        }
        // Dành chỗ thông tin định dạng (giá trị thật vẽ sau khi chọn mặt nạ).
        for (int i = 0; i < 9; i++) {
            if (!func[8][i]) setFunc(m, func, i, 8, 0);
            if (!func[i][8]) setFunc(m, func, 8, i, 0);
        }
        for (int i = 0; i < 8; i++) {
            setFunc(m, func, size - 1 - i, 8, 0);
            setFunc(m, func, 8, size - 1 - i, 0);
        }
        setFunc(m, func, 8, size - 8, 1); // ô đen cố định
    }

    private static void drawFinder(int[][] m, boolean[][] func, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int d = Math.max(Math.abs(dx), Math.abs(dy));
                setFunc(m, func, cx + dx, cy + dy, (d != 2 && d != 4) ? 1 : 0);
            }
        }
    }

    private static void placeData(int[][] m, boolean[][] func,
                                  List<Integer> bits, int size) {
        int i = 0;
        boolean upward = true;
        for (int x = size - 1; x > 0; x -= 2) {
            if (x == 6) x--;
            for (int k = 0; k < size; k++) {
                int y = upward ? size - 1 - k : k;
                for (int dx = 0; dx >= -1; dx--) {
                    int xx = x + dx;
                    if (!func[y][xx]) {
                        m[y][xx] = i < bits.size() ? bits.get(i) : 0;
                        i++;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static boolean maskBit(int mask, int x, int y) {
        switch (mask) {
            case 0: return (x + y) % 2 == 0;
            case 1: return y % 2 == 0;
            case 2: return x % 3 == 0;
            case 3: return (x + y) % 3 == 0;
            case 4: return (y / 2 + x / 3) % 2 == 0;
            case 5: return (x * y) % 2 + (x * y) % 3 == 0;
            case 6: return ((x * y) % 2 + (x * y) % 3) % 2 == 0;
            default: return ((x + y) % 2 + (x * y) % 3) % 2 == 0;
        }
    }

    private static void drawFormat(boolean[][] m, int mask, int size) {
        int data = (0b00 << 3) | mask; // mức sửa lỗi M = 00
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;
        for (int i = 0; i < 6; i++) m[i][8] = ((bits >>> i) & 1) != 0;
        m[7][8] = ((bits >>> 6) & 1) != 0;
        m[8][8] = ((bits >>> 7) & 1) != 0;
        m[8][7] = ((bits >>> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) m[8][14 - i] = ((bits >>> i) & 1) != 0;
        for (int i = 0; i < 8; i++) m[8][size - 1 - i] = ((bits >>> i) & 1) != 0;
        for (int i = 8; i < 15; i++) m[size - 15 + i][8] = ((bits >>> i) & 1) != 0;
        m[size - 8][8] = true;
    }

    private static int penalty(boolean[][] m, int size) {
        int pen = 0;
        // Quy tắc 1: dãy cùng màu dài.
        for (int horiz = 0; horiz < 2; horiz++) {
            for (int i = 0; i < size; i++) {
                int run = 1;
                for (int j = 1; j < size; j++) {
                    boolean a = horiz == 0 ? m[i][j] : m[j][i];
                    boolean b = horiz == 0 ? m[i][j - 1] : m[j - 1][i];
                    if (a == b) {
                        run++;
                    } else {
                        if (run >= 5) pen += 3 + run - 5;
                        run = 1;
                    }
                }
                if (run >= 5) pen += 3 + run - 5;
            }
        }
        // Quy tắc 2: khối 2x2 cùng màu.
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                if (m[y][x] == m[y][x + 1] && m[y][x] == m[y + 1][x]
                        && m[y][x] == m[y + 1][x + 1]) pen += 3;
            }
        }
        // Quy tắc 3: mẫu giống ô định vị kèm khoảng trắng 4 ô.
        boolean[] pat1 = {true, false, true, true, true, false, true,
                false, false, false, false};
        boolean[] pat2 = {false, false, false, false, true, false, true,
                true, true, false, true};
        for (int horiz = 0; horiz < 2; horiz++) {
            for (int i = 0; i < size; i++) {
                for (int j = 0; j + 11 <= size; j++) {
                    boolean match1 = true, match2 = true;
                    for (int k = 0; k < 11; k++) {
                        boolean c = horiz == 0 ? m[i][j + k] : m[j + k][i];
                        if (c != pat1[k]) match1 = false;
                        if (c != pat2[k]) match2 = false;
                    }
                    if (match1 || match2) pen += 40;
                }
            }
        }
        // Quy tắc 4: tỉ lệ ô đen lệch khỏi 50%.
        int dark = 0;
        for (boolean[] row : m) for (boolean c : row) if (c) dark++;
        double pct = dark * 100.0 / (size * size);
        int lower = (int) (pct / 5) * 5;
        int upper = lower + 5;
        pen += Math.min(Math.abs(lower - 50) / 5, Math.abs(upper - 50) / 5) * 10;
        return pen;
    }
}
