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
 * Feature 367 (FR-009 / FR-010) — an index written before this feature acquires the widened
 * {@code spring.http.invokes} population on its next <em>ordinary</em> run, with no {@code --force} and
 * no operator step. <b>Drives</b>: red until {@code LuceneIndexSchema.VERSION} moves {@code "6" → "7"}.
 *
 * <p><b>Why the bump is load-bearing here specifically.</b> The incremental write set is chosen by
 * {@code ArtifactContentFingerprint}, which hashes the Artifact. Widening the rendezvous changes no
 * artifact at all — it changes which LINKS a client file mints — so an unchanged client file is never
 * revisited and its new link is never minted. Without the bump the widening is inert on every index
 * that already exists, permanently, because no second bump is planned.
 *
 * <p><b>Why the literal {@code "6"} rather than a derived constant.</b> {@code "6"} is the version every
 * on-disk index in the wild carries right now. The sibling {@code CallsFacetSchemaBumpTest} and
 * {@code EvidencePrecisionSchemaBumpTest} assert against {@code "3"} and {@code "2"} and would both stay
 * green with this bump reverted; only a cell naming {@code "6"} fails.
 *
 * <p>This module hosts the <b>rebuild-reason half only</b>. {@code retrieval-core-runtime} declares no
 * plugin dependency, and adding one to reach a spring-beans fixture would put a plugin dependency in a
 * core module — the Principle I violation this feature exists to reduce. SC-008's other half, that the
 * rebuild actually produces the widened link set, lives in {@code HttpInvokesSchemaBumpIT} in
 * {@code retrieval-tests}, the one module that depends on the whole plugin set.
 */
class HttpInvokesSchemaBumpTest {

    /** The schema version every index written before feature 367 carries on disk. */
    private static final String PRE_367_VERSION = "6";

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
    @DisplayName("the shipped schema version is no longer the pre-367 \"6\" (FR-009)")
    void theShippedVersionMovedPastThePre367One() {
        assertThat(LuceneArtifactSearch.INDEX_SCHEMA_VERSION)
                .as("the rendezvous now admits every artifact carrying urlPatterns, but the incremental "
                        + "write set is chosen by ArtifactContentFingerprint over ARTIFACTS — no artifact "
                        + "changed, so an unchanged client file is never revisited and its new link is "
                        + "never minted. Leaving the version at %s makes the widening permanently inert "
                        + "on every existing index", PRE_367_VERSION)
                .isNotEqualTo(PRE_367_VERSION);
    }

    @Test
    @DisplayName("a pre-367 index self-heals on an ordinary run, with no --force (FR-010)")
    void aPre367IndexSelfHealsWithoutForce() {
        IncrementalIndexingPlan plan = decideOrdinaryRun(PRE_367_VERSION);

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
