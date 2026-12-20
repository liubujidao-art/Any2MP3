package com.any2mp3.metadata;

import java.nio.charset.StandardCharsets;

/** Small, allocation-conscious Base64 decoder usable on API 24. */
public final class Base64Util {

    private static final int[] DECODE = new int[128];

    static {
        for (int i = 0; i < DECODE.length; i++) {
            DECODE[i] = -1;
        }
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        for (int i = 0; i < alphabet.length(); i++) {
            DECODE[alphabet.charAt(i)] = i;
        }
    }

    private Base64Util() {
    }

    public static byte[] decode(String text) {
        if (text == null) {
            return null;
        }
        return decode(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    public static byte[] decode(byte[] input) {
        if (input == null) {
            return null;
        }
        int capacity = input.length * 3 / 4 + 4;
        byte[] out = new byte[capacity];
        int buffer = 0;
        int bits = 0;
        int written = 0;
        for (byte value : input) {
            int c = value & 0xFF;
            if (c == '=') {
                break;
            }
            if (c >= 128 || DECODE[c] < 0) {
                continue;
            }
            buffer = (buffer << 6) | DECODE[c];
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out[written++] = (byte) (buffer >> bits);
                buffer &= (1 << bits) - 1;
            }
        }
        byte[] result = new byte[written];
        System.arraycopy(out, 0, result, 0, written);
        return result;
    }
}
