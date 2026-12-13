package io.effective.retrieval.core.api.model;

import java.nio.file.Path;
import java.util.List;

public record ArtifactLinkEvidenceRecord(
        String producer,
        String sourcePath,
        int startLine,
        Integer endLine,
        EvidencePrecision precision,
        Confidence confidence,
        String extractionReason,
        List<String> diagnostics
) {
    public ArtifactLinkEvidenceRecord {
        producer = required(producer, "producer");
        sourcePath = required(sourcePath, "sourcePath");
        if (Path.of(sourcePath).isAbsolute() || sourcePath.contains("..")) {
            throw new IllegalArgumentException("sourcePath must be project-root-relative");
        }
        if (startLine < 1) {
            throw new IllegalArgumentException("startLine must be 1-based");
        }
        if (endLine != null && endLine < startLine) {
            throw new IllegalArgumentException("endLine must be >= startLine");
        }
        precision = java.util.Objects.requireNonNull(precision, "precision");
        confidence = java.util.Objects.requireNonNull(confidence, "confidence");
        extractionReason = required(extractionReason, "extractionReason");
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        if ((precision == EvidencePrecision.PARTIAL_LINE || precision == EvidencePrecision.FILE_LEVEL)
                && diagnostics.isEmpty()) {
            throw new IllegalArgumentException("reduced-precision evidence requires diagnostics");
        }
    }

    public String lineRange() {
        return endLine == null ? "L" + startLine : "L" + startLine + "-L" + endLine;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
