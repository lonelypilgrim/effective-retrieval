package io.effective.retrieval.core.api.model.cluster;

import java.util.List;

/**
 * Pre-computed cluster summary block surfaced by {@code cluster_for_artifact}
 * and {@code describe_cluster} (Feature 059, research R8). Every list field is
 * sourced verbatim from 056's {@code ClusterRecord} (bounded per FR-009). NO
 * computed-at-query-time fields (no module-dominance, no aggregate edge weight,
 * no dominant {@code WeightTier}) — those are documented fast-follows.
 */
public record ClusterSummary(
        int clusterSize,
        String algorithm,
        String primaryName,
        List<KindCount> dominantKinds,
        List<String> topTerms,
        List<String> tableNames,
        List<String> urlPatterns,
        List<String> riskTags,
        List<String> entrypoints,
        List<String> bridges
) {
    public ClusterSummary {
        dominantKinds = dominantKinds == null ? List.of() : List.copyOf(dominantKinds);
        topTerms = topTerms == null ? List.of() : List.copyOf(topTerms);
        tableNames = tableNames == null ? List.of() : List.copyOf(tableNames);
        urlPatterns = urlPatterns == null ? List.of() : List.copyOf(urlPatterns);
        riskTags = riskTags == null ? List.of() : List.copyOf(riskTags);
        entrypoints = entrypoints == null ? List.of() : List.copyOf(entrypoints);
        bridges = bridges == null ? List.of() : List.copyOf(bridges);
    }
}
