package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 351 (FR-011/FR-012, T013): an index states the tokenization mode it was built under, and
 * opening it while expecting the other mode is REFUSED.
 *
 * <p>The refusal is the point. Serving a stock-analyzed index through an identifier-aware query
 * analyzer produces two vocabularies that never meet — which is precisely the defect this feature
 * removes, re-entered from the upgrade path. Every assertion here pins the exact message rather than
 * "something threw", because the operator's only next step is named in it.
 */
class TokenizationStampMismatchTest {

    private static void commitWith(Directory directory, Map<String, String> userData) throws IOException {
        try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
            writer.setLiveCommitData(userData.entrySet());
            writer.commit();
        }
    }

    @Test
    void anIndexStampedLegacyServesWhenLegacyIsExpected(@TempDir Path workspace) throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            commitWith(directory, LuceneIndexSchema.commitMetadata(TokenizationMode.LEGACY, "gen-1"));

            assertThatCode(() -> LuceneIndexSchema.validateSupported(
                    directory, workspace, TokenizationMode.LEGACY)).doesNotThrowAnyException();
        }
    }

    @Test
    void anIndexStampedIdentifierAwareServesWhenIdentifierAwareIsExpected(@TempDir Path workspace)
            throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            commitWith(directory, LuceneIndexSchema.commitMetadata(TokenizationMode.IDENTIFIER_AWARE, "gen-1"));

            assertThatCode(() -> LuceneIndexSchema.validateSupported(
                    directory, workspace, TokenizationMode.IDENTIFIER_AWARE)).doesNotThrowAnyException();
        }
    }

    @Test
    void aLegacyStampedIndexIsRefusedWhenIdentifierAwareIsExpected(@TempDir Path workspace) throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            commitWith(directory, LuceneIndexSchema.commitMetadata(TokenizationMode.LEGACY, "gen-1"));

            assertThatThrownBy(() -> LuceneIndexSchema.validateSupported(
                    directory, workspace, TokenizationMode.IDENTIFIER_AWARE))
                    .isInstanceOf(LuceneArtifactSearchException.class)
                    .hasMessageContaining("tokenization mode mismatch")
                    .hasMessageContaining("built as legacy")
                    .hasMessageContaining("profile selects identifier-aware")
                    .hasMessageContaining("re-index");
        }
    }

    /** The converse direction, which a one-sided guard would silently allow. */
    @Test
    void anIdentifierAwareStampedIndexIsRefusedWhenLegacyIsExpected(@TempDir Path workspace) throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            commitWith(directory, LuceneIndexSchema.commitMetadata(TokenizationMode.IDENTIFIER_AWARE, "gen-1"));

            assertThatThrownBy(() -> LuceneIndexSchema.validateSupported(
                    directory, workspace, TokenizationMode.LEGACY))
                    .isInstanceOf(LuceneArtifactSearchException.class)
                    .hasMessageContaining("built as identifier-aware")
                    .hasMessageContaining("profile selects legacy");
        }
    }

    /**
     * <b>An absent stamp is UNSUPPORTED, never defaulted to legacy.</b> After the schema bump no
     * supported index can lack it, so absence means a corrupt or hand-edited commit — and quietly
     * reading it as legacy would serve exactly the disagreeing analyzer the stamp exists to prevent.
     */
    @Test
    void anIndexAtTheCurrentSchemaWithNoStampIsUnsupportedRatherThanAssumedLegacy(@TempDir Path workspace)
            throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            commitWith(directory, Map.of(LuceneIndexSchema.COMMIT_SCHEMA_VERSION, LuceneIndexSchema.VERSION));

            assertThatThrownBy(() -> LuceneIndexSchema.validateSupported(
                    directory, workspace, TokenizationMode.LEGACY))
                    .isInstanceOf(LuceneArtifactSearchException.class)
                    .hasMessageContaining("Unsupported")
                    .hasMessageContaining("tokenization mode: null")
                    .hasMessageContaining("legacy | identifier-aware");
        }
    }

    @Test
    void anUnrecognisedStampValueIsUnsupportedAndNamesTheAcceptedValues(@TempDir Path workspace)
            throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            commitWith(directory, Map.of(
                    LuceneIndexSchema.COMMIT_SCHEMA_VERSION, LuceneIndexSchema.VERSION,
                    LuceneIndexSchema.COMMIT_TOKENIZATION_MODE, "identifierAware"));

            assertThatThrownBy(() -> LuceneIndexSchema.validateSupported(
                    directory, workspace, TokenizationMode.IDENTIFIER_AWARE))
                    .isInstanceOf(LuceneArtifactSearchException.class)
                    .hasMessageContaining("tokenization mode: identifierAware")
                    .hasMessageContaining("legacy | identifier-aware");
        }
    }

    /**
     * The schema version is checked FIRST. A pre-351 index should be diagnosed by its version — the
     * accurate reason — rather than by a missing stamp, which would be a confusing way of saying
     * "built before this feature existed".
     */
    @Test
    void aPreviousSchemaVersionIsReportedByVersionNotByTheMissingStamp(@TempDir Path workspace)
            throws IOException {
        try (Directory directory = new ByteBuffersDirectory()) {
            commitWith(directory, Map.of(LuceneIndexSchema.COMMIT_SCHEMA_VERSION, "5"));

            assertThatThrownBy(() -> LuceneIndexSchema.validateSupported(
                    directory, workspace, TokenizationMode.LEGACY))
                    .isInstanceOf(LuceneArtifactSearchException.class)
                    .hasMessageContaining("Unsupported Lucene artifact index schema/version: 5")
                    .hasMessageNotContaining("tokenization");
        }
    }

    /** Both {@code commitMetadata} overloads stamp, so no write path can take the version alone. */
    @Test
    void bothCommitMetadataOverloadsCarryTheStamp() {
        assertThat(LuceneIndexSchema.commitMetadata(TokenizationMode.IDENTIFIER_AWARE))
                .containsEntry(LuceneIndexSchema.COMMIT_SCHEMA_VERSION, LuceneIndexSchema.VERSION)
                .containsEntry(LuceneIndexSchema.COMMIT_TOKENIZATION_MODE, "identifier-aware")
                .doesNotContainKey(LuceneIndexSchema.COMMIT_GENERATION_ID);

        assertThat(LuceneIndexSchema.commitMetadata(TokenizationMode.LEGACY, "gen-9"))
                .containsEntry(LuceneIndexSchema.COMMIT_SCHEMA_VERSION, LuceneIndexSchema.VERSION)
                .containsEntry(LuceneIndexSchema.COMMIT_TOKENIZATION_MODE, "legacy")
                .containsEntry(LuceneIndexSchema.COMMIT_GENERATION_ID, "gen-9");

        // A blank generation id degrades to the two-key form, still stamped.
        assertThat(LuceneIndexSchema.commitMetadata(TokenizationMode.LEGACY, "   "))
                .containsEntry(LuceneIndexSchema.COMMIT_TOKENIZATION_MODE, "legacy")
                .doesNotContainKey(LuceneIndexSchema.COMMIT_GENERATION_ID);
    }

    /**
     * Stamping is not optional. A null mode would write a stamp describing an analyzer nobody chose,
     * and the index would then VALIDATE against a mode it was not built with — worse than failing.
     */
    @Test
    void stampingRefusesANullModeRatherThanDefaultingIt() {
        assertThatThrownBy(() -> LuceneIndexSchema.commitMetadata(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tokenization mode is required");
        assertThatThrownBy(() -> LuceneIndexSchema.commitMetadata(null, "gen-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tokenization mode is required");
    }
}
