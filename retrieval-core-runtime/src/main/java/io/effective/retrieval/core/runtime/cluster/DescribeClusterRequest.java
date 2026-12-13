package io.effective.retrieval.core.runtime.cluster;

/**
 * Bounded request for {@code describe_cluster} (Feature 059). All limits
 * default to the contract values; a non-positive value is treated as "unset"
 * and replaced with the default. Offset fields support deterministic
 * follow-up re-issue ({@code CONTINUE_MEMBERS} / {@code EXPAND_LINEAGE}).
 */
public record DescribeClusterRequest(
        String clusterId,
        int maxMembers,
        int maxLineageNeighbors,
        int maxResponseSize,
        int membersOffset,
        int lineageOffset
) {
    public static final int DEFAULT_MAX_MEMBERS = 50;
    public static final int DEFAULT_MAX_LINEAGE_NEIGHBORS = 50;
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 32 * 1024;

    public DescribeClusterRequest {
        maxMembers = maxMembers > 0 ? maxMembers : DEFAULT_MAX_MEMBERS;
        maxLineageNeighbors = maxLineageNeighbors > 0 ? maxLineageNeighbors : DEFAULT_MAX_LINEAGE_NEIGHBORS;
        maxResponseSize = maxResponseSize > 0 ? maxResponseSize : DEFAULT_MAX_RESPONSE_SIZE;
        membersOffset = Math.max(membersOffset, 0);
        lineageOffset = Math.max(lineageOffset, 0);
    }

    public static DescribeClusterRequest of(String clusterId) {
        return new DescribeClusterRequest(clusterId, DEFAULT_MAX_MEMBERS, DEFAULT_MAX_LINEAGE_NEIGHBORS,
                DEFAULT_MAX_RESPONSE_SIZE, 0, 0);
    }

    public DescribeClusterRequest withMaxMembers(int value) {
        return new DescribeClusterRequest(clusterId, value, maxLineageNeighbors, maxResponseSize,
                membersOffset, lineageOffset);
    }

    public DescribeClusterRequest withMaxLineageNeighbors(int value) {
        return new DescribeClusterRequest(clusterId, maxMembers, value, maxResponseSize,
                membersOffset, lineageOffset);
    }

    public DescribeClusterRequest withMaxResponseSize(int value) {
        return new DescribeClusterRequest(clusterId, maxMembers, maxLineageNeighbors, value,
                membersOffset, lineageOffset);
    }

    public DescribeClusterRequest withMembersOffset(int value) {
        return new DescribeClusterRequest(clusterId, maxMembers, maxLineageNeighbors, maxResponseSize,
                value, lineageOffset);
    }

    public DescribeClusterRequest withLineageOffset(int value) {
        return new DescribeClusterRequest(clusterId, maxMembers, maxLineageNeighbors, maxResponseSize,
                membersOffset, value);
    }
}
