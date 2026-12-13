package io.effective.retrieval.core.runtime.index.receipts;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 533 (T016, D7, FR-012, FR-019). */
class SkipReceiptCollectorTest {

    @TempDir
    Path root;

    private static Diagnostic diagnostic(String code, String sourceLocation, Map<String, Object> details) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "m", List.of(), sourceLocation, List.of(), "a", "g", "p",
                details);
    }

    private static Map<String, Object> path(String path) {
        Map<String, Object> details = new HashMap<>();
        details.put("path", path);
        return details;
    }

    @Test
    void duplicatesMergeOnPluginPathAndCodeKeepingTheFirstDetails() {
        SkipReceiptCollector collector = new SkipReceiptCollector(root);
        collector.offer("a", diagnostic("a.parse_failure", "src/X.java", Map.of("n", 1)));
        collector.offer("a", diagnostic("a.parse_failure", "src/X.java", Map.of("n", 2)));
        collector.offer("b", diagnostic("a.parse_failure", "src/X.java", Map.of("n", 3)));
        collector.offer("a", diagnostic("a.read_failure", "src/X.java", Map.of("n", 4)));

        assertThat(collector.receipts()).containsExactly(
                new SkipReceipt("a", "src/X.java", "a.parse_failure", SkipCategory.PARSE_FAILED, Map.of("n", 1)),
                new SkipReceipt("a", "src/X.java", "a.read_failure", SkipCategory.UNREADABLE, Map.of("n", 4)),
                new SkipReceipt("b", "src/X.java", "a.parse_failure", SkipCategory.PARSE_FAILED, Map.of("n", 3)));
    }

    /**
     * Feature 533 (final review fold): a link pass's pathless counts are part of the total and its own share; a
     * discarded pass loses its counts and keeps its path receipts, which the re-run re-emits anyway.
     */
    @Test
    void aLinkPassCountsApartAndADiscardedPassCountsNothing() {
        SkipReceiptCollector collector = new SkipReceiptCollector(root);
        collector.offer("a", diagnostic("a.parse_failure", null, Map.of()));
        SkipReceiptCollector.LinkPass kept = collector.linkPass("a");
        kept.accept(diagnostic("a.read_failure", null, Map.of()));
        SkipReceiptCollector.LinkPass abandoned = collector.linkPass("a");
        abandoned.accept(diagnostic("a.read_failure", null, Map.of()));
        abandoned.accept(diagnostic("a.parse_failure", "src/Y.java", Map.of()));
        abandoned.discard();

        assertThat(collector.unattributedByPlugin()).isEqualTo(Map.of("a",
                Map.of(SkipCategory.PARSE_FAILED, 1L, SkipCategory.UNREADABLE, 1L)));
        assertThat(collector.linkUnattributedByPlugin()).isEqualTo(Map.of("a", Map.of(SkipCategory.UNREADABLE, 1L)));
        assertThat(collector.unattributed()).containsEntry(SkipCategory.UNREADABLE, 1L)
                .containsEntry(SkipCategory.PARSE_FAILED, 1L);
        assertThat(collector.receipts()).extracting(SkipReceipt::path).containsExactly("src/Y.java");
    }

    @Test
    void nonSkipsAreIgnored() {
        SkipReceiptCollector collector = new SkipReceiptCollector(root);
        collector.offer("a", diagnostic("a.warning", "src/X.java", Map.of()));
        collector.offer("a", diagnostic("java.parse.file-too-large.summary", null, Map.of()));
        assertThat(collector.receipts()).isEmpty();
        assertThat(collector.unattributed().values()).containsOnly(0L);
    }

    @Test
    void anAbsolutePathUnderTheRootIsRelativised() {
        SkipReceiptCollector collector = new SkipReceiptCollector(root);
        collector.offer("a", diagnostic("a.file_too_large", root.resolve("src/Big.java").toString(), Map.of()));
        assertThat(collector.receipts()).extracting(SkipReceipt::path).containsExactly("src/Big.java");
    }

    @Test
    void anAbsolutePathOutsideTheRootAndAnEscapingRelativePathAreUnattributed() {
        SkipReceiptCollector collector = new SkipReceiptCollector(root);
        collector.offer("a", diagnostic("a.file_too_large", root.getParent().resolve("elsewhere/X.java").toString(),
                Map.of()));
        collector.offer("a", diagnostic("a.file_too_large", "../escape/X.java", Map.of()));
        collector.offer("a", diagnostic("a.file_too_large", ".", Map.of()));
        assertThat(collector.receipts()).isEmpty();
        assertThat(collector.unattributed()).containsEntry(SkipCategory.TOO_LARGE, 3L);
    }

    @Test
    void aMissingOrBlankPathIsUnattributedPerEmission() {
        SkipReceiptCollector collector = new SkipReceiptCollector(root);
        collector.offer("a", diagnostic("liquibase.parse_failure", null, Map.of()));
        collector.offer("a", diagnostic("liquibase.parse_failure", "  ", Map.of()));
        collector.offer("a", diagnostic("x.anything", null, Map.of("skipReason", "nonsense")));
        assertThat(collector.unattributed()).containsExactlyInAnyOrderEntriesOf(Map.of(SkipCategory.TOO_LARGE, 0L,
                SkipCategory.PARSE_FAILED, 2L, SkipCategory.UNREADABLE, 0L, SkipCategory.OTHER, 1L));
    }

    @Test
    void detailsPathBeatsSourceLocationAndSeparatorsAndDotSegmentsNormalise() {
        SkipReceiptCollector collector = new SkipReceiptCollector(root);
        collector.offer("a", diagnostic("a.parse_failure", "src/Wrong.java", path("src\\win\\Right.java")));
        collector.offer("a", diagnostic("a.read_failure", "./src/./a/../Dot.java", Map.of()));
        collector.offer("a", diagnostic("a.parse_error", "src/Fallback.java", Map.of("path", 42)));
        assertThat(collector.receipts()).extracting(SkipReceipt::path)
                .containsExactly("src/Dot.java", "src/Fallback.java", "src/win/Right.java");
    }

    @Test
    void theObserverIsBoundToItsPlugin() {
        SkipReceiptCollector collector = new SkipReceiptCollector(root);
        collector.observerFor("jpa").accept(diagnostic("jpa.parse_failed", "m/E.java", Map.of()));
        assertThat(collector.receipts()).extracting(SkipReceipt::pluginId).containsExactly("jpa");
    }

    @Test
    void concurrentEmissionFromEightThreadsHasExactTotals() throws Exception {
        SkipReceiptCollector collector = new SkipReceiptCollector(root);
        int threads = 8;
        int files = 200;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> done = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                done.add(pool.submit(() -> {
                    start.await();
                    for (int f = 0; f < files; f++) {
                        // Every thread emits the same 200 receipts (they must merge to 200) and one pathless skip
                        // each per file (they must all count: 8 x 200).
                        collector.offer("p", diagnostic("p.parse_failure", "src/F" + f + ".java", Map.of()));
                        collector.offer("p", diagnostic("p.read_failure", null, Map.of()));
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : done) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(collector.receipts()).hasSize(files);
        assertThat(collector.unattributed()).containsEntry(SkipCategory.UNREADABLE, (long) threads * files);
    }
}
