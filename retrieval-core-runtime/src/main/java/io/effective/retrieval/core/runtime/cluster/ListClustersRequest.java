package io.effective.retrieval.core.runtime.cluster;

/**
 * Bounded request for {@code list_clusters} (Feature 059). {@code cursor} is
 * nullable / blank for "first page". Non-positive {@code maxResults} or
 * {@code maxResponseSize} fall back to defaults (mirrors 058).
 */
public record ListClustersRequest(
        String cursor,
        int maxResults,
        int maxResponseSize
) {
    public static final int DEFAULT_MAX_RESULTS = 20;
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 32 * 1024;

    public ListClustersRequest {
        maxResults = maxResults > 0 ? maxResults : DEFAULT_MAX_RESULTS;
        maxResponseSize = maxResponseSize > 0 ? maxResponseSize : DEFAULT_MAX_RESPONSE_SIZE;
    }

    public static ListClustersRequest defaults() {
        return new ListClustersRequest(null, DEFAULT_MAX_RESULTS, DEFAULT_MAX_RESPONSE_SIZE);
    }

    public ListClustersRequest withCursor(String value) {
        return new ListClustersRequest(value, maxResults, maxResponseSize);
    }

    public ListClustersRequest withMaxResults(int value) {
        return new ListClustersRequest(cursor, value, maxResponseSize);
    }

    public ListClustersRequest withMaxResponseSize(int value) {
        return new ListClustersRequest(cursor, maxResults, value);
    }
}
