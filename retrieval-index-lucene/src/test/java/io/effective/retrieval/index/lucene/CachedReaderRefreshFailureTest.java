package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

/**
 * Feature 196 (T010) — FR-017 refresh-failure non-poisoning (plan Q3): on a revalidation
 * {@code IOException} the stale state is DISCARDED (refCount==0, never retained unverified), the
 * call either serves correct bytes via the ONE per-call-open fallback or throws today's exact
 * {@code IllegalStateException}, and the NEXT call recovers with no manual reset.
 */
class CachedReaderRefreshFailureTest {

    private static List<Artifact> corpus() {
        return List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"));
    }

    @Test
    void revalidationFailureFallsBackToOnePerCallOpenAndRecaches() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        FailureInjectingDirectory failing = new FailureInjectingDirectory(new ByteBuffersDirectory());
        search.replaceDirectoryForTest(failing);
        search.index(corpus(), "gen-a");
        List<RankedResult> expected = search.searchCandidates("OrderService", null, null, DEFAULT_CONTROLS);
        DirectoryReader before = search.peekCachedReader();
        assertThat(before).isNotNull();

        // Fail ONLY the revalidation read (one segments open); the fallback open succeeds.
        failing.failNextSegmentsOpens = 1;
        List<RankedResult> served = search.searchCandidates("OrderService", null, null, DEFAULT_CONTROLS);

        // FR-017(ii): the unverifiable reader was discarded, the call served CORRECT bytes via the
        // per-call-open fallback, and the fresh reader was cached (FR-017 recovery mechanics).
        assertThat(served).containsExactlyElementsOf(expected);
        assertThat(before.getRefCount()).isZero();
        assertThat(search.peekCachedReader()).isNotNull().isNotSameAs(before);
        assertThat(failing.failNextSegmentsOpens).isZero();
    }

    @Test
    void revalidationAndFallbackFailureThrowsTodaysContractThenRecoversWithNoManualReset() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        FailureInjectingDirectory failing = new FailureInjectingDirectory(new ByteBuffersDirectory());
        search.replaceDirectoryForTest(failing);
        search.index(corpus(), "gen-a");
        List<RankedResult> expected = search.searchCandidates("OrderService", null, null, DEFAULT_CONTROLS);
        DirectoryReader before = search.peekCachedReader();

        failing.failAllSegmentsOpens = true;
        assertThatThrownBy(() -> search.searchCandidates("OrderService", null, null, DEFAULT_CONTROLS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Unable to search Lucene artifact index");
        // The stale reader is discarded, never served-as-current, and the cache is NOT poisoned.
        assertThat(before.getRefCount()).isZero();
        assertThat(search.peekCachedReader()).isNull();

        // Un-fail: the very NEXT call serves exact correct-generation results, cache re-established.
        failing.failAllSegmentsOpens = false;
        List<RankedResult> recovered = search.searchCandidates("OrderService", null, null, DEFAULT_CONTROLS);
        assertThat(recovered).containsExactlyElementsOf(expected);
        assertThat(search.currentGenerationId()).contains("gen-a");
        assertThat(search.peekCachedReader()).isNotNull();
    }

    @Test
    void getByIdRefreshFailureKeepsItsOwnExceptionContract() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        FailureInjectingDirectory failing = new FailureInjectingDirectory(new ByteBuffersDirectory());
        search.replaceDirectoryForTest(failing);
        search.index(corpus(), "gen-a");
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();

        failing.failAllSegmentsOpens = true;
        assertThatThrownBy(() -> search.getById("java.class:com.example.OrderService"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Unable to read Lucene artifact by ID");

        failing.failAllSegmentsOpens = false;
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
    }
}
