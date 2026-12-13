package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 113 — TQ-001: read-model derivation, evidence/confidence rules, ordering, determinism. */
class TestCoverageReadModelTest {

    private final TestCoverageReadModel model = new TestCoverageReadModel();

    // --- ids ---
    private static final String TEST = "test.junit.method:com.example.GreeterServiceTest#shouldGreet";
    private static final String TEST2 = "test.junit.method:com.example.GreeterServiceTest#shouldFarewell";
    private static final String IMPL_GREET = "java.method:com.example.GreeterServiceImpl#greet()";
    private static final String IMPL_BYE = "java.method:com.example.GreeterServiceImpl#bye()";
    private static final String IMPL_CLASS = "java.class:com.example.GreeterServiceImpl";
    private static final String IFACE = "java.interface:com.example.GreeterService";
    private static final String IFACE_METHOD = "java.method:com.example.GreeterService#greet()";

    private static CoverageFixtures.Builder base() {
        return CoverageFixtures.builder()
                .add(TEST, "test.junit.method", "shouldGreet")
                .add(TEST2, "test.junit.method", "shouldFarewell")
                .add(IMPL_GREET, "java.method", "greet")
                .add(IMPL_BYE, "java.method", "bye")
                .add(IMPL_CLASS, "java.class", "GreeterServiceImpl")
                .add(IFACE, "java.interface", "GreeterService")
                .add(IFACE_METHOD, "java.method", "greet")
                .declares(IMPL_CLASS, IMPL_GREET)
                .declares(IMPL_CLASS, IMPL_BYE)
                .declares(IFACE, IFACE_METHOD);
    }

    @Test
    void callEvidenceMethodCoverageCarriesLinkConfidence() {
        GraphSnapshot snap = base().calls(TEST, IMPL_GREET, Confidence.INFERRED).buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERS);
        assertThat(view.entries()).hasSize(1);
        CoverageEntry entry = view.entries().get(0);
        assertThat(entry.targetId()).isEqualTo(IMPL_GREET);
        assertThat(entry.targetKind()).isEqualTo("java.method");
        assertThat(entry.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(entry.confidence()).isEqualTo("INFERRED");
        assertThat(entry.interfaceCoverage()).isFalse();
        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
        assertThat(view.notes().namingOnlyCount()).isZero();
    }

    @Test
    void exactCallEvidenceCarriesExactConfidence() {
        GraphSnapshot snap = base().calls(TEST, IMPL_GREET, Confidence.EXACT).buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).singleElement()
                .extracting(CoverageEntry::confidence).isEqualTo("EXACT");
    }

    @Test
    void singleImplInterfaceCoverageReadsTheRedirectedImplEdge() {
        // 064 already redirects the call edge to the IMPL method (declaring type java.class) — not interface.
        GraphSnapshot snap = base().calls(TEST, IMPL_GREET, Confidence.INFERRED).buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        CoverageEntry entry = view.entries().get(0);
        assertThat(entry.targetId()).isEqualTo(IMPL_GREET);
        assertThat(entry.interfaceCoverage()).isFalse();
        assertThat(view.notes().interfaceAmbiguityCount()).isZero();
    }

    @Test
    void unredirectedInterfaceCallIsFlaggedAmbiguousNotFannedOut() {
        // Multi/zero implementor: the call edge target REMAINS the interface method (declaring type interface).
        GraphSnapshot snap = base().calls(TEST, IFACE_METHOD, Confidence.INFERRED).buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).hasSize(1);
        CoverageEntry entry = view.entries().get(0);
        assertThat(entry.targetId()).isEqualTo(IFACE_METHOD);
        assertThat(entry.interfaceCoverage()).isTrue();
        assertThat(view.notes().interfaceAmbiguityCount()).isEqualTo(1);
        // honesty: NOT fanned out to the impl
        assertThat(view.entries()).extracting(CoverageEntry::targetId).doesNotContain(IMPL_GREET);
    }

    @Test
    void namingOnlyClassCoverageIsHeuristicAndNotFabricatedAsMethodOrExact() {
        // FooTest -> Foo class link, NO calls edge.
        GraphSnapshot snap = base().tests(TEST, IMPL_CLASS, Confidence.HEURISTIC).buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).hasSize(1);
        CoverageEntry entry = view.entries().get(0);
        assertThat(entry.targetId()).isEqualTo(IMPL_CLASS);
        assertThat(entry.targetKind()).isEqualTo("java.class");
        assertThat(entry.evidence()).isEqualTo(TestCoverageView.EVIDENCE_NAMING);
        assertThat(entry.confidence()).isEqualTo("HEURISTIC");
        // no fabricated method/exact edge
        assertThat(view.entries()).noneMatch(e -> e.confidence().equals("EXACT"));
        assertThat(view.entries()).noneMatch(e -> e.targetKind().equals("java.method"));
    }

    @Test
    void callEvidenceNeverOverriddenByNamingForSameTarget() {
        // Both a calls edge into the method AND a naming class link to the same class.
        GraphSnapshot snap = base()
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .tests(TEST, IMPL_CLASS, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        // The naming-only class link is DROPPED (the class is already covered via the method's declares).
        assertThat(view.entries()).hasSize(1);
        CoverageEntry entry = view.entries().get(0);
        assertThat(entry.targetId()).isEqualTo(IMPL_GREET);
        assertThat(entry.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(view.notes().droppedRedundantNaming()).isEqualTo(1);
        assertThat(view.notes().namingOnlyCount()).isZero();
    }

    @Test
    void namingOnlyMethodLinkDroppedWhenCallEvidenceForSameMethod() {
        GraphSnapshot snap = base()
                .calls(TEST, IMPL_GREET, Confidence.EXACT)
                .tests(TEST, IMPL_GREET, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).hasSize(1);
        assertThat(view.entries().get(0).evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(view.notes().droppedRedundantNaming()).isEqualTo(1);
    }

    @Test
    void callEvidenceRanksBeforeUnrelatedNamingCoverage() {
        // calls into greet (impl) + naming link to an UNRELATED class (not the declaring class).
        String otherClass = "java.class:com.example.OtherService";
        GraphSnapshot snap = base()
                .add(otherClass, "java.class", "OtherService")
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .tests(TEST, otherClass, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).hasSize(2);
        assertThat(view.entries().get(0).evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(view.entries().get(1).evidence()).isEqualTo(TestCoverageView.EVIDENCE_NAMING);
        assertThat(view.notes().droppedRedundantNaming()).isZero();
    }

    @Test
    void coveredByMethodListsCoveringTests() {
        GraphSnapshot snap = base()
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .calls(TEST2, IMPL_GREET, Confidence.EXACT)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_GREET);

        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERED_BY);
        assertThat(view.entries()).hasSize(2);
        // EXACT ranks before INFERRED within call-evidence
        assertThat(view.entries().get(0).targetId()).isEqualTo(TEST2);
        assertThat(view.entries().get(0).confidence()).isEqualTo("EXACT");
        assertThat(view.entries().get(1).targetId()).isEqualTo(TEST);
        assertThat(view.entries()).allMatch(e -> e.targetKind().equals("test.junit.method"));
    }

    @Test
    void coveredByClassListsNamingOnlyTests() {
        GraphSnapshot snap = base()
                .tests(TEST, IMPL_CLASS, Confidence.HEURISTIC)
                .tests(TEST2, IMPL_CLASS, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_CLASS);

        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERED_BY);
        assertThat(view.entries()).hasSize(2);
        assertThat(view.entries()).allMatch(e -> e.evidence().equals(TestCoverageView.EVIDENCE_NAMING));
        assertThat(view.notes().namingOnlyCount()).isEqualTo(2);
    }

    @Test
    void productionMethodWithNoCallersIsEmptyNotFabricated() {
        GraphSnapshot snap = base().buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_GREET);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.entries()).isEmpty();
        assertThat(view.notes().callEvidenceCount()).isZero();
        assertThat(view.notes().namingOnlyCount()).isZero();
    }

    @Test
    void unknownSubjectYieldsNotIndexedEnvelope() {
        GraphSnapshot snap = base().buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, "java.method:com.example.Nope#x()");

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(view.entries()).isEmpty();
    }

    @Test
    void nullAndBlankSubjectAndUnboundSnapshotYieldNotIndexed() {
        // Feature 345 (FR-024) narrowed this cell by exactly one input. A null/blank subject and an
        // UNBOUND snapshot are still not-indexed; the EMPTY-but-bound snapshot that used to sit in this
        // list is now `ok`, because the index-state surface reports that same generation INVALID — a
        // bound, readable generation — and one generation may not be described two ways. Its new
        // expectation is asserted in TestCoverageInvalidIndexedTest, not deleted.
        GraphSnapshot snap = base().buildNoUnboundedScan();
        assertThat(model.coverage(snap, null).status()).isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(model.coverage(snap, "  ").status()).isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(model.coverage(null, TEST).status()).isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
    }

    @Test
    void deterministicAcrossShuffledInsertionOrder() {
        TestCoverageView a = model.coverage(base()
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .calls(TEST, IMPL_BYE, Confidence.EXACT)
                .build(), TEST);
        // build a second snapshot with links added in a different order
        TestCoverageView b = model.coverage(CoverageFixtures.builder()
                .add(IMPL_BYE, "java.method", "bye")
                .add(IFACE_METHOD, "java.method", "greet")
                .add(IFACE, "java.interface", "GreeterService")
                .add(IMPL_CLASS, "java.class", "GreeterServiceImpl")
                .add(IMPL_GREET, "java.method", "greet")
                .add(TEST2, "test.junit.method", "shouldFarewell")
                .add(TEST, "test.junit.method", "shouldGreet")
                .declares(IFACE, IFACE_METHOD)
                .declares(IMPL_CLASS, IMPL_BYE)
                .declares(IMPL_CLASS, IMPL_GREET)
                .calls(TEST, IMPL_BYE, Confidence.EXACT)
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .build(), TEST);

        assertThat(a).isEqualTo(b);
        // EXACT (bye) ranks before INFERRED (greet)
        assertThat(a.entries()).extracting(CoverageEntry::targetId).containsExactly(IMPL_BYE, IMPL_GREET);
    }

    @Test
    void nonProductionTargetsAreIgnored() {
        // calls into another test method, and a constructor — neither is java.method production coverage.
        String ctor = "java.constructor:com.example.GreeterServiceImpl#<init>()";
        GraphSnapshot snap = base()
                .add(ctor, "java.constructor", "<init>")
                .calls(TEST, TEST2, Confidence.INFERRED)
                .calls(TEST, ctor, Confidence.INFERRED)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).isEmpty();
    }

    // ===== Feature 207 / I-1: class-subject coverage unions declared members' call evidence =====

    private static final String FOO_TEST = "test.junit.method:com.example.FooTest#smoke";

    @Test
    void classCoverageUnionsDeclaredMembersCallEvidence() {
        // C declares m1(greet), m2(bye); t1 calls m1, t2 calls m2. The class result is the deduped
        // union of the members' covering tests — NOT an all-naming-only set.
        GraphSnapshot snap = base()
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .calls(TEST2, IMPL_BYE, Confidence.EXACT)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_CLASS);

        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERED_BY);
        assertThat(view.entries()).extracting(CoverageEntry::targetId)
                .containsExactlyInAnyOrder(TEST, TEST2);
        assertThat(view.entries()).allMatch(e -> e.evidence().equals(TestCoverageView.EVIDENCE_CALL));
        assertThat(view.entries()).allMatch(e -> e.targetKind().equals("test.junit.method"));
        assertThat(view.notes().callEvidenceCount()).isEqualTo(2);
        assertThat(view.notes().namingOnlyCount()).isZero();
    }

    @Test
    void classCoverageDedupesCoveringTestAcrossMembers() {
        // A single test t1 calls BOTH m1 and m2 of class C → t1 reported once.
        GraphSnapshot snap = base()
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .calls(TEST, IMPL_BYE, Confidence.EXACT)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_CLASS);

        assertThat(view.entries()).extracting(CoverageEntry::targetId).containsExactly(TEST);
        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
    }

    @Test
    void classCoverageDropsRedundantNamingOnlyClassEdge() {
        // m1 is call-covered by t1; a naming-only t1->C class edge is redundant with that call coverage.
        GraphSnapshot snap = base()
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .tests(TEST, IMPL_CLASS, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_CLASS);

        assertThat(view.entries()).extracting(CoverageEntry::targetId).containsExactly(TEST);
        assertThat(view.entries().get(0).evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
        assertThat(view.notes().namingOnlyCount()).isZero();
        assertThat(view.notes().droppedRedundantNaming()).isEqualTo(1);
    }

    @Test
    void classCoverageKeepsNonRedundantNamingAlongsideCallEvidence() {
        // Mixed tier: m1 call-covered by t1, PLUS a non-redundant naming-only FooTest->C edge (FooTest != t1).
        GraphSnapshot snap = base()
                .add(FOO_TEST, "test.junit.method", "smoke")
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .tests(FOO_TEST, IMPL_CLASS, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_CLASS);

        assertThat(view.entries()).extracting(CoverageEntry::targetId)
                .containsExactlyInAnyOrder(TEST, FOO_TEST);
        // call-evidence t1 AND naming-only FooTest both present.
        assertThat(view.entries()).filteredOn(e -> e.evidence().equals(TestCoverageView.EVIDENCE_CALL))
                .extracting(CoverageEntry::targetId).containsExactly(TEST);
        assertThat(view.entries()).filteredOn(e -> e.evidence().equals(TestCoverageView.EVIDENCE_NAMING))
                .extracting(CoverageEntry::targetId).containsExactly(FOO_TEST);
        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
        assertThat(view.notes().namingOnlyCount()).isEqualTo(1);
    }

    @Test
    void classCoverageFallsBackToNamingWhenNoMemberHasCallEvidence() {
        // Members have NO inbound calls; only a naming-only FooTest->C class edge. Today's behavior preserved.
        GraphSnapshot snap = base()
                .add(FOO_TEST, "test.junit.method", "smoke")
                .tests(FOO_TEST, IMPL_CLASS, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_CLASS);

        assertThat(view.entries()).extracting(CoverageEntry::targetId).containsExactly(FOO_TEST);
        assertThat(view.entries().get(0).evidence()).isEqualTo(TestCoverageView.EVIDENCE_NAMING);
        assertThat(view.entries().get(0).confidence()).isEqualTo("HEURISTIC");
        assertThat(view.notes().callEvidenceCount()).isZero();
        assertThat(view.notes().namingOnlyCount()).isEqualTo(1);
    }

    @Test
    void classCoverageMemberRollupStaysBoundedAndCapped() {
        // >MAX_COVERAGE_ENTRIES distinct covering tests across members → cap + sort + truncation preserved,
        // and the NoUnboundedScanSnapshot decorator never trips.
        int n = TestCoverageReadModel.MAX_COVERAGE_ENTRIES + 25;
        CoverageFixtures.Builder b = base();
        for (int i = 0; i < n; i++) {
            String t = "test.junit.method:com.example.Bulk" + i + "#t";
            b.add(t, "test.junit.method", "t" + i).calls(t, IMPL_GREET, Confidence.EXACT);
        }
        TestCoverageView view = model.coverage(b.buildNoUnboundedScan(), IMPL_CLASS);

        assertThat(view.entries()).hasSize(TestCoverageReadModel.MAX_COVERAGE_ENTRIES);
        assertThat(view.truncated()).isTrue();
        assertThat(view.omittedCount()).isEqualTo(n - TestCoverageReadModel.MAX_COVERAGE_ENTRIES);
        assertThat(view.followupHandle())
                .isEqualTo(IMPL_CLASS + "@after=" + view.entries().get(view.entries().size() - 1).targetId());
        assertThat(view.notes().callEvidenceCount()).isEqualTo(TestCoverageReadModel.MAX_COVERAGE_ENTRIES);
    }

    @Test
    void classCoverageRollupIsDeterministicAcrossInsertionOrder() {
        TestCoverageView a = model.coverage(base()
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .calls(TEST2, IMPL_BYE, Confidence.EXACT)
                .build(), IMPL_CLASS);
        TestCoverageView b = model.coverage(CoverageFixtures.builder()
                .add(IMPL_BYE, "java.method", "bye")
                .add(IFACE, "java.interface", "GreeterService")
                .add(IMPL_CLASS, "java.class", "GreeterServiceImpl")
                .add(IMPL_GREET, "java.method", "greet")
                .add(IFACE_METHOD, "java.method", "greet")
                .add(TEST2, "test.junit.method", "shouldFarewell")
                .add(TEST, "test.junit.method", "shouldGreet")
                .declares(IMPL_CLASS, IMPL_BYE)
                .declares(IFACE, IFACE_METHOD)
                .declares(IMPL_CLASS, IMPL_GREET)
                .calls(TEST2, IMPL_BYE, Confidence.EXACT)
                .calls(TEST, IMPL_GREET, Confidence.INFERRED)
                .build(), IMPL_CLASS);

        assertThat(a).isEqualTo(b);
    }

    @Test
    void duplicateCallEdgesAreDeduplicatedByTarget() {
        GraphSnapshot snap = base()
                .rawLink(CoverageFixtures.link(TEST, IMPL_GREET, "calls", Confidence.INFERRED))
                .rawLink(new io.effective.retrieval.core.api.model.Link(
                        "calls:second", TEST, IMPL_GREET, "calls", Confidence.EXACT, "second", java.util.Map.of(),
                        "test", CoverageFixtures.GEN, List.of(new io.effective.retrieval.core.api.model.Evidence(
                        "test", "F.java", 2, 2, "s", "f", Confidence.EXACT))))
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);
        // dedup by target: a single entry (first-confidence wins per first-seen)
        assertThat(view.entries()).hasSize(1);
        assertThat(view.entries().get(0).targetId()).isEqualTo(IMPL_GREET);
    }
}
