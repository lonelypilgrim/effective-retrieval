package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import org.junit.jupiter.api.Test;

/**
 * Feature 118 — the {@code same_method_as} sibling join: {@code covers} follows the test's java.method
 * sibling's calls; {@code covered_by} credits a test whose sibling is an incoming caller. Augments the
 * 113 direct paths (those remain covered by {@code TestCoverageReadModelTest}). All fixtures use the
 * no-unbounded-scan decorator, so every test also asserts the bounded-read contract (FR-006).
 */
class TestCoverageReadModelSiblingTest {

    private final TestCoverageReadModel model = new TestCoverageReadModel();

    private static final String TEST = "test.junit.method:com.example.FooTest#shouldDoThing";
    private static final String TEST2 = "test.junit.method:com.example.BarTest#shouldDoThing";
    private static final String SIB = "java.method:com.example.FooTest#shouldDoThing()";
    private static final String SIB2 = "java.method:com.example.BarTest#shouldDoThing()";
    private static final String IMPL = "java.method:com.example.FooServiceImpl#doThing()";
    private static final String IMPL_CLASS = "java.class:com.example.FooServiceImpl";
    private static final String CTOR = "java.constructor:com.example.FooServiceImpl#<init>()";

    private static CoverageFixtures.Builder base() {
        return CoverageFixtures.builder()
                .add(TEST, "test.junit.method", "shouldDoThing")
                .add(SIB, "java.method", "shouldDoThing")
                .add(IMPL, "java.method", "doThing")
                .add(IMPL_CLASS, "java.class", "FooServiceImpl")
                .declares(IMPL_CLASS, IMPL);
    }

    private static CoverageFixtures.Builder sameMethodAs(CoverageFixtures.Builder b, String test, String sib) {
        return b.rawLink(CoverageFixtures.link(test, sib, "same_method_as", Confidence.EXACT));
    }

    // ===== T009: covers via sibling =====

    @Test
    void coversFollowsTheSiblingCallEvidenceToTheProductionMethod() {
        GraphSnapshot snap = sameMethodAs(base(), TEST, SIB)
                .calls(SIB, IMPL, Confidence.INFERRED) // calls hang off the SIBLING, not the test
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERS);
        assertThat(view.entries()).singleElement().satisfies(e -> {
            assertThat(e.targetId()).isEqualTo(IMPL);
            assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
            assertThat(e.confidence()).isEqualTo("INFERRED");
        });
        // BDD-named test, no `tests` naming link present — call evidence is the only path, and it works.
        assertThat(view.notes().namingOnlyCount()).isZero();
        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
    }

    // ===== T010: non-production target excluded; sibling with no calls → empty STATUS_OK =====

    @Test
    void coversExcludesConstructorTargetReachedViaSibling() {
        GraphSnapshot snap = sameMethodAs(base().add(CTOR, "java.constructor", "<init>"), TEST, SIB)
                .calls(SIB, CTOR, Confidence.EXACT)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.entries()).isEmpty(); // constructor is not a production java.method coverage target
        // Feature 200 (FR-003) — a test subject in the `covers` direction that covers zero production
        // members is a no_entries case (it reached the assemble seam), NOT subject_not_coverable.
        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(TestCoverageDiagnosticCodes.NO_ENTRIES);
    }

    @Test
    void coversWithSiblingButNoCallsReturnsEmptyOkEnvelope() {
        GraphSnapshot snap = sameMethodAs(base(), TEST, SIB).buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.entries()).isEmpty();
        // Feature 200 (FR-003) — the covers-direction honest-zero carries exactly one no_entries diagnostic
        // (INFO, affected id = the test subject), proving the seam (not the kind) drives the code.
        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(TestCoverageDiagnosticCodes.NO_ENTRIES);
        Diagnostic diag = view.diagnostics().getFirst();
        assertThat(diag.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(diag.affectedArtifactIds()).containsExactly(TEST);
        assertThat(diag.producer()).isEqualTo(TestCoverageDiagnosticCodes.PRODUCER);
    }

    // ===== T012: covered_by credits the test via the sibling =====

    @Test
    void coveredByCreditsTheTestReachedThroughTheSiblingCaller() {
        GraphSnapshot snap = sameMethodAs(base(), TEST, SIB)
                .calls(SIB, IMPL, Confidence.EXACT) // incoming caller of IMPL is the SIBLING java.method
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL);

        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERED_BY);
        assertThat(view.entries()).singleElement().satisfies(e -> {
            assertThat(e.targetId()).isEqualTo(TEST); // credited to the TEST, not the sibling SIB
            assertThat(e.targetKind()).isEqualTo("test.junit.method");
            assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        });
        // the sibling java.method is never itself credited as a covering test.
        assertThat(view.entries()).extracting(CoverageEntry::targetId).doesNotContain(SIB);
    }

    @Test
    void coveredByCreditsTwoDistinctTestsDeduplicatedAndOrdered() {
        GraphSnapshot snap = sameMethodAs(
                sameMethodAs(base().add(TEST2, "test.junit.method", "shouldDoThing")
                        .add(SIB2, "java.method", "shouldDoThing"), TEST, SIB), TEST2, SIB2)
                .calls(SIB, IMPL, Confidence.EXACT)
                .calls(SIB2, IMPL, Confidence.EXACT)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL);

        assertThat(view.entries()).extracting(CoverageEntry::targetId)
                .containsExactly(TEST2, TEST); // sorted by target id (BarTest < FooTest)
    }

    @Test
    void sameTestReachedByBothDirectCallAndSiblingIsCreditedOnce() {
        // the SAME test reaches IMPL both directly (113 shape) and via its sibling → one entry (deduped).
        GraphSnapshot snap = sameMethodAs(base(), TEST, SIB)
                .calls(TEST, IMPL, Confidence.EXACT) // direct (synthetic 113 shape)
                .calls(SIB, IMPL, Confidence.EXACT)  // via the sibling (real shape)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL);

        assertThat(view.entries()).extracting(CoverageEntry::targetId).containsExactly(TEST);
    }

    // ===== T013: ordinary callers / siblings not mis-credited =====

    @Test
    void ordinaryProductionCallerWithoutSiblingIsNotCreditedAsTest() {
        String otherProd = "java.method:com.example.Caller#run()";
        GraphSnapshot snap = base().add(otherProd, "java.method", "run")
                .calls(otherProd, IMPL, Confidence.EXACT) // a plain production caller, no same_method_as
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL);

        assertThat(view.entries()).isEmpty(); // no covering test
    }

    // ===== T015: dedupe call-evidence vs naming-only =====

    @Test
    void targetReachableByBothSiblingCallAndNamingTestsLinkAppearsOnceAsCallEvidence() {
        GraphSnapshot snap = sameMethodAs(base(), TEST, SIB)
                .calls(SIB, IMPL, Confidence.EXACT)
                .tests(TEST, IMPL, Confidence.HEURISTIC) // naming link to the SAME target
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).singleElement().satisfies(e -> {
            assertThat(e.targetId()).isEqualTo(IMPL);
            assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL); // call absorbs naming
        });
        assertThat(view.notes().namingOnlyCount()).isZero();
    }

    @Test
    void siblingCoveredMethodDropsRedundantNamingClassEntry() {
        // naming `tests` link to the declaring CLASS of a method already covered via the sibling → dropped.
        GraphSnapshot snap = sameMethodAs(base(), TEST, SIB)
                .calls(SIB, IMPL, Confidence.EXACT)
                .tests(TEST, IMPL_CLASS, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).extracting(CoverageEntry::targetId).containsExactly(IMPL);
        assertThat(view.entries()).extracting(CoverageEntry::targetId).doesNotContain(IMPL_CLASS);
    }

    // ===== augment preserves the 113 naming-only paths (covers + covered_by) =====

    @Test
    void coversKeepsNamingOnlyEntryForAnUncoveredClassAlongsideSiblingCallEvidence() {
        // sibling call evidence covers IMPL; an UNRELATED naming `tests` link to a different class is
        // NOT covered by call evidence, so it must still surface as a naming-only entry.
        String otherClass = "java.class:com.example.BarServiceImpl";
        GraphSnapshot snap = sameMethodAs(base().add(otherClass, "java.class", "BarServiceImpl"), TEST, SIB)
                .calls(SIB, IMPL, Confidence.EXACT)
                .tests(TEST, otherClass, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).extracting(CoverageEntry::targetId).containsExactly(IMPL, otherClass);
        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
        assertThat(view.notes().namingOnlyCount()).isEqualTo(1);
    }

    @Test
    void coversWithNoSiblingEdgeFallsBackToNamingOnly() {
        // no same_method_as edge at all → graceful degradation to the naming `tests` link (FR-013).
        GraphSnapshot snap = base()
                .tests(TEST, IMPL, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.entries()).singleElement().satisfies(e -> {
            assertThat(e.targetId()).isEqualTo(IMPL);
            assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_NAMING);
        });
    }

    @Test
    void coveredByNamingOnlyCallerIsStillCreditedUnderAugment() {
        // a test linked to IMPL only by the naming `tests` link (no calls) is still credited (naming-only).
        GraphSnapshot snap = base()
                .tests(TEST, IMPL, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL);

        assertThat(view.entries()).singleElement().satisfies(e -> {
            assertThat(e.targetId()).isEqualTo(TEST);
            assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_NAMING);
        });
    }

    // ===== T017: determinism / insertion-order independence (both directions) =====

    @Test
    void coverageViewIsIdenticalAcrossLinkInsertionOrders() {
        GraphSnapshot forward = sameMethodAs(base(), TEST, SIB)
                .calls(SIB, IMPL, Confidence.EXACT).buildNoUnboundedScan();
        GraphSnapshot reversed = base()
                .calls(SIB, IMPL, Confidence.EXACT)
                .rawLink(CoverageFixtures.link(TEST, SIB, "same_method_as", Confidence.EXACT))
                .buildNoUnboundedScan();

        assertThat(model.coverage(forward, TEST)).isEqualTo(model.coverage(reversed, TEST));
        assertThat(model.coverage(forward, IMPL)).isEqualTo(model.coverage(reversed, IMPL));
    }
}
