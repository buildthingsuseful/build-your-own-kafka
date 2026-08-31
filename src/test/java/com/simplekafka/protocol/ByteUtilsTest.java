package com.simplekafka.protocol;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ByteUtilsTest {

    @Test
    void unsignedVarintRoundTripsAcrossByteBoundaries() {
        int[] values = {0, 1, 127, 128, 255, 300, 16384, Integer.MAX_VALUE};
        for (int value : values) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteUtils.writeUnsignedVarint(out, value);
            ByteBuffer buf = ByteBuffer.wrap(out.toByteArray());
            assertEquals(value, ByteUtils.readUnsignedVarint(buf), "value=" + value);
        }
    }

    @Test
    void varintRoundTripsNegativeAndPositive() {
        int[] values = {0, 1, -1, 42, -42, Integer.MAX_VALUE, Integer.MIN_VALUE};
        for (int value : values) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteUtils.writeVarint(out, value);
            ByteBuffer buf = ByteBuffer.wrap(out.toByteArray());
            assertEquals(value, ByteUtils.readVarint(buf), "value=" + value);
        }
    }

    @Test
    void varlongRoundTripsNegativeAndPositive() {
        long[] values = {0L, 1L, -1L, 123456789L, -123456789L, Long.MAX_VALUE, Long.MIN_VALUE};
        for (long value : values) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteUtils.writeVarlong(out, value);
            ByteBuffer buf = ByteBuffer.wrap(out.toByteArray());
            assertEquals(value, ByteUtils.readVarlong(buf), "value=" + value);
        }
    }

    @Test
    void compactStringRoundTripsNonNull() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteUtils.writeCompactString(out, "test-topic");
        ByteBuffer buf = ByteBuffer.wrap(out.toByteArray());
        assertEquals("test-topic", ByteUtils.readCompactString(buf));
    }

    @Test
    void compactStringRoundTripsNull() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteUtils.writeCompactString(out, null);
        ByteBuffer buf = ByteBuffer.wrap(out.toByteArray());
        assertNull(ByteUtils.readCompactString(buf));
    }

    @Test
    void compactArrayLengthRoundTripsIncludingNullAndEmpty() {
        ByteArrayOutputStream nullArray = new ByteArrayOutputStream();
        ByteUtils.writeCompactArrayLength(nullArray, -1);
        assertEquals(-1, ByteUtils.readCompactArrayLength(ByteBuffer.wrap(nullArray.toByteArray())));

        ByteArrayOutputStream emptyArray = new ByteArrayOutputStream();
        ByteUtils.writeCompactArrayLength(emptyArray, 0);
        assertEquals(0, ByteUtils.readCompactArrayLength(ByteBuffer.wrap(emptyArray.toByteArray())));

        ByteArrayOutputStream threeElements = new ByteArrayOutputStream();
        ByteUtils.writeCompactArrayLength(threeElements, 3);
        assertEquals(3, ByteUtils.readCompactArrayLength(ByteBuffer.wrap(threeElements.toByteArray())));
    }

    @Test
    void compactBytesRoundTripsNonNullAndNull() {
        byte[] payload = {1, 2, 3, 4};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteUtils.writeCompactBytes(out, payload);
        assertArrayEquals(payload, ByteUtils.readCompactBytes(ByteBuffer.wrap(out.toByteArray())));

        ByteArrayOutputStream nullOut = new ByteArrayOutputStream();
        ByteUtils.writeCompactBytes(nullOut, null);
        assertNull(ByteUtils.readCompactBytes(ByteBuffer.wrap(nullOut.toByteArray())));
    }

    @Test
    void emptyTagBufferIsASingleZeroByteAndSkipsCleanly() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteUtils.writeEmptyTagBuffer(out);
        assertEquals(1, out.toByteArray().length);

        ByteBuffer buf = ByteBuffer.wrap(out.toByteArray());
        ByteUtils.skipTagBuffer(buf);
        assertEquals(0, buf.remaining());
    }

    @Test
    void uuidRoundTrips() {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteUtils.writeUuid(out, uuid);
        assertEquals(uuid, ByteUtils.readUuid(ByteBuffer.wrap(out.toByteArray())));

        ByteArrayOutputStream zeroOut = new ByteArrayOutputStream();
        ByteUtils.writeUuid(zeroOut, ByteUtils.ZERO_UUID);
        assertEquals(ByteUtils.ZERO_UUID, ByteUtils.readUuid(ByteBuffer.wrap(zeroOut.toByteArray())));
    }
}
