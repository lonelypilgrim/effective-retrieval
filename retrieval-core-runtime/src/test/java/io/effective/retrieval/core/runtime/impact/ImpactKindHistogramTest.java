package io.effective.retrieval.core.runtime.impact;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.KindCount;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 229 (T004) — exact-entry, exact-order coverage for {@link ImpactKindHistogram#build}:
 * count DESC then kind ASC, sum invariant, equal-count kind-ASC tiebreak, and null on empty input.
 */
class ImpactKindHistogramTest {

    private static ImpactHop hop(String kind) {
        return new ImpactHop("id:" + kind + ":" + System.nanoTime(), kind, kind, 1, "calls", null);
    }

    @Test
    void buildsExactOrderedHistogramCountDescThenKindAsc() {
        List<ImpactHop> impacted = List.of(
                hop("config.property"), hop("config.property"), hop("config.property"),
                hop("java.method"), hop("java.method"),
                hop("db.table"));

        List<KindCount> histogram = ImpactKindHistogram.build(impacted);

        assertThat(histogram).containsExactly(
                new KindCount("config.property", 3),
                new KindCount("java.method", 2),
                new KindCount("db.table", 1));
    }

    @Test
    void sumOfCountsEqualsInputSize() {
        List<ImpactHop> impacted = List.of(
                hop("java.class"), hop("java.method"), hop("java.method"),
                hop("config.property"), hop("spring.bean"));

        List<KindCount> histogram = ImpactKindHistogram.build(impacted);

        int sum = histogram.stream().mapToInt(KindCount::count).sum();
        assertThat(sum).isEqualTo(impacted.size());
    }

    @Test
    void equalCountKindsBreakTiesByKindAscending() {
        // Three kinds each with count 2 — must emit alpha (a) < beta (b) < gamma (g), not HashMap order.
        List<ImpactHop> impacted = List.of(
                hop("gamma.kind"), hop("gamma.kind"),
                hop("alpha.kind"), hop("alpha.kind"),
                hop("beta.kind"), hop("beta.kind"));

        List<KindCount> histogram = ImpactKindHistogram.build(impacted);

        assertThat(histogram).containsExactly(
                new KindCount("alpha.kind", 2),
                new KindCount("beta.kind", 2),
                new KindCount("gamma.kind", 2));
    }

    @Test
    void singleKindYieldsOneEntryWhoseCountIsTheSetSize() {
        List<ImpactHop> impacted = List.of(hop("java.method"), hop("java.method"), hop("java.method"));

        assertThat(ImpactKindHistogram.build(impacted))
                .containsExactly(new KindCount("java.method", 3));
    }

    @Test
    void blankKindCoalescesToUnknownInsteadOfThrowing() {
        // Defensive: a hop whose kind canonicalizes to "" (unenriched) must bucket as "unknown" rather
        // than detonating via KindCount's non-blank validation. ImpactHop turns a null kind into "".
        List<ImpactHop> impacted = List.of(
                new ImpactHop("id:blank", null, "n", 1, "calls", null),
                hop("java.method"));

        assertThat(ImpactKindHistogram.build(impacted)).containsExactly(
                new KindCount("java.method", 1),
                new KindCount("unknown", 1));
    }

    @Test
    void buildReturnsNullOnNullInput() {
        assertThat(ImpactKindHistogram.build(null)).isNull();
    }

    @Test
    void buildReturnsNullOnEmptyInput() {
        assertThat(ImpactKindHistogram.build(List.of())).isNull();
    }
}
