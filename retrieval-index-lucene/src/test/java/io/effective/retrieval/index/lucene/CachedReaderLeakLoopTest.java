package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.List;
import org.apache.lucene.index.DirectoryReader;
import org.junit.jupiter.api.Test;

/**
 * Feature 196 (T011-pre, SC-004) — the leak loop: 60 reindex+search cycles mixing same-directory
 * {@code index()} commits with {@code replaceDirectory}-style swaps; every superseded reader is
 * captured via the D10 peek seam and asserted closed exactly once (refCount==0), at most one
 * cached reader is live at any checkpoint, and every cycle's results are byte-identical to a
 * fresh-open control (the frozen pre-change oracle).
 */
class CachedReaderLeakLoopTest {

    private static final int CYCLES = 60;

    private static List<Artifact> corpus(int cycle) {
        return List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java"),
                artifact("java.class:com.example.Cycle" + cycle, "java.class", "cycles", "Cycle" + cycle,
                        "com.example.Cycle" + cycle, "Cycle" + cycle + " marker",
                        "src/main/java/com/example/Cycle" + cycle + ".java"));
    }

    @Test
    void sixtyReindexSearchCyclesLeakNothingAndStayByteIdentical() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        MultiTokenParityOracle freshOpenControl = new MultiTokenParityOracle();
        List<DirectoryReader> superseded = new ArrayList<>();
        search.index(corpus(0), "gen-0");

        for (int cycle = 1; cycle <= CYCLES; cycle++) {
            // Warm a read so a cached reader exists, then capture it before the mutation.
            assertThat(search.getById("java.class:com.example.Cycle" + (cycle - 1))).isPresent();
            DirectoryReader before = search.peekCachedReader();
            assertThat(before).isNotNull();

            if (cycle % 5 == 0) {
                // load()-equivalent directory swap: a separately-built index replaces the field.
                LuceneArtifactSearch builder = new LuceneArtifactSearch();
                builder.index(corpus(cycle), "gen-" + cycle);
                search.replaceDirectoryForTest(builder.currentDirectory());
            } else {
                // Same-directory CREATE commit.
                search.index(corpus(cycle), "gen-" + cycle);
            }
            superseded.add(before);

            // The very next reads serve the new cycle's generation (SC-005 staleness guard).
            assertThat(search.currentGenerationId()).contains("gen-" + cycle);
            assertThat(search.getById("java.class:com.example.Cycle" + cycle)).isPresent();
            assertThat(search.getById("java.class:com.example.Cycle" + (cycle - 1))).isEmpty();

            // Byte-identity vs a freshly-opened reader over the same directory.
            List<RankedResult> served = search.searchCandidates("OrderService listAll", null, null,
                    DEFAULT_CONTROLS);
            List<RankedResult> fresh = freshOpenControl.searchCandidates(search.currentDirectory(),
                    "OrderService listAll", null, null, DEFAULT_CONTROLS);
            assertThat(served).as("cycle %d byte-identity", cycle).containsExactlyElementsOf(fresh);

            // Every superseded reader closed exactly once; exactly one live cached reader.
            for (DirectoryReader old : superseded) {
                assertThat(old.getRefCount()).isZero();
            }
            DirectoryReader live = search.peekCachedReader();
            assertThat(live).isNotNull();
            assertThat(live.getRefCount()).isEqualTo(1);
            assertThat(superseded).doesNotContain(live);
        }

        assertThat(superseded).hasSize(CYCLES);
        assertThat(search.currentGenerationId()).contains("gen-" + CYCLES);
    }
}
