package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (SC-009 / FR-023, T038): tokenization changes which TERMS an artifact's text produces.
 * It must not change the artifact.
 *
 * <p>The claim SC-009 makes — no artifact count, link count, evidence path or confidence value moves
 * on any corpus — is a claim about the graph, which this module does not own. What this module CAN
 * prove, and what the graph-level claim rests on, is that the round-tripped artifact is identical
 * under both modes: same id, kind, module, name, qualified name, summary, searchable text, source
 * location, producer, generation and evidence list, field for field.
 *
 * <p>This is what makes "only the analysis moved" a verified statement rather than an intention.
 * {@code ArtifactSearchDocument} is untouched by this feature; if a future change made the stored
 * document mode-dependent, every consumer that reloads artifacts from Lucene would silently start
 * seeing two different graphs depending on a search setting.
 */
class TokenizationStoredShapeIdentityTest {

    private static final List<Artifact> CORPUS = List.of(
            LuceneArtifactSearchFixtures.artifact(
                    "java.class:com.acme.ContainerSearchService", "java.class", "core",
                    "ContainerSearchService", "com.acme.ContainerSearchService",
                    "java.class:com.acme.ContainerSearchService java.class ContainerSearchService "
                            + "com.acme.ContainerSearchService findByUserId TRANSFER_EXECUTE",
                    "src/main/java/com/acme/ContainerSearchService.java"),
            LuceneArtifactSearchFixtures.artifact(
                    "config.property:transfer.execution.enabled", "config.property", "conf",
                    "transfer.execution.enabled", "transfer.execution.enabled",
                    "config.property:transfer.execution.enabled config.property transfer.execution.enabled",
                    "src/main/resources/app.properties"));

    @Test
    void theRoundTrippedArtifactIsIdenticalUnderBothModes() {
        LuceneArtifactSearch legacy = TokenizationFixtures.searcherFor(TokenizationMode.LEGACY, CORPUS);
        LuceneArtifactSearch aware =
                TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE, CORPUS);

        for (Artifact source : CORPUS) {
            Artifact fromLegacy = legacy.getById(source.id()).orElseThrow();
            Artifact fromAware = aware.getById(source.id()).orElseThrow();

            assertThat(fromAware)
                    .as("the stored artifact for %s must not depend on the tokenization mode", source.id())
                    .isEqualTo(fromLegacy);
        }
    }

    /**
     * The evidence half, asserted on its own so a record-equality regression cannot quietly become
     * "evidence is empty in both modes, therefore equal". Evidence is the constitution's central
     * guarantee; an assertion about it should not be reachable by two empty lists.
     */
    @Test
    void evidencePathsLineRangesAndConfidenceAreIdenticalAndNonEmptyUnderBothModes() {
        LuceneArtifactSearch legacy = TokenizationFixtures.searcherFor(TokenizationMode.LEGACY, CORPUS);
        LuceneArtifactSearch aware =
                TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE, CORPUS);

        for (Artifact source : CORPUS) {
            Artifact fromLegacy = legacy.getById(source.id()).orElseThrow();
            Artifact fromAware = aware.getById(source.id()).orElseThrow();

            assertThat(fromAware.evidence()).isNotEmpty();
            assertThat(fromAware.evidence()).isEqualTo(fromLegacy.evidence());
            assertThat(fromAware.sourceLocation()).isEqualTo(fromLegacy.sourceLocation());
            assertThat(fromAware.searchableText()).isEqualTo(fromLegacy.searchableText());
        }
    }

    /** The count itself: neither mode adds, drops or merges a document. */
    @Test
    void theDocumentCountIsIdenticalUnderBothModes() {
        assertThat(TokenizationFixtures.searcherFor(TokenizationMode.IDENTIFIER_AWARE, CORPUS).documentCount())
                .isEqualTo(TokenizationFixtures.searcherFor(TokenizationMode.LEGACY, CORPUS).documentCount())
                .isEqualTo(CORPUS.size());
    }
}
