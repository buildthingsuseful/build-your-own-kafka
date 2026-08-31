package com.simplekafka.protocol;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class RecordBatchCodecTest {

    private static RecordBatchCodec.Record record(String value) {
        return new RecordBatchCodec.Record(null, value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void encodesAndDecodesASingleRecord() {
        byte[] batch = RecordBatchCodec.encodeBatch(0, List.of(record("hello")));

        List<RecordBatchCodec.DecodedRecord> decoded = RecordBatchCodec.decodeAllBatches(batch);

        assertEquals(1, decoded.size());
        assertEquals(0, decoded.get(0).offset);
        assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), decoded.get(0).value);
        assertNull(decoded.get(0).key);
    }

    @Test
    void encodesAndDecodesMultipleRecordsWithCorrectOffsets() {
        byte[] batch = RecordBatchCodec.encodeBatch(10, List.of(record("a"), record("b"), record("c")));

        List<RecordBatchCodec.DecodedRecord> decoded = RecordBatchCodec.decodeAllBatches(batch);

        assertEquals(3, decoded.size());
        assertEquals(10, decoded.get(0).offset);
        assertEquals(11, decoded.get(1).offset);
        assertEquals(12, decoded.get(2).offset);
        assertArrayEquals("a".getBytes(StandardCharsets.UTF_8), decoded.get(0).value);
        assertArrayEquals("b".getBytes(StandardCharsets.UTF_8), decoded.get(1).value);
        assertArrayEquals("c".getBytes(StandardCharsets.UTF_8), decoded.get(2).value);
    }

    @Test
    void decodesConcatenatedBatchesBackToBackInOneBuffer() {
        byte[] batch1 = RecordBatchCodec.encodeBatch(0, List.of(record("first")));
        byte[] batch2 = RecordBatchCodec.encodeBatch(1, List.of(record("second"), record("third")));

        byte[] concatenated = new byte[batch1.length + batch2.length];
        System.arraycopy(batch1, 0, concatenated, 0, batch1.length);
        System.arraycopy(batch2, 0, concatenated, batch1.length, batch2.length);

        List<RecordBatchCodec.DecodedRecord> decoded = RecordBatchCodec.decodeAllBatches(concatenated);

        assertEquals(3, decoded.size());
        assertEquals(0, decoded.get(0).offset);
        assertEquals(1, decoded.get(1).offset);
        assertEquals(2, decoded.get(2).offset);
        assertArrayEquals("second".getBytes(StandardCharsets.UTF_8), decoded.get(1).value);
        assertArrayEquals("third".getBytes(StandardCharsets.UTF_8), decoded.get(2).value);
    }

    @Test
    void decodingEmptyInputReturnsNoRecords() {
        assertEquals(0, RecordBatchCodec.decodeAllBatches(new byte[0]).size());
    }
}
