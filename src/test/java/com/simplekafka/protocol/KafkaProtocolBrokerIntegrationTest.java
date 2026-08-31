package com.simplekafka.protocol;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives KafkaProtocolBroker over a real socket using the actual wire format, mirroring the
 * hand-verified smoke tests used during development but as JUnit assertions.
 */
class KafkaProtocolBrokerIntegrationTest {

    private KafkaProtocolBroker broker;
    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;

    @BeforeEach
    void startBroker(@TempDir Path tempDir) throws IOException, InterruptedException {
        broker = new KafkaProtocolBroker(0, new ClusterMetadata(tempDir.toString()));
        broker.getMetadata().loadExisting();
        broker.getMetadata().createTopicIfAbsent("test-topic", 3);

        Thread serverThread = new Thread(() -> {
            try {
                broker.start();
            } catch (IOException ignored) {
                // expected on stop()
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();

        int boundPort = -1;
        for (int i = 0; i < 100 && boundPort <= 0; i++) {
            try {
                boundPort = broker.getBoundPort();
            } catch (NullPointerException e) {
                Thread.sleep(20);
            }
        }

        socket = new Socket("localhost", boundPort);
        in = new DataInputStream(socket.getInputStream());
        out = new DataOutputStream(socket.getOutputStream());
    }

    @AfterEach
    void stopBroker() throws IOException {
        if (socket != null) {
            socket.close();
        }
        if (broker != null) {
            broker.stop();
        }
    }

    private ByteBuffer send(short apiKey, short apiVersion, int correlationId, byte[] body) throws IOException {
        ByteArrayOutputStream request = new ByteArrayOutputStream();
        ByteUtils.writeShort(request, apiKey);
        ByteUtils.writeShort(request, apiVersion);
        ByteUtils.writeInt(request, correlationId);
        request.write(new byte[]{-1, -1}); // client_id = null (nullable string, non-compact)
        ByteUtils.writeEmptyTagBuffer(request);
        request.write(body, 0, body.length);

        byte[] requestBytes = request.toByteArray();
        out.writeInt(requestBytes.length);
        out.write(requestBytes);
        out.flush();

        int responseSize = in.readInt();
        byte[] responseBytes = new byte[responseSize];
        in.readFully(responseBytes);
        return ByteBuffer.wrap(responseBytes);
    }

    @Test
    void apiVersionsListsAllFourSupportedApis() throws IOException {
        ByteBuffer response = send(ApiConstants.API_VERSIONS, (short) 4, 1, new byte[0]);

        assertEquals(1, response.getInt()); // correlation_id, header v0 (no tag buffer)
        assertEquals(ApiConstants.ERROR_NONE, response.getShort());
        int apiCount = ByteUtils.readCompactArrayLength(response);
        assertEquals(4, apiCount);
    }

    @Test
    void unsupportedApiVersionsVersionReturnsUnsupportedVersionError() throws IOException {
        ByteBuffer response = send(ApiConstants.API_VERSIONS, (short) 100, 2, new byte[0]);

        assertEquals(2, response.getInt());
        assertEquals(ApiConstants.ERROR_UNSUPPORTED_VERSION, response.getShort());
    }

    @Test
    void describeTopicPartitionsReturnsPartitionsForAKnownTopic() throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteUtils.writeCompactArrayLength(body, 1);
        ByteUtils.writeCompactString(body, "test-topic");
        ByteUtils.writeEmptyTagBuffer(body);
        ByteUtils.writeInt(body, 100); // response_partition_limit
        body.write(0xFF); // cursor = null
        ByteUtils.writeEmptyTagBuffer(body);

        ByteBuffer response = send(ApiConstants.DESCRIBE_TOPIC_PARTITIONS, (short) 0, 3, body.toByteArray());

        assertEquals(3, response.getInt());
        ByteUtils.skipTagBuffer(response); // header v1 tag buffer
        response.getInt(); // throttle_time_ms
        int topicCount = ByteUtils.readCompactArrayLength(response);
        assertEquals(1, topicCount);

        assertEquals(ApiConstants.ERROR_NONE, response.getShort());
        assertEquals("test-topic", ByteUtils.readCompactString(response));
        ByteUtils.readUuid(response);
        response.get(); // is_internal
        int partitionCount = ByteUtils.readCompactArrayLength(response);
        assertEquals(3, partitionCount);
    }

    @Test
    void describeTopicPartitionsReturnsUnknownTopicErrorForMissingTopic() throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteUtils.writeCompactArrayLength(body, 1);
        ByteUtils.writeCompactString(body, "no-such-topic");
        ByteUtils.writeEmptyTagBuffer(body);
        ByteUtils.writeInt(body, 100);
        body.write(0xFF);
        ByteUtils.writeEmptyTagBuffer(body);

        ByteBuffer response = send(ApiConstants.DESCRIBE_TOPIC_PARTITIONS, (short) 0, 4, body.toByteArray());

        response.getInt(); // correlation_id
        ByteUtils.skipTagBuffer(response);
        response.getInt(); // throttle_time_ms
        int topicCount = ByteUtils.readCompactArrayLength(response);
        assertEquals(1, topicCount);
        assertEquals(ApiConstants.ERROR_UNKNOWN_TOPIC_OR_PARTITION, response.getShort());
    }

    private byte[] produceRequestBody(String topic, int partition, byte[] recordsBytes) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteUtils.writeCompactString(body, null); // transactional_id
        ByteUtils.writeShort(body, (short) -1); // acks
        ByteUtils.writeInt(body, 1000); // timeout_ms
        ByteUtils.writeCompactArrayLength(body, 1); // topics
        ByteUtils.writeCompactString(body, topic);
        ByteUtils.writeCompactArrayLength(body, 1); // partitions
        ByteUtils.writeInt(body, partition);
        ByteUtils.writeCompactBytes(body, recordsBytes);
        ByteUtils.writeEmptyTagBuffer(body); // partition tag buffer
        ByteUtils.writeEmptyTagBuffer(body); // topic tag buffer
        ByteUtils.writeEmptyTagBuffer(body); // top-level tag buffer
        return body.toByteArray();
    }

    @Test
    void producingThenFetchingReturnsTheSameRecordBack() throws IOException {
        byte[] records = RecordBatchCodec.encodeBatch(0, java.util.List.of(
                new RecordBatchCodec.Record(null, "hello-world".getBytes(StandardCharsets.UTF_8))));

        ByteBuffer produceResponse = send(ApiConstants.PRODUCE, (short) 9, 5,
                produceRequestBody("test-topic", 0, records));

        produceResponse.getInt(); // correlation_id
        ByteUtils.skipTagBuffer(produceResponse);
        int topicCount = ByteUtils.readCompactArrayLength(produceResponse);
        assertEquals(1, topicCount);
        ByteUtils.readCompactString(produceResponse); // topic name
        int partitionCount = ByteUtils.readCompactArrayLength(produceResponse);
        assertEquals(1, partitionCount);
        produceResponse.getInt(); // partition_index
        assertEquals(ApiConstants.ERROR_NONE, produceResponse.getShort());
        long baseOffset = produceResponse.getLong();
        assertEquals(0, baseOffset);

        ByteArrayOutputStream fetchBody = new ByteArrayOutputStream();
        ByteUtils.writeInt(fetchBody, 1000); // max_wait_ms
        ByteUtils.writeInt(fetchBody, 1); // min_bytes
        ByteUtils.writeInt(fetchBody, 1024 * 1024); // max_bytes
        fetchBody.write(0); // isolation_level
        ByteUtils.writeInt(fetchBody, 0); // session_id
        ByteUtils.writeInt(fetchBody, 0); // session_epoch
        ByteUtils.writeCompactArrayLength(fetchBody, 1); // topics
        ByteUtils.writeCompactString(fetchBody, "test-topic");
        ByteUtils.writeCompactArrayLength(fetchBody, 1); // partitions
        ByteUtils.writeInt(fetchBody, 0); // partition
        ByteUtils.writeInt(fetchBody, -1); // current_leader_epoch
        ByteUtils.writeLong(fetchBody, 0); // fetch_offset
        ByteUtils.writeInt(fetchBody, -1); // last_fetched_epoch
        ByteUtils.writeLong(fetchBody, 0); // log_start_offset
        ByteUtils.writeInt(fetchBody, 1024 * 1024); // partition_max_bytes
        ByteUtils.writeEmptyTagBuffer(fetchBody); // partition tag buffer
        ByteUtils.writeEmptyTagBuffer(fetchBody); // topic tag buffer
        ByteUtils.writeCompactArrayLength(fetchBody, 0); // forgotten_topics_data
        ByteUtils.writeCompactString(fetchBody, ""); // rack_id
        ByteUtils.writeEmptyTagBuffer(fetchBody); // top-level tag buffer

        ByteBuffer fetchResponse = send(ApiConstants.FETCH, (short) 12, 6, fetchBody.toByteArray());

        fetchResponse.getInt(); // correlation_id
        ByteUtils.skipTagBuffer(fetchResponse);
        fetchResponse.getInt(); // throttle_time_ms
        assertEquals(ApiConstants.ERROR_NONE, fetchResponse.getShort());
        fetchResponse.getInt(); // session_id
        int fetchTopicCount = ByteUtils.readCompactArrayLength(fetchResponse);
        assertEquals(1, fetchTopicCount);
        ByteUtils.readCompactString(fetchResponse); // topic name
        int fetchPartitionCount = ByteUtils.readCompactArrayLength(fetchResponse);
        assertEquals(1, fetchPartitionCount);
        fetchResponse.getInt(); // partition
        assertEquals(ApiConstants.ERROR_NONE, fetchResponse.getShort());
        fetchResponse.getLong(); // high_watermark
        fetchResponse.getLong(); // last_stable_offset
        fetchResponse.getLong(); // log_start_offset
        ByteUtils.readCompactArrayLength(fetchResponse); // aborted_transactions
        fetchResponse.getInt(); // preferred_read_replica
        byte[] fetchedRecords = ByteUtils.readCompactBytes(fetchResponse);

        assertTrue(fetchedRecords != null && fetchedRecords.length > 0);
        var decoded = RecordBatchCodec.decodeAllBatches(fetchedRecords);
        assertEquals(1, decoded.size());
        assertEquals(0, decoded.get(0).offset);
        assertEquals("hello-world", new String(decoded.get(0).value, StandardCharsets.UTF_8));
    }

    @Test
    void producingToAnUnknownTopicReturnsUnknownTopicOrPartitionError() throws IOException {
        byte[] records = RecordBatchCodec.encodeBatch(0, java.util.List.of(
                new RecordBatchCodec.Record(null, "x".getBytes(StandardCharsets.UTF_8))));

        ByteBuffer response = send(ApiConstants.PRODUCE, (short) 9, 7,
                produceRequestBody("no-such-topic", 0, records));

        response.getInt(); // correlation_id
        ByteUtils.skipTagBuffer(response);
        int topicCount = ByteUtils.readCompactArrayLength(response);
        assertEquals(1, topicCount);
        ByteUtils.readCompactString(response); // topic name
        int partitionCount = ByteUtils.readCompactArrayLength(response);
        assertEquals(1, partitionCount);
        response.getInt(); // partition_index
        assertEquals(ApiConstants.ERROR_UNKNOWN_TOPIC_OR_PARTITION, response.getShort());
    }
}
