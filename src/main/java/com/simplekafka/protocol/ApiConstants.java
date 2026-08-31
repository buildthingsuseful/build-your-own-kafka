package com.simplekafka.protocol;

/**
 * API keys, supported version ranges, and error codes for the real-Kafka-protocol broker.
 */
public final class ApiConstants {
    private ApiConstants() {}

    public static final short PRODUCE = 0;
    public static final short FETCH = 1;
    public static final short API_VERSIONS = 18;
    public static final short DESCRIBE_TOPIC_PARTITIONS = 75;

    // The version of each API this broker implements. Real Kafka supports a range;
    // this broker only implements exactly one version per API to keep things simple.
    public static final short PRODUCE_VERSION = 9;
    public static final short FETCH_VERSION = 12;
    public static final short API_VERSIONS_MIN = 0;
    public static final short API_VERSIONS_MAX = 4;
    public static final short DESCRIBE_TOPIC_PARTITIONS_VERSION = 0;

    public static final short ERROR_NONE = 0;
    public static final short ERROR_UNKNOWN_TOPIC_OR_PARTITION = 3;
    public static final short ERROR_UNSUPPORTED_VERSION = 35;
    public static final short ERROR_UNKNOWN_TOPIC = 100;

    /** Whether this broker can handle the given (api_key, api_version) pair. */
    public static boolean isSupportedVersion(short apiKey, short apiVersion) {
        switch (apiKey) {
            case API_VERSIONS:
                return apiVersion >= API_VERSIONS_MIN && apiVersion <= API_VERSIONS_MAX;
            case DESCRIBE_TOPIC_PARTITIONS:
                return apiVersion == DESCRIBE_TOPIC_PARTITIONS_VERSION;
            case FETCH:
                return apiVersion == FETCH_VERSION;
            case PRODUCE:
                return apiVersion == PRODUCE_VERSION;
            default:
                return false;
        }
    }
}
