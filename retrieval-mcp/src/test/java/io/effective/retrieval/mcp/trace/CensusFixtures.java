package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.util.List;
import java.util.Map;

/**
 * Status fixtures for the census tests (feature 381).
 *
 * <p>Deliberately NOT a builder over the census itself: every fixture here is a
 * {@link RetrievalStatus}, the same input the production attempt site hands to
 * {@link TraceCensus#fromAttempt}. A fixture that constructed a {@link TraceCensus} directly would
 * let the tests agree with a mapping that never ran.
 */
final class CensusFixtures {

    private CensusFixtures() {
    }

    /** A validation summary with the two counts under test; {@code graphLinkCount} may be null. */
    static IndexingValidationSummary summary(String generationId, int artifactCount,
                                             int generatedLinkCount, Integer graphLinkCount) {
        return new IndexingValidationSummary(
                generationId, generationId, generationId, GenerationFreshnessState.CURRENT, 10L,
                List.of("java-source"), artifactCount, Map.of(), generatedLinkCount, graphLinkCount,
                Map.of(), Map.of(), List.of(), Map.of(), false,
                new IndexingValidationSummary.Truncation(1, 0, 0, 0, "none"), List.of());
    }

    /** A bound status carrying a summary. */
    static RetrievalStatus bound(String generationId, int artifactCount, Integer graphLinkCount) {
        int generated = graphLinkCount == null ? 0 : graphLinkCount;
        return new RetrievalStatus(generationId, generationId, "FRESH", List.of(),
                summary(generationId, artifactCount, generated, graphLinkCount));
    }

    /**
     * A bound status with NO validation summary — the live case, not a defensive branch.
     * {@code status()} omits the summary on routine polls because building it loads the graph
     * snapshot, and {@code RetrievalStatus}'s own javadoc names that omission as the reason feature
     * 316's {@code ZERO_ARTIFACTS} class never fires.
     */
    static RetrievalStatus boundWithoutSummary(String generationId) {
        return new RetrievalStatus(generationId, generationId, "FRESH", List.of(), null);
    }

    /** A status that was read and names no bound generation. */
    static RetrievalStatus unbound() {
        return new RetrievalStatus(null, null, "UNKNOWN", List.of(), null);
    }

    /** A status whose generation id is present but blank — an absence spelled with whitespace. */
    static RetrievalStatus blankGeneration() {
        return new RetrievalStatus("   ", null, "UNKNOWN", List.of(), null);
    }
}
