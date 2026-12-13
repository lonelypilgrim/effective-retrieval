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
 * Feature 522 (plan D8) — an index written before this feature acquires {@code feign.http.invokes} on its next
 * <em>ordinary</em> run, with no {@code --force}. <b>Drives</b>: red until {@code LuceneIndexSchema.VERSION}
 * moves {@code "8" → "9"}.
 *
 * <p>The new mint changes LINKS and no artifact, the 344/367 shape: the incremental write set is chosen by
 * {@code ArtifactContentFingerprint} over artifacts, so without the bump an unchanged Feign client file's links
 * would depend on indexing history. Plan R2 reads spring-beans as rebuilding on every run anyway; the bump makes
 * the upgrade unconditional rather than dependent on that reading.
 *
 * <p><b>Why the literal {@code "8"}.</b> It is the version every index written before 522 carries. The sibling
 * bump tests name {@code "6"} and {@code "7"} and would stay green with this bump reverted; only a cell naming
 * {@code "8"} fails. The exact new value {@code "9"} is pinned by {@code CompatibilityFingerprintTest} and
 * {@code IndexingCoordinatorStampTest} (plan gate r1).
 */
class FeignInvokesSchemaBumpTest {

    /** The schema version every index written before feature 522 carries on disk. */
    private static final String PRE_522_VERSION = "8";

    private static final String HASH = "sha256:hash";
    private static final List<String> PLUGINS = List.of("java-source", "spring-beans");

    private static FileFactCache.CacheContents cacheAt(String indexSchemaVersion) {
        return new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(
                        FileFactCache.CACHE_SCHEMA_VERSION, indexSchemaVersion, PLUGINS, HASH),
                Map.of(), Map.of(), List.of());
    }

    private static IncrementalIndexingPlan decideOrdinaryRun(String storedSchemaVersion) {
        // force = false throughout: the whole claim is that no operator step is required (FR-010).
        return IncrementalIndexingPlan.decide(
                Optional.of(cacheAt(storedSchemaVersion)),
                HASH,
                PLUGINS,
                LuceneArtifactSearch.INDEX_SCHEMA_VERSION,
                new ChangeDetector.ChangeSet(Set.of(), Set.of("b.node"), Set.of(), Set.of("other")),
                true, true, true);
    }

    @Test
    @DisplayName("the shipped schema version is no longer the pre-522 \"8\"")
    void theShippedVersionMovedPastThePre522One() {
        assertThat(LuceneArtifactSearch.INDEX_SCHEMA_VERSION)
                .as("feign.http.invokes changes links and no artifact; leaving the version at %s makes "
                        + "an existing index's Feign links a fact about indexing history", PRE_522_VERSION)
                .isNotEqualTo(PRE_522_VERSION);
    }

    @Test
    @DisplayName("a pre-522 index self-heals on an ordinary run, with no --force")
    void aPre522IndexSelfHealsWithoutForce() {
        IncrementalIndexingPlan plan = decideOrdinaryRun(PRE_522_VERSION);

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
