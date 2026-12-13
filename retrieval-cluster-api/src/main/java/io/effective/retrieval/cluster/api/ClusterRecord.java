package io.effective.retrieval.cluster.api;

import java.util.List;
import java.util.Map;

public record ClusterRecord(
    String id,
    String stableKey,
    String primaryName,
    List<String> memberArtifactIds,
    List<String> bridgeArtifactIds,
    List<String> entrypointArtifactIds,
    Map<String, Integer> artifactKindCounts,
    List<String> topTerms,
    List<String> tableNames,
    List<String> urlPatterns,
    List<String> neighborClusterIds,
    List<String> diagnostics,
    String memberHash,
    String generationId,
    List<String> riskTags
) {
    public ClusterRecord {
        memberArtifactIds = memberArtifactIds == null ? List.of() : List.copyOf(memberArtifactIds);
        bridgeArtifactIds = bridgeArtifactIds == null ? List.of() : List.copyOf(bridgeArtifactIds);
        entrypointArtifactIds = entrypointArtifactIds == null ? List.of() : List.copyOf(entrypointArtifactIds);
        artifactKindCounts = artifactKindCounts == null ? Map.of() : Map.copyOf(artifactKindCounts);
        topTerms = topTerms == null ? List.of() : List.copyOf(topTerms);
        tableNames = tableNames == null ? List.of() : List.copyOf(tableNames);
        urlPatterns = urlPatterns == null ? List.of() : List.copyOf(urlPatterns);
        neighborClusterIds = neighborClusterIds == null ? List.of() : List.copyOf(neighborClusterIds);
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        riskTags = riskTags == null ? List.of() : List.copyOf(riskTags);
    }
}
