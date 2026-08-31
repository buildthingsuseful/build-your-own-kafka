package com.simplekafka.protocol;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import com.simplekafka.protocol.RecordBatchCodec.DecodedRecord;
import com.simplekafka.protocol.RecordBatchCodec.Record;

/**
 * On-disk log for a single topic-partition, storing real Kafka record batches
 * concatenated in one file (no segment rollover - a simplification vs. real Kafka).
 */
public class PartitionLog {
    private final String logPath;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private long nextOffset;

    public PartitionLog(String logPath) throws IOException {
        this.logPath = logPath;
        java.io.File file = new java.io.File(logPath);
        file.getParentFile().mkdirs();
        if (!file.exists()) {
            file.createNewFile();
        }
        this.nextOffset = computeNextOffset();
    }

    private long computeNextOffset() throws IOException {
        byte[] data = readAll();
        List<DecodedRecord> records = RecordBatchCodec.decodeAllBatches(data);
        if (records.isEmpty()) {
            return 0;
        }
        return records.get(records.size() - 1).offset + 1;
    }

    private byte[] readAll() throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(logPath, "r");
             FileChannel channel = raf.getChannel()) {
            byte[] data = new byte[(int) channel.size()];
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(data);
            while (buf.hasRemaining() && channel.read(buf) > 0) {
                // keep reading
            }
            return data;
        }
    }

    /** Append one record batch built from the given values, returning the base offset written. */
    public long append(List<byte[]> values) {
        lock.writeLock().lock();
        try {
            long baseOffset = nextOffset;

            java.util.List<Record> records = new java.util.ArrayList<>();
            for (byte[] value : values) {
                records.add(new Record(null, value));
            }
            byte[] batch = RecordBatchCodec.encodeBatch(baseOffset, records);

            try (RandomAccessFile raf = new RandomAccessFile(logPath, "rw");
                 FileChannel channel = raf.getChannel()) {
                channel.position(channel.size());
                channel.write(java.nio.ByteBuffer.wrap(batch));
                channel.force(true);
            }

            nextOffset += values.size();
            return baseOffset;
        } catch (IOException e) {
            throw new RuntimeException("Failed to append to partition log " + logPath, e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Return the raw bytes of every record batch whose records include an offset
     * >= fetchOffset, up to maxBytes of raw batch bytes. This mirrors what real
     * Kafka returns from Fetch: whole batches, not sliced-out individual records.
     */
    public byte[] readFrom(long fetchOffset, int maxBytes) {
        lock.readLock().lock();
        try {
            byte[] all = readAll();
            List<DecodedRecord> decoded = RecordBatchCodec.decodeAllBatches(all);

            long returnFromOffset = -1;
            for (DecodedRecord r : decoded) {
                if (r.offset >= fetchOffset) {
                    returnFromOffset = r.offset;
                    break;
                }
            }
            if (returnFromOffset < 0) {
                return new byte[0];
            }

            // Re-encode only the qualifying records as a fresh batch capped at maxBytes.
            java.util.List<Record> records = new java.util.ArrayList<>();
            int size = 0;
            for (DecodedRecord r : decoded) {
                if (r.offset < returnFromOffset) {
                    continue;
                }
                int recordSize = (r.value == null ? 0 : r.value.length) + 32; // rough overhead estimate
                if (!records.isEmpty() && size + recordSize > maxBytes) {
                    break;
                }
                records.add(new Record(r.key, r.value));
                size += recordSize;
            }
            if (records.isEmpty()) {
                return new byte[0];
            }
            return RecordBatchCodec.encodeBatch(returnFromOffset, records);
        } catch (IOException e) {
            throw new RuntimeException("Failed to read partition log " + logPath, e);
        } finally {
            lock.readLock().unlock();
        }
    }

    public long getLogEndOffset() {
        lock.readLock().lock();
        try {
            return nextOffset;
        } finally {
            lock.readLock().unlock();
        }
    }
}
