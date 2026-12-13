package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.runtime.coverage.TestCoverageView.ContainerCount;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageSummary;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.TopEntry;
import io.effective.retrieval.core.runtime.idutil.EnclosingClassIds;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 230 (US1) — the pure {@link CoverageSummaryBuilder} over the FULL pre-truncation set: exact
 * total/per-container counts + ordering (T004), deterministic topEntries ranking (T005), container-derivation
 * edge cases via the shared util (T006), empty sentinel (T007), determinism (T008). All assertions exact.
 */
class CoverageSummaryBuilderTest {

    private static CoverageEntry call(String targetId, String confidence) {
        return new CoverageEntry(targetId, "java.method", "n", TestCoverageView.EVIDENCE_CALL, confidence, false);
    }

    private static CoverageEntry naming(String targetId) {
        return new CoverageEntry(targetId, "java.class", "n", TestCoverageView.EVIDENCE_NAMING, "HEURISTIC",
                false);
    }

    // ----- T004: exact total + per-container counts + ordering, cap honesty -----

    @Test
    void totalAndPerContainerCountsExactWithCountDescContainerAscOrder() {
        // 3 containers: B(3), A(2), C(2). Order: B first (count 3), then A/C tie → container ASC (A,C).
        List<CoverageEntry> entries = List.of(
                call("java.method:com.acme.B#m1()", "EXACT"),
                call("java.method:com.acme.B#m2()", "EXACT"),
                call("java.method:com.acme.B#m3()", "EXACT"),
                call("java.method:com.acme.A#m1()", "EXACT"),
                call("java.method:com.acme.A#m2()", "EXACT"),
                call("java.method:com.acme.C#m1()", "EXACT"),
                call("java.method:com.acme.C#m2()", "EXACT"));

        CoverageSummary summary = CoverageSummaryBuilder.build(entries);

        assertThat(summary.total()).isEqualTo(7);
        assertThat(summary.byContainer()).containsExactly(
                new ContainerCount("com.acme.B", 3),
                new ContainerCount("com.acme.A", 2),
                new ContainerCount("com.acme.C", 2));
        assertThat(summary.distinctContainerCount()).isEqualTo(3);
        assertThat(summary.byContainerOmittedCount()).isZero();
    }

    @Test
    void byContainerCappedAtTenWithHonestDistinctAndOmittedIndicators() {
        // 12 distinct containers, each with one entry → byContainer caps at 10, omitted=2, distinct=12.
        List<CoverageEntry> entries = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            entries.add(call(String.format("java.method:com.acme.C%02d#m()", i), "EXACT"));
        }

        CoverageSummary summary = CoverageSummaryBuilder.build(entries);

        assertThat(summary.total()).isEqualTo(12);
        assertThat(summary.byContainer()).hasSize(10);
        assertThat(summary.distinctContainerCount()).isEqualTo(12);
        assertThat(summary.byContainerOmittedCount()).isEqualTo(2);
        // all-tie counts → container ASC: C00..C09 kept.
        assertThat(summary.byContainer()).extracting(ContainerCount::container)
                .containsExactly("com.acme.C00", "com.acme.C01", "com.acme.C02", "com.acme.C03", "com.acme.C04",
                        "com.acme.C05", "com.acme.C06", "com.acme.C07", "com.acme.C08", "com.acme.C09");
    }

    // ----- T005: topEntries deterministic ranking (subList of ENTRY_ORDER-sorted input), capped at 10 -----

    @Test
    void topEntriesAreSubListOfTheAlreadySortedInputCappedAtTen() {
        // The read model hands an ALREADY ENTRY_ORDER-sorted list; the builder must NOT re-sort. We feed a
        // crafted, already-sorted mixed-tier set (call EXACT, call INFERRED, call HEURISTIC, naming HEURISTIC)
        // and assert topEntries == the first min(10,size) in that exact order.
        List<CoverageEntry> sorted = List.of(
                call("java.method:com.acme.A#exact()", "EXACT"),
                call("java.method:com.acme.A#inferred()", "INFERRED"),
                call("java.method:com.acme.A#heuristic()", "HEURISTIC"),
                naming("java.class:com.acme.NamingFirst"),
                naming("java.class:com.acme.NamingSecond"));

        CoverageSummary summary = CoverageSummaryBuilder.build(sorted);

        assertThat(summary.topEntries()).containsExactly(
                new TopEntry("java.method:com.acme.A#exact()", "java.method", "call-evidence", "EXACT"),
                new TopEntry("java.method:com.acme.A#inferred()", "java.method", "call-evidence", "INFERRED"),
                new TopEntry("java.method:com.acme.A#heuristic()", "java.method", "call-evidence", "HEURISTIC"),
                new TopEntry("java.class:com.acme.NamingFirst", "java.class", "naming-only", "HEURISTIC"),
                new TopEntry("java.class:com.acme.NamingSecond", "java.class", "naming-only", "HEURISTIC"));
    }

    @Test
    void topEntriesCapAtTenPreservingInputOrder() {
        List<CoverageEntry> sorted = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            sorted.add(call(String.format("java.method:com.acme.A#m%02d()", i), "EXACT"));
        }

        CoverageSummary summary = CoverageSummaryBuilder.build(sorted);

        assertThat(summary.topEntries()).hasSize(10);
        assertThat(summary.topEntries()).extracting(TopEntry::targetId)
                .containsExactly("java.method:com.acme.A#m00()", "java.method:com.acme.A#m01()",
                        "java.method:com.acme.A#m02()", "java.method:com.acme.A#m03()",
                        "java.method:com.acme.A#m04()", "java.method:com.acme.A#m05()",
                        "java.method:com.acme.A#m06()", "java.method:com.acme.A#m07()",
                        "java.method:com.acme.A#m08()", "java.method:com.acme.A#m09()");
    }

    // ----- T006: container derivation edge cases via the SHARED util -----

    @Test
    void containerDerivationHandlesKindPrefixHashAndMissingDelimitersWithoutThrowing() {
        // kind prefix + '#' (production java.method id); covered_by test-method id; id without '#';
        // id without ':'. Builder must derive a stable container per entry and never throw.
        List<CoverageEntry> entries = List.of(
                call("java.method:com.acme.Foo#bar()", "EXACT"),                      // -> com.acme.Foo
                new CoverageEntry("test.junit.method:com.acme.FooTest#shouldBar", "test.junit.method", "n",
                        TestCoverageView.EVIDENCE_CALL, "EXACT", false),              // -> com.acme.FooTest
                call("java.class:com.acme.NoHash", "EXACT"),                          // -> com.acme.NoHash
                call("bareIdNoColonNoHash", "EXACT"));                                // -> bareIdNoColonNoHash

        CoverageSummary summary = CoverageSummaryBuilder.build(entries);

        assertThat(summary.byContainer()).extracting(ContainerCount::container)
                .containsExactlyInAnyOrder("com.acme.Foo", "com.acme.FooTest", "com.acme.NoHash",
                        "bareIdNoColonNoHash");
        // direct util assertions (O2): the shared parse is exact + total.
        assertThat(EnclosingClassIds.enclosingClassFqn("java.method:com.acme.Foo#bar()"))
                .isEqualTo("com.acme.Foo");
        assertThat(EnclosingClassIds.enclosingClassFqn("test.junit.method:com.acme.FooTest#shouldBar"))
                .isEqualTo("com.acme.FooTest");
        assertThat(EnclosingClassIds.enclosingClassFqn("java.class:com.acme.NoHash"))
                .isEqualTo("com.acme.NoHash");
        assertThat(EnclosingClassIds.enclosingClassFqn("bareIdNoColonNoHash")).isEqualTo("bareIdNoColonNoHash");
        assertThat(EnclosingClassIds.enclosingClassFqn(null)).isNull();
    }

    // ----- T007: empty/null sentinel -----

    @Test
    void emptyOrNullInputReturnsNullSentinelSoToolOmitsBlock() {
        assertThat(CoverageSummaryBuilder.build(List.of())).isNull();
        assertThat(CoverageSummaryBuilder.build(null)).isNull();
    }

    // ----- T008: determinism -----

    @Test
    void sameInputTwiceYieldsEqualSummary() {
        List<CoverageEntry> entries = List.of(
                call("java.method:com.acme.B#m1()", "EXACT"),
                call("java.method:com.acme.A#m1()", "INFERRED"),
                naming("java.class:com.acme.A"));

        CoverageSummary first = CoverageSummaryBuilder.build(entries);
        CoverageSummary second = CoverageSummaryBuilder.build(entries);

        assertThat(first).isEqualTo(second);
    }
}
