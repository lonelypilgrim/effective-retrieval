package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 472 (FR-006, diff gate r2): an index written before this feature is planned for a full rebuild
 * ({@code index_schema_mismatch}) on its next <em>ordinary</em> run, with no {@code --force}, so every
 * document is re-written with the stored-only {@code literalText} field.
 * <b>Drives</b>: red until {@code LuceneIndexSchema.VERSION} moves {@code "7" → "8"}.
 *
 * <p><b>Why the bump is load-bearing.</b> The incremental write set is chosen by
 * {@code ArtifactContentFingerprint}, which hashes the Artifact. 472 changes no artifact: it adds a
 * Lucene field derived from fields the artifact already had. Without the bump an existing index gains
 * the field only on files edited since the upgrade, so verbatim support, and the served page, would
 * depend on indexing history rather than on the source.
 *
 * <p><b>Why the literal {@code "7"}.</b> It is the version every index written before 472 carries. The
 * sibling bump tests name older versions and stay green with this bump reverted.
 */
class LiteralTextSchemaBumpTest {

    /** The schema version every index written before feature 472 carries on disk. */
    private static final String PRE_472_VERSION = "7";

    private static final String HASH = "sha256:hash";
    private static final List<String> PLUGINS = List.of("java-source");

    private static FileFactCache.CacheContents cacheAt(String indexSchemaVersion) {
        return new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(
                        FileFactCache.CACHE_SCHEMA_VERSION, indexSchemaVersion, PLUGINS, HASH),
                Map.of(), Map.of(), List.of());
    }

    private static IncrementalIndexingPlan decideOrdinaryRun(String storedSchemaVersion) {
        // force = false throughout: the whole claim is that no operator step is required.
        return IncrementalIndexingPlan.decide(
                Optional.of(cacheAt(storedSchemaVersion)),
                HASH,
                PLUGINS,
                LuceneArtifactSearch.INDEX_SCHEMA_VERSION,
                new ChangeDetector.ChangeSet(Set.of(), Set.of("b.node"), Set.of(), Set.of("other")),
                true, true, true);
    }

    @Test
    @DisplayName("the shipped schema version is no longer the pre-472 \"7\" (FR-006)")
    void theShippedVersionMovedPastThePre472One() {
        assertThat(LuceneArtifactSearch.INDEX_SCHEMA_VERSION)
                .as("472 changes no artifact, so ArtifactContentFingerprint never revisits an unchanged file and its "
                        + "document never gains literalText. Leaving the version at %s makes verbatim support a "
                        + "fact about indexing history on every existing index", PRE_472_VERSION)
                .isNotEqualTo(PRE_472_VERSION);
    }

    @Test
    @DisplayName("a pre-472 index self-heals on an ordinary run, with no --force")
    void aPre472IndexSelfHealsWithoutForce() {
        IncrementalIndexingPlan plan = decideOrdinaryRun(PRE_472_VERSION);

        assertThat(plan.decision()).isEqualTo(IncrementalIndexingPlan.Decision.FULL_REBUILD);
        assertThat(plan.fallbackReason())
                .as("the reason must name the schema, not merely rebuild: 'it rebuilt somehow' does not "
                        + "distinguish this from no_cache or corrupt_cache")
                .isEqualTo("index_schema_mismatch");
    }

    @Test
    @DisplayName("an index already at the shipped version is not rebuilt for this reason")
    void anIndexAtTheShippedVersionIsNotRebuilt() {
        IncrementalIndexingPlan plan = decideOrdinaryRun(LuceneArtifactSearch.INDEX_SCHEMA_VERSION);

        assertThat(plan.fallbackReason())
                .as("a matching version must not trigger a rebuild, or every run would be a full rebuild "
                        + "and the bump would be indistinguishable from a stuck build")
                .isNotEqualTo("index_schema_mismatch");
    }
}
