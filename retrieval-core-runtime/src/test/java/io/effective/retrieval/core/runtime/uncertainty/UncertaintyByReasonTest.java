package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 230 (I1 / T018a) — the count-bearing {@link UncertaintyBlock#byReason()} is computed over the FULL
 * uncertainty population (every heuristic-link reason + every unpinned-call reason), NOT the capped enumerated
 * lists. Asserts exact per-reason counts, count-DESC then reason-ASC order, and the INVARIANT
 * {@code sum(byReason.count) == full population total} — INCLUDING a TRUNCATED case where the enumerated
 * {@code heuristicLinks} list is capped below the true {@code heuristicLinkCount}.
 */
class UncertaintyByReasonTest {

    private final UncertaintyReadModel readModel = new UncertaintyReadModel();

    @Test
    void byReasonTalliesTheFullPopulationWithExactCountsAndOrder() {
        // Subject has outgoing HEURISTIC calls with two distinct resolution strategies (→ two reasons), counts
        // 3 (strategyA) and 1 (strategyB), plus one unpinned (declaring-class-fallback) call → its own reason.
        UncertaintyFixtures.Builder b = UncertaintyFixtures.builder()
                .add("java.method:S", UncertaintyFixtures.KIND_JAVA_METHOD, "S");
        for (int i = 0; i < 3; i++) {
            b.add("java.method:A" + i, UncertaintyFixtures.KIND_JAVA_METHOD, "A" + i)
                    .calls("java.method:S", "java.method:A" + i, Confidence.HEURISTIC,
                            UncertaintyFixtures.fields("resolutionStrategy", "strategyA"));
        }
        b.add("java.method:B0", UncertaintyFixtures.KIND_JAVA_METHOD, "B0")
                .calls("java.method:S", "java.method:B0", Confidence.HEURISTIC,
                        UncertaintyFixtures.fields("resolutionStrategy", "strategyB"));
        // one unpinned declaring-class-fallback callee (candidateCount > 1) — reason "member unpinned among ...".
        b.add("java.method:U", UncertaintyFixtures.KIND_JAVA_METHOD, "U")
                .fallbackCall("java.method:S", "java.method:U", Confidence.INFERRED, 3);
        GraphSnapshot snapshot = b.build();

        UncertaintyBlock block = readModel.compose(snapshot, snapshot.artifact("java.method:S").orElseThrow());

        // full population = 4 heuristic links + 1 unpinned call = 5; byReason sums to 5; byReasonTotal == 5.
        int sum = block.byReason().stream().mapToInt(UncertaintyBlock.ReasonCount::count).sum();
        assertThat(sum).isEqualTo(5);
        assertThat(block.byReasonTotal()).isEqualTo(5);
        assertThat(block.byReasonOmittedCount()).isEqualTo(0);
        assertThat(block.byReason()).containsExactly(
                new UncertaintyBlock.ReasonCount("calls/strategyA", 3),
                new UncertaintyBlock.ReasonCount("calls/strategyB", 1),
                new UncertaintyBlock.ReasonCount(
                        "member unpinned among 3 declaring-class candidates", 1));
    }

    @Test
    void byReasonSumsToFullCountEvenWhenEnumeratedListIsTruncated() {
        // 60 HEURISTIC calls, all the same strategy → one reason with count 60. The enumerated heuristicLinks
        // list caps at MAX_HEURISTIC_LINKS (50), so heuristicLinks.size() < heuristicLinkCount, PROVING the
        // breakdown is NOT derived from the capped list.
        UncertaintyFixtures.Builder b = UncertaintyFixtures.builder()
                .add("java.method:S", UncertaintyFixtures.KIND_JAVA_METHOD, "S");
        for (int i = 0; i < 60; i++) {
            b.add("java.method:T" + i, UncertaintyFixtures.KIND_JAVA_METHOD, "T" + i)
                    .calls("java.method:S", "java.method:T" + i, Confidence.HEURISTIC,
                            UncertaintyFixtures.fields("resolutionStrategy", "fallback"));
        }
        GraphSnapshot snapshot = b.build();

        UncertaintyBlock block = readModel.compose(snapshot, snapshot.artifact("java.method:S").orElseThrow());

        // enumerated list is truncated below the true count.
        assertThat(block.heuristicLinkCount()).isEqualTo(60);
        assertThat(block.heuristicLinks().size()).isLessThan(block.heuristicLinkCount());
        // byReason still reflects the FULL population: one reason, count 60.
        assertThat(block.byReason()).containsExactly(
                new UncertaintyBlock.ReasonCount("calls/fallback", 60));
        int sum = block.byReason().stream().mapToInt(UncertaintyBlock.ReasonCount::count).sum();
        assertThat(sum).isEqualTo(60);
    }

    @Test
    void byReasonTotalEqualsSumWhenUnderTheCap() {
        // Two distinct reasons (< 20): byReasonTotal == sum(byReason.count) and nothing is omitted.
        UncertaintyFixtures.Builder b = UncertaintyFixtures.builder()
                .add("java.method:S", UncertaintyFixtures.KIND_JAVA_METHOD, "S");
        b.add("java.method:A0", UncertaintyFixtures.KIND_JAVA_METHOD, "A0")
                .calls("java.method:S", "java.method:A0", Confidence.HEURISTIC,
                        UncertaintyFixtures.fields("resolutionStrategy", "strategyA"));
        b.add("java.method:B0", UncertaintyFixtures.KIND_JAVA_METHOD, "B0")
                .calls("java.method:S", "java.method:B0", Confidence.HEURISTIC,
                        UncertaintyFixtures.fields("resolutionStrategy", "strategyB"));
        GraphSnapshot snapshot = b.build();

        UncertaintyBlock block = readModel.compose(snapshot, snapshot.artifact("java.method:S").orElseThrow());

        int sum = block.byReason().stream().mapToInt(UncertaintyBlock.ReasonCount::count).sum();
        assertThat(block.byReason()).hasSize(2);
        assertThat(block.byReasonTotal()).isEqualTo(2);
        assertThat(sum).isEqualTo(2);
        assertThat(block.byReasonOmittedCount()).isEqualTo(0);
    }

    @Test
    void byReasonTotalExceedsCappedSumWhenOver20DistinctReasonsExist() {
        // The unpinned-call reason embeds the per-call candidateCount, so 21 fallback callees with DISTINCT
        // candidate counts (2..22) produce 21 DISTINCT reason strings. byReason caps at 20 (MAX_BY_REASON_CAP),
        // so sum(byReason.count) == 20 UNDER-reports the true population of 21 — proving count MUST be sourced
        // from byReasonTotal (the true population), not the capped sum. byReasonOmittedCount reports the 1
        // dropped distinct reason.
        UncertaintyFixtures.Builder b = UncertaintyFixtures.builder()
                .add("java.method:S", UncertaintyFixtures.KIND_JAVA_METHOD, "S");
        for (int candidateCount = 2; candidateCount <= 22; candidateCount++) {
            String callee = "java.method:U" + candidateCount;
            b.add(callee, UncertaintyFixtures.KIND_JAVA_METHOD, "U" + candidateCount)
                    .fallbackCall("java.method:S", callee, Confidence.INFERRED, candidateCount);
        }
        GraphSnapshot snapshot = b.build();

        UncertaintyBlock block = readModel.compose(snapshot, snapshot.artifact("java.method:S").orElseThrow());

        // 21 distinct reasons, each count 1 → byReason caps at 20, sum 20; true population 21.
        assertThat(block.byReason()).hasSize(UncertaintyBlock.MAX_BY_REASON_CAP);
        int cappedSum = block.byReason().stream().mapToInt(UncertaintyBlock.ReasonCount::count).sum();
        assertThat(cappedSum).isEqualTo(20);
        assertThat(block.byReasonTotal()).isEqualTo(21);
        assertThat(block.byReasonOmittedCount()).isEqualTo(1);
        // Honesty invariant: the true total strictly exceeds the capped sum.
        assertThat(block.byReasonTotal()).isGreaterThan(cappedSum);
    }

    @Test
    void cleanSubjectHasEmptyByReason() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add("java.method:S", UncertaintyFixtures.KIND_JAVA_METHOD, "S")
                .build();

        UncertaintyBlock block = readModel.compose(snapshot, snapshot.artifact("java.method:S").orElseThrow());

        assertThat(block.clean()).isTrue();
        assertThat(block.byReason()).isEmpty();
    }
}
