package com.urlshortener.util;

import java.security.SecureRandom;

public final class Base62Encoder {

    private static final char[] ALPHABET =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final int BASE = ALPHABET.length;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Base62Encoder() {
    }

    /**
     * Encodes a non-negative database ID into a Base62 string in O(log_62(id)) time.
     */
    public static String encode(long id) {
        if (id < 0) {
            throw new IllegalArgumentException("ID must be non-negative");
        }
        if (id == 0) {
            return String.valueOf(ALPHABET[0]);
        }

        StringBuilder sb = new StringBuilder();
        long remaining = id;
        while (remaining > 0) {
            int remainder = (int) (remaining % BASE);
            sb.append(ALPHABET[remainder]);
            remaining /= BASE;
        }
        return sb.reverse().toString();
    }

    /**
     * Decodes a Base62 string back into its numeric ID in O(length) time.
     */
    public static long decode(String shortCode) {
        if (shortCode == null || shortCode.isEmpty()) {
            throw new IllegalArgumentException("Short code must not be null or empty");
        }
        long result = 0;
        for (int i = 0; i < shortCode.length(); i++) {
            char c = shortCode.charAt(i);
            int digit = charToValue(c);
            if (digit < 0) {
                throw new IllegalArgumentException("Invalid Base62 character: " + c);
            }
            result = result * BASE + digit;
        }
        return result;
    }

    /**
     * Generates a random Base62 string of the given length for collision fallback.
     */
    public static String randomCode(int length) {
        if (length <= 0) {
            throw new IllegalArgumentException("Length must be positive");
        }
        char[] buf = new char[length];
        for (int i = 0; i < length; i++) {
            buf[i] = ALPHABET[RANDOM.nextInt(BASE)];
        }
        return new String(buf);
    }

    private static int charToValue(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'A' && c <= 'Z') {
            return 10 + (c - 'A');
        }
        if (c >= 'a' && c <= 'z') {
            return 36 + (c - 'a');
        }
        return -1;
    }
}
