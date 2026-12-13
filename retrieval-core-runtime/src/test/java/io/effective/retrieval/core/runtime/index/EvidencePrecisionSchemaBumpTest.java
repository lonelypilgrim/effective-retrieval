package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-008a, SC-012) — an index written before this feature acquires the new stored field
 * on its next <em>ordinary</em> run.
 *
 * <p>The bump is not cosmetic. On a normal incremental the write set is chosen by
 * {@code ArtifactContentFingerprint}, which hashes the <strong>Artifact</strong> rather than the
 * produced Lucene document, and {@code precision} deliberately does not enter it (FR-012). A producer
 * newly declaring a precision therefore leaves its artifact classified <em>unchanged</em>, so its
 * stored document is never revisited. Without the schema bump the field would reach only artifacts
 * that happened to change for unrelated reasons — making the presence of {@code precision} a fact
 * about indexing history rather than about the producer, which is precisely the dishonesty this
 * feature exists to remove.
 *
 * <p>These cells fail if someone reverts {@code LuceneIndexSchema.VERSION} to {@code "2"}, which is
 * the point: the bump is load-bearing and looks removable.
 */
class EvidencePrecisionSchemaBumpTest {

    /** The schema version every index written before feature 338 carries on disk. */
    private static final String PRE_338_VERSION = "2";

    private static final String HASH = "sha256:hash";
    private static final List<String> PLUGINS = List.of("java-source", "tests-junit");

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
    @DisplayName("the shipped schema version is no longer the one pre-338 indexes carry")
    void theShippedVersionMovedPastThePre338One() {
        assertThat(LuceneArtifactSearch.INDEX_SCHEMA_VERSION)
                .as("evidencePrecision is a new stored shape; leaving the version at %s would let "
                        + "every existing index keep serving documents that can never acquire it",
                        PRE_338_VERSION)
                .isNotEqualTo(PRE_338_VERSION);
    }

    @Test
    @DisplayName("a pre-338 index self-heals on an ordinary run, with no --force (SC-012)")
    void aPre338IndexSelfHealsWithoutForce() {
        IncrementalIndexingPlan plan = decideOrdinaryRun(PRE_338_VERSION);

        assertThat(plan.decision())
                .isEqualTo(IncrementalIndexingPlan.Decision.FULL_REBUILD);
        assertThat(plan.fallbackReason())
                .as("the reason must name the schema, not merely rebuild: 'it rebuilt somehow' "
                        + "does not distinguish this from no_cache or corrupt_cache")
                .isEqualTo("index_schema_mismatch");
    }

    @Test
    @DisplayName("an index already at the shipped version is not rebuilt for this reason")
    void anIndexAtTheShippedVersionIsNotRebuilt() {
        IncrementalIndexingPlan plan = decideOrdinaryRun(LuceneArtifactSearch.INDEX_SCHEMA_VERSION);

        assertThat(plan.fallbackReason())
                .as("a matching version must not trigger a rebuild, or every run would be a full "
                        + "rebuild and the bump would be indistinguishable from a stuck build")
                .isNotEqualTo("index_schema_mismatch");
    }
}
