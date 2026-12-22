package io.jmjlabs.memcachedcli;

public final class Md5 {
    private static final int[] SHIFT = {
            7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
            5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
            4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
            6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21
    };

    private static final int[] K = buildK();

    private Md5() {}

    private static int[] buildK() {
        int[] table = new int[64];
        for (int i = 0; i < 64; i++) {
            table[i] = (int) (long) ((1L << 32) * Math.abs(Math.sin(i + 1)));
        }
        return table;
    }

    public static byte[] digest(byte[] message) {
        int msgLenBytes = message.length;
        int numBlocks = ((msgLenBytes + 8) >>> 6) + 1;
        int totalLen = numBlocks << 6;
        byte[] pad = new byte[totalLen];
        System.arraycopy(message, 0, pad, 0, msgLenBytes);
        pad[msgLenBytes] = (byte) 0x80;

        long messageLenBits = (long) msgLenBytes << 3;
        for (int i = 0; i < 8; i++) {
            pad[totalLen - 8 + i] = (byte) (messageLenBits >>> (8 * i));
        }

        int a0 = 0x67452301;
        int b0 = 0xEFCDAB89;
        int c0 = 0x98BADCFE;
        int d0 = 0x10325476;
        int[] m = new int[16];

        for (int blk = 0; blk < numBlocks; blk++) {
            int base = blk << 6;
            for (int j = 0; j < 16; j++) {
                int idx = base + (j << 2);
                m[j] = (pad[idx] & 0xFF)
                        | ((pad[idx + 1] & 0xFF) << 8)
                        | ((pad[idx + 2] & 0xFF) << 16)
                        | ((pad[idx + 3] & 0xFF) << 24);
            }

            int a = a0;
            int b = b0;
            int c = c0;
            int d = d0;

            for (int i = 0; i < 64; i++) {
                int f;
                int g;
                if (i < 16) {
                    f = (b & c) | (~b & d);
                    g = i;
                } else if (i < 32) {
                    f = (d & b) | (~d & c);
                    g = (5 * i + 1) & 15;
                } else if (i < 48) {
                    f = b ^ c ^ d;
                    g = (3 * i + 5) & 15;
                } else {
                    f = c ^ (b | ~d);
                    g = (7 * i) & 15;
                }
                int temp = d;
                d = c;
                c = b;
                b = b + Integer.rotateLeft(a + f + K[i] + m[g], SHIFT[i]);
                a = temp;
            }

            a0 += a;
            b0 += b;
            c0 += c;
            d0 += d;
        }

        byte[] out = new byte[16];
        putLe32(out, 0, a0);
        putLe32(out, 4, b0);
        putLe32(out, 8, c0);
        putLe32(out, 12, d0);
        return out;
    }

    private static void putLe32(byte[] dst, int off, int val) {
        dst[off] = (byte) val;
        dst[off + 1] = (byte) (val >>> 8);
        dst[off + 2] = (byte) (val >>> 16);
        dst[off + 3] = (byte) (val >>> 24);
    }
}
