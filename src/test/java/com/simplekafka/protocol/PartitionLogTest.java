package com.simplekafka.protocol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PartitionLogTest {

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void appendReturnsSequentialBaseOffsetsAndUpdatesLogEndOffset(@TempDir Path tempDir) throws IOException {
        PartitionLog log = new PartitionLog(tempDir.resolve("0.log").toString());

        assertEquals(0, log.getLogEndOffset());

        long firstBase = log.append(List.of(bytes("a"), bytes("b")));
        assertEquals(0, firstBase);
        assertEquals(2, log.getLogEndOffset());

        long secondBase = log.append(List.of(bytes("c")));
        assertEquals(2, secondBase);
        assertEquals(3, log.getLogEndOffset());
    }

    @Test
    void readFromReturnsRecordsStartingAtTheRequestedOffset(@TempDir Path tempDir) throws IOException {
        PartitionLog log = new PartitionLog(tempDir.resolve("0.log").toString());
        log.append(List.of(bytes("a"), bytes("b"), bytes("c")));

        byte[] fromZero = log.readFrom(0, 1024);
        List<RecordBatchCodec.DecodedRecord> allRecords = RecordBatchCodec.decodeAllBatches(fromZero);
        assertEquals(3, allRecords.size());

        byte[] fromOne = log.readFrom(1, 1024);
        List<RecordBatchCodec.DecodedRecord> fromOneRecords = RecordBatchCodec.decodeAllBatches(fromOne);
        assertEquals(2, fromOneRecords.size());
        assertEquals(1, fromOneRecords.get(0).offset);
        assertArrayEquals(bytes("b"), fromOneRecords.get(0).value);
        assertEquals(2, fromOneRecords.get(1).offset);
        assertArrayEquals(bytes("c"), fromOneRecords.get(1).value);
    }

    @Test
    void readFromPastTheLogEndReturnsNoBytes(@TempDir Path tempDir) throws IOException {
        PartitionLog log = new PartitionLog(tempDir.resolve("0.log").toString());
        log.append(List.of(bytes("only-record")));

        byte[] result = log.readFrom(5, 1024);
        assertEquals(0, result.length);
    }

    @Test
    void reopeningAnExistingLogFileResumesFromTheCorrectOffset(@TempDir Path tempDir) throws IOException {
        String logPath = tempDir.resolve("0.log").toString();

        PartitionLog first = new PartitionLog(logPath);
        first.append(List.of(bytes("a"), bytes("b")));

        PartitionLog reopened = new PartitionLog(logPath);
        assertEquals(2, reopened.getLogEndOffset());

        long nextBase = reopened.append(List.of(bytes("c")));
        assertEquals(2, nextBase);
        assertTrue(reopened.getLogEndOffset() == 3);
    }
}
