package com.simplekafka.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A broker that speaks the real Kafka wire protocol (request header v2, flexible/compact
 * encoding, ApiVersions/DescribeTopicPartitions/Fetch/Produce) rather than this repo's
 * custom SimpleKafka protocol. Built stage by stage per the "build your own Kafka" course
 * outline: framing -&gt; correlation id -&gt; api version validation -&gt; ApiVersions -&gt;
 * concurrent clients -&gt; DescribeTopicPartitions -&gt; Fetch -&gt; Produce.
 */
public class KafkaProtocolBroker {
    private static final Logger LOGGER = Logger.getLogger(KafkaProtocolBroker.class.getName());
    private static final int BROKER_NODE_ID = 0;

    private final int requestedPort;
    private final ClusterMetadata metadata;
    private final ExecutorService clientPool = Executors.newCachedThreadPool();
    private volatile ServerSocket serverSocket;

    public KafkaProtocolBroker(int port) {
        this(port, new ClusterMetadata());
    }

    public KafkaProtocolBroker(int port, ClusterMetadata metadata) {
        this.requestedPort = port;
        this.metadata = metadata;
    }

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 9092;
        KafkaProtocolBroker broker = new KafkaProtocolBroker(port);
        broker.metadata.loadExisting();
        // Bootstrap a couple of demo topics so the broker is testable out of the box.
        broker.metadata.createTopicIfAbsent("test-topic", 3);
        broker.metadata.createTopicIfAbsent("foo", 1);
        broker.start();
    }

    public ClusterMetadata getMetadata() {
        return metadata;
    }

    /** The actual bound port; useful when constructed with port 0 (let the OS pick one). */
    public int getBoundPort() {
        return serverSocket.getLocalPort();
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket(requestedPort);
        serverSocket.setReuseAddress(true);
        LOGGER.info("KafkaProtocolBroker listening on port " + serverSocket.getLocalPort());

        try {
            while (true) {
                Socket clientSocket = serverSocket.accept();
                clientPool.submit(() -> handleClient(clientSocket));
            }
        } catch (IOException e) {
            if (!serverSocket.isClosed()) {
                throw e;
            }
        }
    }

    public void stop() throws IOException {
        if (serverSocket != null) {
            serverSocket.close();
        }
        clientPool.shutdownNow();
    }

    /** One thread per connection; requests on a connection are handled serially (in order). */
    private void handleClient(Socket socket) {
        try (Socket s = socket;
             DataInputStream in = new DataInputStream(s.getInputStream());
             DataOutputStream out = new DataOutputStream(s.getOutputStream())) {

            while (true) {
                int messageSize = in.readInt();
                byte[] requestBytes = new byte[messageSize];
                in.readFully(requestBytes);

                byte[] response = handleRequest(ByteBuffer.wrap(requestBytes));
                out.writeInt(response.length);
                out.write(response);
                out.flush();
            }
        } catch (IOException e) {
            LOGGER.log(Level.FINE, "Client connection closed", e);
        }
    }

    private byte[] handleRequest(ByteBuffer request) {
        short apiKey = request.getShort();
        short apiVersion = request.getShort();
        int correlationId = request.getInt();

        // Nullable string client_id (header v2, not compact).
        short clientIdLength = request.getShort();
        if (clientIdLength >= 0) {
            request.position(request.position() + clientIdLength);
        }
        ByteUtils.skipTagBuffer(request);

        if (!ApiConstants.isSupportedVersion(apiKey, apiVersion)) {
            return buildUnsupportedVersionResponse(apiKey, correlationId);
        }

        try {
            switch (apiKey) {
                case ApiConstants.API_VERSIONS:
                    return buildApiVersionsResponse(correlationId, ApiConstants.ERROR_NONE);
                case ApiConstants.DESCRIBE_TOPIC_PARTITIONS:
                    return buildDescribeTopicPartitionsResponse(correlationId, request);
                case ApiConstants.FETCH:
                    return buildFetchResponse(correlationId, request);
                case ApiConstants.PRODUCE:
                    return buildProduceResponse(correlationId, request);
                default:
                    LOGGER.warning("Unknown api key: " + apiKey);
                    return buildBareResponse(correlationId);
            }
        } catch (RuntimeException e) {
            LOGGER.log(Level.SEVERE, "Failed to handle request for api key " + apiKey, e);
            return buildBareResponse(correlationId);
        }
    }

    // ---- ApiVersions (18) ----

    private byte[] buildApiVersionsResponse(int correlationId, short errorCode) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteUtils.writeShort(body, errorCode);

        if (errorCode == ApiConstants.ERROR_NONE) {
            short[][] apis = {
                {ApiConstants.API_VERSIONS, ApiConstants.API_VERSIONS_MIN, ApiConstants.API_VERSIONS_MAX},
                {ApiConstants.DESCRIBE_TOPIC_PARTITIONS, ApiConstants.DESCRIBE_TOPIC_PARTITIONS_VERSION, ApiConstants.DESCRIBE_TOPIC_PARTITIONS_VERSION},
                {ApiConstants.FETCH, ApiConstants.FETCH_VERSION, ApiConstants.FETCH_VERSION},
                {ApiConstants.PRODUCE, ApiConstants.PRODUCE_VERSION, ApiConstants.PRODUCE_VERSION},
            };
            ByteUtils.writeCompactArrayLength(body, apis.length);
            for (short[] api : apis) {
                ByteUtils.writeShort(body, api[0]);
                ByteUtils.writeShort(body, api[1]);
                ByteUtils.writeShort(body, api[2]);
                ByteUtils.writeEmptyTagBuffer(body);
            }
        } else {
            ByteUtils.writeCompactArrayLength(body, 0);
        }

        ByteUtils.writeInt(body, 0); // throttle_time_ms
        ByteUtils.writeEmptyTagBuffer(body);

        // ApiVersions response header is v0: correlation_id only, no tag buffer.
        return frame(correlationId, false, body.toByteArray());
    }

    // ---- DescribeTopicPartitions (75) ----

    private byte[] buildDescribeTopicPartitionsResponse(int correlationId, ByteBuffer request) {
        int topicCount = ByteUtils.readCompactArrayLength(request);
        String[] requestedTopics = new String[Math.max(topicCount, 0)];
        for (int i = 0; i < topicCount; i++) {
            requestedTopics[i] = ByteUtils.readCompactString(request);
            ByteUtils.skipTagBuffer(request);
        }
        request.getInt(); // response_partition_limit
        request.get(); // cursor sentinel (only null cursor is supported)
        ByteUtils.skipTagBuffer(request);

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteUtils.writeInt(body, 0); // throttle_time_ms
        ByteUtils.writeCompactArrayLength(body, requestedTopics.length);

        for (String topicName : requestedTopics) {
            ClusterMetadata.TopicInfo topic = metadata.getTopic(topicName);

            if (topic == null) {
                ByteUtils.writeShort(body, ApiConstants.ERROR_UNKNOWN_TOPIC_OR_PARTITION);
                ByteUtils.writeCompactString(body, topicName);
                ByteUtils.writeUuid(body, ByteUtils.ZERO_UUID);
                body.write(0); // is_internal = false
                ByteUtils.writeCompactArrayLength(body, 0); // partitions
                ByteUtils.writeInt(body, 0); // topic_authorized_operations
                ByteUtils.writeEmptyTagBuffer(body);
                continue;
            }

            ByteUtils.writeShort(body, ApiConstants.ERROR_NONE);
            ByteUtils.writeCompactString(body, topicName);
            ByteUtils.writeUuid(body, topic.id);
            body.write(0); // is_internal = false

            List<Integer> partitionIds = topic.partitions.keySet().stream().sorted().collect(java.util.stream.Collectors.toList());
            ByteUtils.writeCompactArrayLength(body, partitionIds.size());
            for (int partitionId : partitionIds) {
                ByteUtils.writeShort(body, ApiConstants.ERROR_NONE);
                ByteUtils.writeInt(body, partitionId);
                ByteUtils.writeInt(body, BROKER_NODE_ID); // leader_id
                ByteUtils.writeInt(body, 0); // leader_epoch
                ByteUtils.writeCompactArrayLength(body, 1);
                ByteUtils.writeInt(body, BROKER_NODE_ID); // replica_nodes[0]
                ByteUtils.writeCompactArrayLength(body, 1);
                ByteUtils.writeInt(body, BROKER_NODE_ID); // isr_nodes[0]
                ByteUtils.writeCompactArrayLength(body, 0); // eligible_leader_replicas
                ByteUtils.writeCompactArrayLength(body, 0); // last_known_elr
                ByteUtils.writeCompactArrayLength(body, 0); // offline_replicas
                ByteUtils.writeEmptyTagBuffer(body);
            }

            ByteUtils.writeInt(body, 0); // topic_authorized_operations
            ByteUtils.writeEmptyTagBuffer(body);
        }

        body.write(0xFF); // next_cursor = null (single page only)
        ByteUtils.writeEmptyTagBuffer(body);

        return frame(correlationId, true, body.toByteArray());
    }

    // ---- Fetch (1) ----

    private byte[] buildFetchResponse(int correlationId, ByteBuffer request) {
        request.getInt(); // max_wait_ms
        request.getInt(); // min_bytes
        request.getInt(); // max_bytes
        request.get(); // isolation_level
        request.getInt(); // session_id
        request.getInt(); // session_epoch

        int topicCount = ByteUtils.readCompactArrayLength(request);

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteUtils.writeInt(body, 0); // throttle_time_ms
        ByteUtils.writeShort(body, ApiConstants.ERROR_NONE);
        ByteUtils.writeInt(body, 0); // session_id
        ByteUtils.writeCompactArrayLength(body, Math.max(topicCount, 0));

        for (int t = 0; t < topicCount; t++) {
            String topicName = ByteUtils.readCompactString(request);
            int partitionCount = ByteUtils.readCompactArrayLength(request);

            ClusterMetadata.TopicInfo topic = metadata.getTopic(topicName);

            ByteUtils.writeCompactString(body, topicName);
            ByteUtils.writeCompactArrayLength(body, Math.max(partitionCount, 0));

            for (int p = 0; p < partitionCount; p++) {
                int partition = request.getInt();
                request.getInt(); // current_leader_epoch
                long fetchOffset = request.getLong();
                request.getInt(); // last_fetched_epoch
                request.getLong(); // log_start_offset
                int partitionMaxBytes = request.getInt();
                ByteUtils.skipTagBuffer(request);

                PartitionLog log = topic == null ? null : topic.partitions.get(partition);

                ByteUtils.writeInt(body, partition);
                if (log == null) {
                    ByteUtils.writeShort(body, ApiConstants.ERROR_UNKNOWN_TOPIC_OR_PARTITION);
                    ByteUtils.writeLong(body, 0); // high_watermark
                    ByteUtils.writeLong(body, 0); // last_stable_offset
                    ByteUtils.writeLong(body, 0); // log_start_offset
                    ByteUtils.writeCompactArrayLength(body, 0); // aborted_transactions
                    ByteUtils.writeInt(body, -1); // preferred_read_replica
                    ByteUtils.writeCompactBytes(body, null); // records
                } else {
                    byte[] records = log.readFrom(fetchOffset, partitionMaxBytes);
                    ByteUtils.writeShort(body, ApiConstants.ERROR_NONE);
                    ByteUtils.writeLong(body, log.getLogEndOffset()); // high_watermark
                    ByteUtils.writeLong(body, log.getLogEndOffset()); // last_stable_offset
                    ByteUtils.writeLong(body, 0); // log_start_offset
                    ByteUtils.writeCompactArrayLength(body, 0); // aborted_transactions
                    ByteUtils.writeInt(body, -1); // preferred_read_replica
                    ByteUtils.writeCompactBytes(body, records.length == 0 ? new byte[0] : records);
                }
                ByteUtils.writeEmptyTagBuffer(body);
            }
            ByteUtils.skipTagBuffer(request); // topic-level tag buffer
            ByteUtils.writeEmptyTagBuffer(body);
        }

        // forgotten_topics_data
        int forgottenCount = ByteUtils.readCompactArrayLength(request);
        for (int i = 0; i < forgottenCount; i++) {
            ByteUtils.readCompactString(request);
            int fpCount = ByteUtils.readCompactArrayLength(request);
            for (int j = 0; j < fpCount; j++) {
                request.getInt();
            }
            ByteUtils.skipTagBuffer(request);
        }
        ByteUtils.readCompactString(request); // rack_id
        ByteUtils.skipTagBuffer(request);

        ByteUtils.writeEmptyTagBuffer(body);
        return frame(correlationId, true, body.toByteArray());
    }

    // ---- Produce (0) ----

    private byte[] buildProduceResponse(int correlationId, ByteBuffer request) {
        ByteUtils.readCompactString(request); // transactional_id
        request.getShort(); // acks
        request.getInt(); // timeout_ms

        int topicCount = ByteUtils.readCompactArrayLength(request);

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteUtils.writeCompactArrayLength(body, Math.max(topicCount, 0));

        for (int t = 0; t < topicCount; t++) {
            String topicName = ByteUtils.readCompactString(request);
            int partitionCount = ByteUtils.readCompactArrayLength(request);

            ClusterMetadata.TopicInfo topic = metadata.getTopic(topicName);

            ByteUtils.writeCompactString(body, topicName);
            ByteUtils.writeCompactArrayLength(body, Math.max(partitionCount, 0));

            for (int p = 0; p < partitionCount; p++) {
                int partitionIndex = request.getInt();
                byte[] recordsBytes = ByteUtils.readCompactBytes(request);
                ByteUtils.skipTagBuffer(request);

                PartitionLog log = topic == null ? null : topic.partitions.get(partitionIndex);

                ByteUtils.writeInt(body, partitionIndex);
                if (log == null) {
                    ByteUtils.writeShort(body, ApiConstants.ERROR_UNKNOWN_TOPIC_OR_PARTITION);
                    ByteUtils.writeLong(body, -1); // base_offset
                    ByteUtils.writeLong(body, -1); // log_append_time
                    ByteUtils.writeLong(body, 0); // log_start_offset
                    ByteUtils.writeCompactArrayLength(body, 0); // record_errors
                    ByteUtils.writeCompactString(body, "Unknown topic or partition");
                } else {
                    List<RecordBatchCodec.DecodedRecord> decoded = RecordBatchCodec.decodeAllBatches(recordsBytes == null ? new byte[0] : recordsBytes);
                    List<byte[]> values = decoded.stream().map(r -> r.value).collect(java.util.stream.Collectors.toList());
                    long baseOffset = log.append(values);

                    ByteUtils.writeShort(body, ApiConstants.ERROR_NONE);
                    ByteUtils.writeLong(body, baseOffset);
                    ByteUtils.writeLong(body, -1); // log_append_time
                    ByteUtils.writeLong(body, 0); // log_start_offset
                    ByteUtils.writeCompactArrayLength(body, 0); // record_errors
                    ByteUtils.writeCompactString(body, null); // error_message
                }
                ByteUtils.writeEmptyTagBuffer(body);
            }
            ByteUtils.skipTagBuffer(request); // topic-level tag buffer
            ByteUtils.writeEmptyTagBuffer(body);
        }
        ByteUtils.skipTagBuffer(request); // top-level tag buffer

        ByteUtils.writeInt(body, 0); // throttle_time_ms
        ByteUtils.writeEmptyTagBuffer(body);

        return frame(correlationId, true, body.toByteArray());
    }

    // ---- Framing helpers ----

    private byte[] buildUnsupportedVersionResponse(short apiKey, int correlationId) {
        if (apiKey == ApiConstants.API_VERSIONS) {
            return buildApiVersionsResponse(correlationId, ApiConstants.ERROR_UNSUPPORTED_VERSION);
        }
        LOGGER.warning("Unsupported version for api key " + apiKey + "; closing with a bare response");
        return buildBareResponse(correlationId);
    }

    /** correlation_id plus an empty tag buffer and no body - used only for error/unknown paths. */
    private byte[] buildBareResponse(int correlationId) {
        return frame(correlationId, true, new byte[0]);
    }

    private byte[] frame(int correlationId, boolean flexibleHeader, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteUtils.writeInt(out, correlationId);
        if (flexibleHeader) {
            ByteUtils.writeEmptyTagBuffer(out);
        }
        out.write(body, 0, body.length);
        return out.toByteArray();
    }
}
