package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.Objects;

/**
 * Feature 280 (data-model §2): the complete proof trace carried by every appended GRAPH row. An appended
 * row NEVER exists without a fully-populated {@code ExpansionProvenance} (Principle III / FR-006) — the
 * row was reached from {@code seedArtifactId} (a lexical seed) by crossing exactly one reverse edge of
 * type {@code linkType} with confidence {@code hopConfidence}. All reasons are real (a real edge, a real
 * seed, a real confidence); nothing is fabricated.
 *
 * <p>{@link #explanation()} renders the ONE canonical template (FR-006):
 * {@code graph-expanded from <seedArtifactId> via <linkType> (<CONFIDENCE_UPPER>)}.
 */
public record ExpansionProvenance(
        String seedArtifactId,
        double seedScore,
        String linkType,
        Confidence hopConfidence,
        int hopDistance
) {
    public ExpansionProvenance {
        seedArtifactId = require(seedArtifactId, "seedArtifactId");
        linkType = require(linkType, "linkType");
        hopConfidence = Objects.requireNonNull(hopConfidence, "hopConfidence");
        if (hopDistance < 1) {
            throw new IllegalArgumentException("hopDistance must be positive");
        }
    }

    /** The single canonical FR-006 explanation string carried into {@code RankedResult.explanation}. */
    public String explanation() {
        return "graph-expanded from " + seedArtifactId + " via " + linkType + " (" + hopConfidence.name() + ")";
    }

    private static String require(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
