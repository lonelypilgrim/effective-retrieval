package io.effective.retrieval.core.api.model.cluster;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;

/**
 * One member of a cluster surfaced by {@code describe_cluster} (Feature 059).
 *
 * <p>{@code membershipEvidence} is <strong>null in v1</strong> — research R2
 * confirms 056's {@code ClusterMembership} record carries no per-link
 * contribution evidence. Instead the envelope's primary {@code evidence} list
 * carries each surfaced member's {@code Artifact.evidence()} from the artifact
 * index (path, 1-based line, stable producer). When the artifact id does not
 * resolve in the index, {@code kind}/{@code name}/{@code sourceLocation}/
 * {@code confidence} are all null (mirrors 058's missing-neighbor rule).
 */
public record ClusterMemberItem(
        String artifactId,
        String kind,
        String name,
        String sourceLocation,
        Confidence confidence,
        Evidence membershipEvidence
) {
}
