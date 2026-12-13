package io.effective.retrieval.core.api.model;

import java.util.List;

public record RankedRetrievalResultRecord(
        String artifactId,
        MatchPhase phase,
        double score,
        int rank,
        EvidenceStatus evidenceStatus,
        List<ArtifactLinkEvidenceRecord> evidence,
        List<String> diagnostics
) {
    public RankedRetrievalResultRecord {
        artifactId = required(artifactId, "artifactId");
        phase = java.util.Objects.requireNonNull(phase, "phase");
        if (score < 0.0 || score > 1.0) {
            throw new IllegalArgumentException("score must be normalized between 0 and 1");
        }
        if (rank < 1) {
            throw new IllegalArgumentException("rank must be 1-based");
        }
        evidenceStatus = java.util.Objects.requireNonNull(evidenceStatus, "evidenceStatus");
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        if (evidenceStatus == EvidenceStatus.PRESENT && evidence.isEmpty()) {
            throw new IllegalArgumentException("present evidence status requires evidence records");
        }
        if (evidenceStatus == EvidenceStatus.MISSING && diagnostics.isEmpty()) {
            throw new IllegalArgumentException("missing evidence requires diagnostics");
        }
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
