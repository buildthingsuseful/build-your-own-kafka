package com.simplekafka.protocol;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory registry of topics/partitions for the real-Kafka-protocol broker, backed
 * by an on-disk directory layout (data/protocol/&lt;topic&gt;/&lt;partition&gt;/00000000000000000000.log).
 *
 * Real Kafka (KRaft mode) derives this metadata by replaying a "__cluster_metadata" log.
 * Building that log format is out of scope here; instead, topics are either created
 * programmatically at startup or discovered by scanning the data directory, with each
 * topic's UUID persisted in a small marker file so it stays stable across restarts.
 */
public class ClusterMetadata {
    private static final String DEFAULT_DATA_DIR = "data/protocol";
    private static final String TOPIC_ID_FILE = ".topic-id";

    private final String dataDir;
    private final Map<String, TopicInfo> topics = new ConcurrentHashMap<>();

    public ClusterMetadata() {
        this(DEFAULT_DATA_DIR);
    }

    public ClusterMetadata(String dataDir) {
        this.dataDir = dataDir;
    }

    public static final class TopicInfo {
        public final String name;
        public final UUID id;
        public final Map<Integer, PartitionLog> partitions = new ConcurrentHashMap<>();

        TopicInfo(String name, UUID id) {
            this.name = name;
            this.id = id;
        }
    }

    /** Load any topics already present on disk from a previous run. */
    public void loadExisting() throws IOException {
        File root = new File(dataDir);
        if (!root.exists()) {
            root.mkdirs();
            return;
        }
        File[] topicDirs = root.listFiles(File::isDirectory);
        if (topicDirs == null) {
            return;
        }
        for (File topicDir : topicDirs) {
            String topicName = topicDir.getName();
            UUID topicId = readOrCreateTopicId(topicDir);
            TopicInfo info = new TopicInfo(topicName, topicId);

            File[] partitionDirs = topicDir.listFiles(File::isDirectory);
            if (partitionDirs != null) {
                for (File partitionDir : partitionDirs) {
                    int partitionId = Integer.parseInt(partitionDir.getName());
                    String logPath = partitionDir.getPath() + File.separator + "00000000000000000000.log";
                    info.partitions.put(partitionId, new PartitionLog(logPath));
                }
            }
            topics.put(topicName, info);
        }
    }

    /** Create a topic with the given number of partitions if it doesn't already exist. */
    public TopicInfo createTopicIfAbsent(String topicName, int numPartitions) throws IOException {
        TopicInfo existing = topics.get(topicName);
        if (existing != null) {
            return existing;
        }

        File topicDir = new File(dataDir, topicName);
        topicDir.mkdirs();
        UUID topicId = readOrCreateTopicId(topicDir);
        TopicInfo info = new TopicInfo(topicName, topicId);

        for (int i = 0; i < numPartitions; i++) {
            File partitionDir = new File(topicDir, String.valueOf(i));
            partitionDir.mkdirs();
            String logPath = partitionDir.getPath() + File.separator + "00000000000000000000.log";
            info.partitions.put(i, new PartitionLog(logPath));
        }

        topics.put(topicName, info);
        return info;
    }

    private UUID readOrCreateTopicId(File topicDir) throws IOException {
        File idFile = new File(topicDir, TOPIC_ID_FILE);
        if (idFile.exists()) {
            String content = new String(Files.readAllBytes(idFile.toPath()), StandardCharsets.UTF_8).trim();
            return UUID.fromString(content);
        }
        UUID id = UUID.randomUUID();
        Files.write(idFile.toPath(), id.toString().getBytes(StandardCharsets.UTF_8));
        return id;
    }

    public TopicInfo getTopic(String name) {
        return topics.get(name);
    }

    public List<TopicInfo> allTopics() {
        return List.copyOf(topics.values());
    }
}
