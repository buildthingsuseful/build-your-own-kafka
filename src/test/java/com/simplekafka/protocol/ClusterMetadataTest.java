package com.simplekafka.protocol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ClusterMetadataTest {

    @Test
    void createTopicIfAbsentCreatesPartitionsAndIsIdempotent(@TempDir Path tempDir) throws IOException {
        ClusterMetadata metadata = new ClusterMetadata(tempDir.toString());

        ClusterMetadata.TopicInfo created = metadata.createTopicIfAbsent("test-topic", 3);
        assertEquals("test-topic", created.name);
        assertEquals(3, created.partitions.size());

        ClusterMetadata.TopicInfo again = metadata.createTopicIfAbsent("test-topic", 3);
        assertEquals(created.id, again.id, "creating the same topic twice should not change its id");
        assertEquals(3, again.partitions.size());
    }

    @Test
    void getTopicReturnsNullForUnknownTopic(@TempDir Path tempDir) throws IOException {
        ClusterMetadata metadata = new ClusterMetadata(tempDir.toString());
        assertNull(metadata.getTopic("does-not-exist"));
    }

    @Test
    void topicIdIsStablePersistedAcrossLoadExisting(@TempDir Path tempDir) throws IOException {
        ClusterMetadata first = new ClusterMetadata(tempDir.toString());
        ClusterMetadata.TopicInfo created = first.createTopicIfAbsent("foo", 1);
        UUID originalId = created.id;

        ClusterMetadata reloaded = new ClusterMetadata(tempDir.toString());
        reloaded.loadExisting();

        ClusterMetadata.TopicInfo reloadedTopic = reloaded.getTopic("foo");
        assertNotNull(reloadedTopic);
        assertEquals(originalId, reloadedTopic.id);
        assertEquals(1, reloadedTopic.partitions.size());
    }

    @Test
    void loadExistingCreatesDataDirectoryWhenMissing(@TempDir Path tempDir) throws IOException {
        Path missingDir = tempDir.resolve("does-not-exist-yet");
        ClusterMetadata metadata = new ClusterMetadata(missingDir.toString());

        metadata.loadExisting();

        assertEquals(0, metadata.allTopics().size());
    }
}
