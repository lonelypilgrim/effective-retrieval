package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.RankedResult;
import java.nio.file.Path;
import java.util.List;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 196 (T007) — FR-002 trigger (a) same-directory commits ({@code index}/{@code deleteById}/
 * {@code applyIncremental}, each separately), reader-instance stability on no-change reads,
 * byte-identity vs a freshly-opened reader, the generation-blank conflation edge, FR-005
 * empty/missing-index guard parity, and the plan-critique I-2 reader-free
 * {@code currentGenerationId()} contract (raced-empty ⇒ {@code Optional.empty()}, IOException ⇒
 * today's {@code IllegalStateException}).
 */
class CachedReaderInvalidationTest {

    private static List<Artifact> corpusA() {
        return List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"),
                artifact("java.class:com.example.RefundService", "java.class", "payments", "RefundService",
                        "com.example.RefundService", "RefundService refund payments",
                        "src/main/java/com/example/RefundService.java"));
    }

    private static List<Artifact> corpusB() {
        return List.of(
                artifact("java.class:com.example.InvoiceService", "java.class", "billing", "InvoiceService",
                        "com.example.InvoiceService", "InvoiceService invoices billing",
                        "src/main/java/com/example/InvoiceService.java"));
    }

    @Test
    void indexCommitTriggerServesNewGenerationOnTheVeryNextRead() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpusA(), "gen-1");
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        DirectoryReader before = search.peekCachedReader();
        assertThat(before).isNotNull();

        search.index(corpusB(), "gen-2"); // trigger (a): CREATE commit on the SAME directory

        assertThat(search.getById("java.class:com.example.InvoiceService")).isPresent();
        assertThat(search.getById("java.class:com.example.OrderService")).isEmpty();
        assertThat(search.currentGenerationId()).contains("gen-2");
        assertThat(before.getRefCount()).isZero();
        assertThat(search.peekCachedReader()).isNotSameAs(before);
    }

    @Test
    void deleteByIdTriggerVisibleOnTheVeryNextRead() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpusA(), "gen-1");
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        DirectoryReader before = search.peekCachedReader();

        search.deleteById("java.class:com.example.OrderService"); // trigger (a)

        assertThat(search.getById("java.class:com.example.OrderService")).isEmpty();
        assertThat(search.getById("java.class:com.example.RefundService")).isPresent();
        assertThat(search.currentGenerationId()).contains("gen-1");
        assertThat(before.getRefCount()).isZero();
    }

    @Test
    void applyIncrementalTriggerVisibleOnTheVeryNextRead(@TempDir Path workspace) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpusA(), "gen-1");
        assertThat(search.getById("java.class:com.example.OrderService")).isPresent();
        DirectoryReader before = search.peekCachedReader();

        Artifact added = artifact("java.class:com.example.ShippingService", "java.class", "logistics",
                "ShippingService", "com.example.ShippingService", "ShippingService shipping",
                "src/main/java/com/example/ShippingService.java");
        search.applyIncremental(workspace, List.of("java.class:com.example.OrderService"),
                List.of(added), "gen-2"); // trigger (a)+(b): commit + replaceDirectory repoint

        assertThat(search.getById("java.class:com.example.OrderService")).isEmpty();
        assertThat(search.getById("java.class:com.example.ShippingService")).isPresent();
        assertThat(search.currentGenerationId()).contains("gen-2");
        assertThat(before.getRefCount()).isZero();
    }

    @Test
    void noChangeRepeatedReadsKeepTheSameReaderInstanceAndExactBytes() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpusA(), "gen-1");
        List<RankedResult> first = search.searchCandidates("OrderService listAll", null, null, DEFAULT_CONTROLS);
        DirectoryReader reader = search.peekCachedReader();
        assertThat(reader).isNotNull();

        List<RankedResult> second = search.searchCandidates("OrderService listAll", null, null, DEFAULT_CONTROLS);
        List<RankedResult> third = search.searchCandidates("OrderService listAll", null, null, DEFAULT_CONTROLS);

        // openIfChanged-null analog: identical commit id keeps the SAME reader instance.
        assertThat(search.peekCachedReader()).isSameAs(reader);
        assertThat(reader.getRefCount()).isEqualTo(1);
        assertThat(second).containsExactlyElementsOf(first);
        assertThat(third).containsExactlyElementsOf(first);
        // Byte-identity vs a FRESHLY-OPENED reader (the pre-change per-call-open algorithm).
        List<RankedResult> freshOpen = new MultiTokenParityOracle().searchCandidates(
                search.currentDirectory(), "OrderService listAll", null, null, DEFAULT_CONTROLS);
        assertThat(first).containsExactlyElementsOf(freshOpen);
    }

    @Test
    void generationBlankEdgeIsNotConflatedWithSameGenerationAcrossASwap() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(corpusA(), null); // blank commit generation
        assertThat(search.currentGenerationId()).isEmpty();
        assertThat(search.searchCandidates("OrderService", null, null, DEFAULT_CONTROLS))
                .anyMatch(r -> r.artifactId().equals("java.class:com.example.OrderService"));

        search.index(corpusB(), null); // ANOTHER no-generation commit — still must invalidate

        // The cache key is the UNIQUE commit id, so "no generation" is never conflated with
        // "same generation": the very next read serves the new corpus.
        assertThat(search.searchCandidates("InvoiceService", null, null, DEFAULT_CONTROLS))
                .anyMatch(r -> r.artifactId().equals("java.class:com.example.InvoiceService"));
        // What invalidation means is that the OLD corpus's artifact is gone -- not that the query
        // returns nothing. Under identifier-aware tokenization "OrderService" and "InvoiceService"
        // share the token `service`, so an isEmpty() assertion here was measuring the analyzer
        // rather than the cache. Asserting the old id's ABSENCE is the invariant this test is about
        // and holds under either tokenization.
        assertThat(search.searchCandidates("OrderService", null, null, DEFAULT_CONTROLS))
                .noneMatch(r -> r.artifactId().equals("java.class:com.example.OrderService"));
        assertThat(search.currentGenerationId()).isEmpty();
    }

    @Test
    void emptyAndMissingIndexGuardParity() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        assertThat(search.searchCandidates("OrderService", null, null, DEFAULT_CONTROLS)).isEmpty();
        assertThat(search.getById("java.class:com.example.OrderService")).isEmpty();
        assertThat(search.findByLegacyId("db.table:orders", 5)).isEmpty();
        assertThat(search.currentGenerationId()).isEmpty();
        assertThat(search.documentCount()).isZero();
        // FR-005: the cache never attempts an open where today's code would not.
        assertThat(search.peekCachedReader()).isNull();
    }

    @Test
    void currentGenerationIdRacedEmptyDirectoryReturnsEmptyNotAThrow() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        FailureInjectingDirectory failing = new FailureInjectingDirectory(new ByteBuffersDirectory());
        search.replaceDirectoryForTest(failing);
        search.index(corpusA(), "gen-1");
        assertThat(search.currentGenerationId()).contains("gen-1");

        // The raced-empty window: hasIndex() sees segments_N via listAll, the commit read finds the
        // index gone (IndexNotFoundException) — plan-critique I-2(a): Optional.empty, NOT a throw.
        failing.racedEmptySegmentsOpens = true;
        assertThat(search.currentGenerationId()).isEmpty();

        failing.racedEmptySegmentsOpens = false;
        assertThat(search.currentGenerationId()).contains("gen-1");
    }

    @Test
    void currentGenerationIdIoExceptionKeepsTodaysIllegalStateContract() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        FailureInjectingDirectory failing = new FailureInjectingDirectory(new ByteBuffersDirectory());
        search.replaceDirectoryForTest(failing);
        search.index(corpusA(), "gen-1");

        failing.failAllSegmentsOpens = true;
        assertThatThrownBy(search::currentGenerationId)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Unable to read Lucene artifact index generation");
    }
}
