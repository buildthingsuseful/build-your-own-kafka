package com.simplekafka.protocol;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32C;

/**
 * Encodes/decodes Kafka's real record batch v2 format (the same shape used on disk
 * and on the wire for Fetch/Produce): a batch header followed by varint-encoded records.
 *
 * Simplifications versus a real Kafka log: no compression, no transactional/idempotent
 * producer fields (producerId/epoch are always -1), no batch splitting into segments.
 */
public final class RecordBatchCodec {
    private RecordBatchCodec() {}

    private static final byte MAGIC_V2 = 2;

    public static final class Record {
        public final byte[] key;
        public final byte[] value;

        public Record(byte[] key, byte[] value) {
            this.key = key;
            this.value = value;
        }
    }

    /**
     * Encode a single record batch containing the given records, starting at baseOffset.
     */
    public static byte[] encodeBatch(long baseOffset, List<Record> records) {
        long now = System.currentTimeMillis();

        ByteArrayOutputStream recordsOut = new ByteArrayOutputStream();
        for (int i = 0; i < records.size(); i++) {
            encodeRecord(recordsOut, records.get(i), i, 0L);
        }
        byte[] recordsBytes = recordsOut.toByteArray();

        // Everything from attributes through the records, i.e. what CRC covers.
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteUtils.writeShort(body, (short) 0); // attributes: no compression, no transaction
        ByteUtils.writeInt(body, records.size() - 1); // lastOffsetDelta
        ByteUtils.writeLong(body, now); // firstTimestamp
        ByteUtils.writeLong(body, now); // maxTimestamp
        ByteUtils.writeLong(body, -1L); // producerId
        ByteUtils.writeShort(body, (short) -1); // producerEpoch
        ByteUtils.writeInt(body, -1); // baseSequence
        ByteUtils.writeInt(body, records.size()); // records count
        body.write(recordsBytes, 0, recordsBytes.length);
        byte[] bodyBytes = body.toByteArray();

        CRC32C crc = new CRC32C();
        crc.update(bodyBytes);

        ByteArrayOutputStream batch = new ByteArrayOutputStream();
        ByteUtils.writeLong(batch, baseOffset);
        // batchLength = everything after this field: partitionLeaderEpoch(4) + magic(1) + crc(4) + bodyBytes
        int batchLength = 4 + 1 + 4 + bodyBytes.length;
        ByteUtils.writeInt(batch, batchLength);
        ByteUtils.writeInt(batch, 0); // partitionLeaderEpoch
        batch.write(MAGIC_V2);
        ByteUtils.writeInt(batch, (int) crc.getValue());
        batch.write(bodyBytes, 0, bodyBytes.length);

        return batch.toByteArray();
    }

    private static void encodeRecord(ByteArrayOutputStream out, Record record, int offsetDelta, long timestampDelta) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(0); // attributes
        ByteUtils.writeVarlong(body, timestampDelta);
        ByteUtils.writeVarint(body, offsetDelta);
        writeVarintBytes(body, record.key);
        writeVarintBytes(body, record.value);
        ByteUtils.writeVarint(body, 0); // headers count
        byte[] bodyBytes = body.toByteArray();

        ByteUtils.writeVarint(out, bodyBytes.length);
        out.write(bodyBytes, 0, bodyBytes.length);
    }

    private static void writeVarintBytes(ByteArrayOutputStream out, byte[] bytes) {
        if (bytes == null) {
            ByteUtils.writeVarint(out, -1);
            return;
        }
        ByteUtils.writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    /**
     * Decode every record batch in the given bytes (a partition log file's raw contents,
     * or a slice of it) into individual (offset, record) pairs.
     */
    public static List<DecodedRecord> decodeAllBatches(byte[] data) {
        List<DecodedRecord> result = new ArrayList<>();
        ByteBuffer buf = ByteBuffer.wrap(data);

        while (buf.remaining() >= 12) { // baseOffset(8) + batchLength(4) at minimum
            long baseOffset = buf.getLong();
            int batchLength = buf.getInt();
            int batchEnd = buf.position() + batchLength;

            buf.getInt(); // partitionLeaderEpoch
            buf.get(); // magic
            buf.getInt(); // crc (not re-verified here)
            buf.getShort(); // attributes
            buf.getInt(); // lastOffsetDelta
            buf.getLong(); // firstTimestamp
            buf.getLong(); // maxTimestamp
            buf.getLong(); // producerId
            buf.getShort(); // producerEpoch
            buf.getInt(); // baseSequence
            int recordCount = buf.getInt();

            for (int i = 0; i < recordCount; i++) {
                ByteUtils.readVarint(buf); // record length
                buf.get(); // attributes
                ByteUtils.readVarlong(buf); // timestampDelta
                int offsetDelta = ByteUtils.readVarint(buf);
                byte[] key = readVarintBytes(buf);
                byte[] value = readVarintBytes(buf);
                int headerCount = ByteUtils.readVarint(buf);
                for (int h = 0; h < headerCount; h++) {
                    readVarintBytes(buf); // header key
                    readVarintBytes(buf); // header value
                }
                result.add(new DecodedRecord(baseOffset + offsetDelta, key, value));
            }

            buf.position(batchEnd);
        }

        return result;
    }

    private static byte[] readVarintBytes(ByteBuffer buf) {
        int length = ByteUtils.readVarint(buf);
        if (length < 0) {
            return null;
        }
        byte[] bytes = new byte[length];
        buf.get(bytes);
        return bytes;
    }

    public static final class DecodedRecord {
        public final long offset;
        public final byte[] key;
        public final byte[] value;

        public DecodedRecord(long offset, byte[] key, byte[] value) {
            this.offset = offset;
            this.key = key;
            this.value = value;
        }
    }
}
