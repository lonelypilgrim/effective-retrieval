package io.effective.retrieval.tests.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 093 (FR-007 / TQ-006): the test-source harness rank-feature emitter produces one
 * deterministic per-row record from {@link RankedResult} lists — exactly the fields the production
 * {@code rankExplanation} exposes, for offline ranking logs/diffs. Pins the exact emitted bytes
 * (tier/exactIdMatch/confidence/normalized score/matchedFields) and determinism.
 */
class RankFeatureEmitterTest {

    @Test
    void emitsExactPerRowFeatureRecordsForEachTier() {
        RankedResult exact = new RankedResult("java.class:A", "java.class:A", "A", "com.A",
                MatchPhase.EXACT, 1, 1.0, List.of("id"), "src/A.java", true, "exact",
                Confidence.EXACT, List.of("a"));
        RankedResult bm25 = new RankedResult("java.class:B", "java.class:B", "B", "com.B",
                MatchPhase.BM25, 2, 0.5, List.of("name", "summary"), "src/B.java", true, "bm25",
                Confidence.HEURISTIC, List.of("b"));

        List<String> rows = RankFeatureEmitter.emit("order", List.of(exact, bm25));

        assertThat(rows).containsExactly(
                "order\tjava.class:A\t1\tEXACT\ttrue\tEXACT\t1.000000\tid",
                "order\tjava.class:B\t2\tBM25\tfalse\tHEURISTIC\t0.500000\tname,summary");
    }

    @Test
    void exactIdMatchIsTrueOnlyForExactTier() {
        for (MatchPhase phase : MatchPhase.values()) {
            RankedResult r = new RankedResult("id:x", "id:x", "x", "", phase, 1, 0.4,
                    List.of("name"), "src/x.java", true, "e", Confidence.INFERRED, List.of());
            String row = RankFeatureEmitter.emit("q", List.of(r)).get(0);
            boolean expectExact = phase == MatchPhase.EXACT;
            assertThat(row.split("\t")[4])
                    .as("exactIdMatch for %s", phase)
                    .isEqualTo(Boolean.toString(expectExact));
        }
    }

    @Test
    void isDeterministicForEqualInput() {
        RankedResult r = new RankedResult("id:x", "id:x", "x", "", MatchPhase.PROBE, 1, 0.333333,
                List.of("name"), "src/x.java", true, "e", Confidence.INFERRED, List.of("t"));
        assertThat(RankFeatureEmitter.emit("q", List.of(r)))
                .isEqualTo(RankFeatureEmitter.emit("q", List.of(r)));
    }

    @Test
    void emptyResultsEmitNoRows() {
        assertThat(RankFeatureEmitter.emit("q", List.of())).isEmpty();
    }
}
