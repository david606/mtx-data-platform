package com.mtx.rdp.core.payload;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RawPayloadRefTest {

    private static final String VECTOR_TEXT = "00112233-4455-4677-8899-aabbccddeeff";

    private static final byte[] VECTOR_BYTES = new byte[] {
            0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x46, 0x77,
            (byte) 0x88, (byte) 0x99, (byte) 0xaa, (byte) 0xbb,
            (byte) 0xcc, (byte) 0xdd, (byte) 0xee, (byte) 0xff
    };

    @Test
    void generatesVersionFour() {
        RawPayloadRef reference = RawPayloadRef.generate();

        assertEquals(4, reference.value().version());
        assertEquals(reference.text(), RawPayloadRef.fromBytes(reference.toBytes()).text());
    }

    @Test
    void fixedVectorUsesMostSignificantBitsThenLeast() {
        RawPayloadRef reference = RawPayloadRef.parse(VECTOR_TEXT);

        assertArrayEquals(VECTOR_BYTES, reference.toBytes());
        assertEquals(0x0011223344554677L, reference.value().getMostSignificantBits());
        assertEquals(0x8899aabbccddeeffL, reference.value().getLeastSignificantBits());
        assertEquals(VECTOR_TEXT, RawPayloadRef.fromBytes(VECTOR_BYTES).text());
        assertArrayEquals(VECTOR_BYTES, RawPayloadRef.fromBytes(VECTOR_BYTES).toBytes());
    }

    @Test
    void rejectsLengthOtherThanSixteen() {
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.fromBytes(new byte[15]));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.fromBytes(new byte[17]));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.fromBytes(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.fromBytes(null));
    }

    @Test
    void acceptsOnlyCanonicalLowerCaseVersionFour() {
        assertEquals(VECTOR_TEXT, RawPayloadRef.parse(VECTOR_TEXT).text());
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse(VECTOR_TEXT.toUpperCase()));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse("112233-4455-4677-8899-aabbccddeeff"));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse("001122334455-4677-8899-aabbccddeeff"));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse(VECTOR_TEXT + "00"));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse(" " + VECTOR_TEXT));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse(VECTOR_TEXT + " "));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse("00112233-4455-5677-8899-aabbccddeeff"));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse(null));
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse(""));
    }

    @Test
    void doesNotAcceptNameBasedUuid() {
        UUID named = UUID.nameUUIDFromBytes("same-body".getBytes(StandardCharsets.UTF_8));

        assertEquals(3, named.version());
        assertThrows(IllegalArgumentException.class, () -> RawPayloadRef.parse(named.toString()));
        assertNotEquals(4, named.version());
    }
}
