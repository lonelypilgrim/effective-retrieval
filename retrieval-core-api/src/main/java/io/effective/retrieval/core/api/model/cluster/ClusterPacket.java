package io.effective.retrieval.core.api.model.cluster;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import java.util.List;

/**
 * Bounded response envelope for the 059 clustering-retrieval tools
 * ({@code cluster_for_artifact}, {@code describe_cluster}, {@code list_clusters}).
 * Composed on demand from 056's already-persisted cluster snapshot — no
 * persisted field added; no schema or wire change.
 *
 * <p>Which optional fields are populated depends on the tool:
 * <ul>
 *   <li>{@code cluster_for_artifact}: {@link #cluster()} + {@link #summary()}
 *       when the artifact is clustered; everything else empty/null.</li>
 *   <li>{@code describe_cluster}: {@link #cluster()} + {@link #summary()} +
 *       {@link #members()} + {@link #lineage()}.</li>
 *   <li>{@code list_clusters}: {@link #clusters()} +
 *       {@link #totalClusterCount()} + {@link #nextCursor()} (when more pages
 *       exist).</li>
 * </ul>
 *
 * <p>Truncation and follow-up shapes are reused verbatim from 058's
 * {@code model.structure} package so agents see one consistent vocabulary.
 * {@link #responseConfidence()} is the single-value {@link Confidence} enum
 * (mirrors 058) — {@code EXACT} when the snapshot loaded clean AND no
 * truncation AND (for {@code cluster_for_artifact}) the artifact is clustered;
 * {@code INFERRED} otherwise.
 */
public record ClusterPacket(
        String generation,
        ClusterIdentity cluster,
        ClusterSummary summary,
        List<ClusterMemberItem> members,
        List<ClusterLineageEdge> lineage,
        List<ClusterListItem> clusters,
        Integer totalClusterCount,
        String nextCursor,
        List<Evidence> evidence,
        List<Diagnostic> diagnostics,
        List<StructureTruncation> truncation,
        List<StructureFollowup> followupHandles,
        Confidence responseConfidence
) {
    public ClusterPacket {
        members = members == null ? List.of() : List.copyOf(members);
        lineage = lineage == null ? List.of() : List.copyOf(lineage);
        clusters = clusters == null ? List.of() : List.copyOf(clusters);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        truncation = truncation == null ? List.of() : List.copyOf(truncation);
        followupHandles = followupHandles == null ? List.of() : List.copyOf(followupHandles);
    }
}
