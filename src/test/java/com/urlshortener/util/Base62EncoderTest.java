package com.urlshortener.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Base62EncoderTest {

    @Test
    void encodeZeroReturnsZero() {
        assertEquals("0", Base62Encoder.encode(0));
    }

    @Test
    void encode125Returns21() {
        assertEquals("21", Base62Encoder.encode(125));
    }

    @Test
    void encodeAndDecodeRoundTrip() {
        long[] ids = { 1L, 61L, 62L, 125L, 987654321L, 3521614606207L };
        for (long id : ids) {
            String encoded = Base62Encoder.encode(id);
            assertEquals(id, Base62Encoder.decode(encoded));
        }
    }

    @Test
    void encodeNegativeThrows() {
        assertThrows(IllegalArgumentException.class, () -> Base62Encoder.encode(-1));
    }

    @Test
    void decodeInvalidCharacterThrows() {
        assertThrows(IllegalArgumentException.class, () -> Base62Encoder.decode("abc$1"));
    }

    @Test
    void randomCodeMatchesLengthAndAlphabet() {
        String code = Base62Encoder.randomCode(7);
        assertEquals(7, code.length());
        assertTrue(code.matches("^[0-9A-Za-z]{7}$"));
    }
}
