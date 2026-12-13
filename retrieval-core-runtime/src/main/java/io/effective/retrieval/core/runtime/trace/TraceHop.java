package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.Objects;

/**
 * Feature 169 — one evidence-labelled hop on a trace (RC-002/FR-017). Every reached node carries the
 * producing link's producer, project-root-relative source path, 1-based line (+optional range),
 * reason, and confidence band <em>verbatim</em> — this type never upgrades a band. {@link #advisory()}
 * is a presentation hint (true for INFERRED/HEURISTIC), never a blocker.
 *
 * @param artifactId   stable id of the reached node
 * @param kind         namespaced artifact kind
 * @param linkType     the link traversed to reach it ({@code null} for a root)
 * @param producer     producing plugin/component id
 * @param sourcePath   project-root-relative source file path ({@code ""} when unknown)
 * @param sourceLine   1-based start line, or {@code null} when unavailable
 * @param sourceLineEnd 1-based end line, or {@code null} when no range is known
 * @param reason       extraction/match reason
 * @param confidence   EXACT / INFERRED / HEURISTIC / MANUAL — verbatim from the link, never upgraded
 */
public record TraceHop(
        String artifactId,
        String kind,
        String linkType,
        String producer,
        String sourcePath,
        Integer sourceLine,
        Integer sourceLineEnd,
        String reason,
        Confidence confidence
) {
    public TraceHop {
        artifactId = required(artifactId, "artifactId");
        kind = required(kind, "kind");
        producer = producer == null ? "" : producer.trim();
        sourcePath = sourcePath == null ? "" : sourcePath.trim();
        reason = reason == null ? "" : reason.trim();
        confidence = Objects.requireNonNull(confidence, "confidence");
        if (sourceLine != null && sourceLine < 1) {
            throw new IllegalArgumentException("sourceLine must be 1-based");
        }
        if (sourceLineEnd != null && sourceLine != null && sourceLineEnd < sourceLine) {
            throw new IllegalArgumentException("sourceLineEnd must be >= sourceLine");
        }
    }

    /** True iff this hop's band is advisory ({@link Confidence#INFERRED} or {@link Confidence#HEURISTIC}). */
    public boolean advisory() {
        return confidence == Confidence.INFERRED || confidence == Confidence.HEURISTIC;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
