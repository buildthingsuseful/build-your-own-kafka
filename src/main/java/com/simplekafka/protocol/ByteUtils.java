package com.simplekafka.protocol;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Low-level encoding helpers for the real Kafka wire format: unsigned/zigzag
 * varints, compact strings/arrays/bytes, tagged fields, and UUIDs.
 */
public final class ByteUtils {
    private ByteUtils() {}

    public static final UUID ZERO_UUID = new UUID(0L, 0L);

    // ---- Unsigned varint (LEB128), used for compact string/array/bytes lengths ----

    public static int readUnsignedVarint(ByteBuffer buf) {
        int value = 0;
        int shift = 0;
        while (true) {
            byte b = buf.get();
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
        }
    }

    public static void writeUnsignedVarint(ByteArrayOutputStream out, int value) {
        while (true) {
            if ((value & ~0x7F) == 0) {
                out.write(value);
                return;
            }
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
    }

    // ---- Zigzag varint / varlong, used for record deltas and lengths ----

    public static int readVarint(ByteBuffer buf) {
        int raw = readUnsignedVarint(buf);
        return (raw >>> 1) ^ -(raw & 1);
    }

    public static void writeVarint(ByteArrayOutputStream out, int value) {
        int zigzag = (value << 1) ^ (value >> 31);
        writeUnsignedVarint(out, zigzag);
    }

    public static long readVarlong(ByteBuffer buf) {
        long value = 0;
        int shift = 0;
        while (true) {
            byte b = buf.get();
            value |= ((long) (b & 0x7F)) << shift;
            if ((b & 0x80) == 0) {
                break;
            }
            shift += 7;
        }
        return (value >>> 1) ^ -(value & 1);
    }

    public static void writeVarlong(ByteArrayOutputStream out, long value) {
        long zigzag = (value << 1) ^ (value >> 63);
        while (true) {
            if ((zigzag & ~0x7FL) == 0) {
                out.write((int) zigzag);
                return;
            }
            out.write((int) ((zigzag & 0x7F) | 0x80));
            zigzag >>>= 7;
        }
    }

    // ---- Compact string: unsigned varint length+1 (0 = null), then UTF-8 bytes ----

    public static String readCompactString(ByteBuffer buf) {
        int lengthPlusOne = readUnsignedVarint(buf);
        if (lengthPlusOne == 0) {
            return null;
        }
        byte[] bytes = new byte[lengthPlusOne - 1];
        buf.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public static void writeCompactString(ByteArrayOutputStream out, String value) {
        if (value == null) {
            writeUnsignedVarint(out, 0);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeUnsignedVarint(out, bytes.length + 1);
        out.write(bytes, 0, bytes.length);
    }

    // ---- Compact array length: unsigned varint count+1 (0 = null) ----

    /** Returns the element count, or -1 if the array is null. */
    public static int readCompactArrayLength(ByteBuffer buf) {
        int lengthPlusOne = readUnsignedVarint(buf);
        return lengthPlusOne == 0 ? -1 : lengthPlusOne - 1;
    }

    public static void writeCompactArrayLength(ByteArrayOutputStream out, int count) {
        writeUnsignedVarint(out, count + 1);
    }

    // ---- Compact bytes (COMPACT_RECORDS uses the same shape) ----

    public static byte[] readCompactBytes(ByteBuffer buf) {
        int lengthPlusOne = readUnsignedVarint(buf);
        if (lengthPlusOne == 0) {
            return null;
        }
        byte[] bytes = new byte[lengthPlusOne - 1];
        buf.get(bytes);
        return bytes;
    }

    public static void writeCompactBytes(ByteArrayOutputStream out, byte[] bytes) {
        if (bytes == null) {
            writeUnsignedVarint(out, 0);
            return;
        }
        writeUnsignedVarint(out, bytes.length + 1);
        out.write(bytes, 0, bytes.length);
    }

    // ---- Tagged fields: an empty tag buffer is a single zero byte ----

    public static void skipTagBuffer(ByteBuffer buf) {
        int numTags = readUnsignedVarint(buf);
        for (int i = 0; i < numTags; i++) {
            readUnsignedVarint(buf); // tag id
            int size = readUnsignedVarint(buf);
            buf.position(buf.position() + size);
        }
    }

    public static void writeEmptyTagBuffer(ByteArrayOutputStream out) {
        writeUnsignedVarint(out, 0);
    }

    // ---- UUID (16 raw bytes, most-significant first) ----

    public static UUID readUuid(ByteBuffer buf) {
        long mostSigBits = buf.getLong();
        long leastSigBits = buf.getLong();
        return new UUID(mostSigBits, leastSigBits);
    }

    public static void writeUuid(ByteArrayOutputStream out, UUID uuid) {
        writeLong(out, uuid.getMostSignificantBits());
        writeLong(out, uuid.getLeastSignificantBits());
    }

    // ---- Fixed-width big-endian writers for building response bodies in a ByteArrayOutputStream ----

    public static void writeShort(ByteArrayOutputStream out, short value) {
        out.write((value >> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    public static void writeInt(ByteArrayOutputStream out, int value) {
        out.write((value >> 24) & 0xFF);
        out.write((value >> 16) & 0xFF);
        out.write((value >> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    public static void writeLong(ByteArrayOutputStream out, long value) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((value >> shift) & 0xFF));
        }
    }
}
