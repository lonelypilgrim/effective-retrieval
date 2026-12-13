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
 * Feature 343 (FR-010, SC-008) — an index written before this feature acquires the two calls-facet keys
 * on its next <em>ordinary</em> run, with no {@code --force}.
 *
 * <p>The sibling {@code EvidencePrecisionSchemaBumpTest} makes the same argument for feature 338's
 * {@code "2" -> "3"}. Repeating it for {@code "3" -> "4"} is not duplication: the pin that matters is the
 * literal {@code "3"}, which is the version <em>every existing on-disk index in the wild carries right
 * now</em>. Feature 338's cells assert against {@code "2"} and would all stay green with this bump
 * reverted.
 *
 * <p>Why the bump is load-bearing here specifically: the incremental write set is chosen by
 * {@code ArtifactContentFingerprint}, which hashes the Artifact, so a producer newly minting
 * {@code Link.fields} keys leaves unchanged files unvisited and their {@code calls} links unlabelled.
 * Unlabelled hops fail OPEN by design (SC-010), so without the rebuild the two flagship-walk defaults
 * would never bite on most of an existing corpus — silently, and permanently, because no second bump is
 * planned.
 */
class CallsFacetSchemaBumpTest {

    /** The schema version every index written before feature 343 carries on disk. */
    private static final String PRE_343_VERSION = "3";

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
    @DisplayName("the shipped schema version is no longer the pre-343 \"3\" (SC-008)")
    void theShippedVersionMovedPastThePre343One() {
        assertThat(LuceneArtifactSearch.INDEX_SCHEMA_VERSION)
                .as("invocationForm/targetResolution are newly minted Link.fields keys the flagship walks "
                        + "FILTER on; leaving the version at %s would let every existing index keep serving "
                        + "unlabelled calls links that fail open forever", PRE_343_VERSION)
                .isNotEqualTo(PRE_343_VERSION);
    }

    @Test
    @DisplayName("a pre-343 index self-heals on an ordinary run, with no --force")
    void aPre343IndexSelfHealsWithoutForce() {
        IncrementalIndexingPlan plan = decideOrdinaryRun(PRE_343_VERSION);

        assertThat(plan.decision())
                .isEqualTo(IncrementalIndexingPlan.Decision.FULL_REBUILD);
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
