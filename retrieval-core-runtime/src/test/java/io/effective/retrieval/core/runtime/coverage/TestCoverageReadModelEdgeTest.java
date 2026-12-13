package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import org.junit.jupiter.api.Test;

/** Feature 113 — TQ-001 (extended edge/boundary/negative coverage). EXACT assertions only. */
class TestCoverageReadModelEdgeTest {

    private final TestCoverageReadModel model = new TestCoverageReadModel();

    private static final String TEST = "test.junit.method:com.example.SvcTest#shouldDo";
    private static final String TEST2 = "test.junit.method:com.example.SvcTest#shouldDoMore";
    private static final String IMPL_M = "java.method:com.example.SvcImpl#do()";
    private static final String IMPL_CLASS = "java.class:com.example.SvcImpl";

    private static CoverageFixtures.Builder base() {
        return CoverageFixtures.builder()
                .add(TEST, "test.junit.method", "shouldDo")
                .add(TEST2, "test.junit.method", "shouldDoMore")
                .add(IMPL_M, "java.method", "do")
                .add(IMPL_CLASS, "java.class", "SvcImpl")
                .declares(IMPL_CLASS, IMPL_M);
    }

    @Test
    void coveredByMethodDropsNamingOnlyTestWhenCallEvidenceExistsForSameTest() {
        GraphSnapshot snap = base()
                .calls(TEST, IMPL_M, Confidence.INFERRED)
                .tests(TEST, IMPL_M, Confidence.HEURISTIC) // same test also has a method-level naming link
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_M);

        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERED_BY);
        assertThat(view.entries()).hasSize(1);
        assertThat(view.entries().get(0).targetId()).isEqualTo(TEST);
        assertThat(view.entries().get(0).evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(view.notes().droppedRedundantNaming()).isEqualTo(1);
    }

    @Test
    void coveredByMethodKeepsNamingOnlyTestWithNoCallEvidence() {
        GraphSnapshot snap = base()
                .calls(TEST, IMPL_M, Confidence.INFERRED)
                .tests(TEST2, IMPL_M, Confidence.HEURISTIC) // a DIFFERENT test, naming-only
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_M);

        assertThat(view.entries()).hasSize(2);
        assertThat(view.entries().get(0).targetId()).isEqualTo(TEST); // call-evidence first
        assertThat(view.entries().get(0).evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(view.entries().get(1).targetId()).isEqualTo(TEST2);
        assertThat(view.entries().get(1).evidence()).isEqualTo(TestCoverageView.EVIDENCE_NAMING);
        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
        assertThat(view.notes().namingOnlyCount()).isEqualTo(1);
    }

    @Test
    void heuristicConfidenceCallEdgeStaysCallEvidenceButRanksAfterInferred() {
        // A HEURISTIC-confidence calls edge is still call-evidence (distinct from naming-only), ranked by
        // confidence AFTER an INFERRED call edge.
        String other = "java.method:com.example.SvcImpl#other()";
        GraphSnapshot snap = base()
                .add(other, "java.method", "other")
                .declares(IMPL_CLASS, other)
                .calls(TEST, IMPL_M, Confidence.HEURISTIC)
                .calls(TEST, other, Confidence.INFERRED)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).hasSize(2);
        // INFERRED (other) before HEURISTIC (do); both call-evidence.
        assertThat(view.entries().get(0).targetId()).isEqualTo(other);
        assertThat(view.entries().get(0).confidence()).isEqualTo("INFERRED");
        assertThat(view.entries().get(1).targetId()).isEqualTo(IMPL_M);
        assertThat(view.entries().get(1).confidence()).isEqualTo("HEURISTIC");
        assertThat(view.entries()).allMatch(e -> e.evidence().equals(TestCoverageView.EVIDENCE_CALL));
        assertThat(view.notes().callEvidenceCount()).isEqualTo(2);
    }

    @Test
    void sameConfidenceCallEvidenceTieBreaksByTargetIdAscending() {
        String aMethod = "java.method:com.example.SvcImpl#aaa()";
        String zMethod = "java.method:com.example.SvcImpl#zzz()";
        GraphSnapshot snap = base()
                .add(aMethod, "java.method", "aaa")
                .add(zMethod, "java.method", "zzz")
                .declares(IMPL_CLASS, aMethod)
                .declares(IMPL_CLASS, zMethod)
                .calls(TEST, zMethod, Confidence.EXACT)
                .calls(TEST, aMethod, Confidence.EXACT)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).extracting(CoverageEntry::targetId).containsExactly(aMethod, zMethod);
    }

    @Test
    void unsupportedSubjectKindYieldsEmptyOkCoverageNotNotIndexed() {
        // A bound snapshot with a subject of an unsupported kind (e.g. db.table) → ok + empty (no crash).
        String table = "db.table:orders";
        GraphSnapshot snap = base().add(table, "db.table", "ORDERS").buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, table);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.entries()).isEmpty();
        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERS);
        // Feature 200 (FR-004) — a no-coverage-direction kind carries exactly one DISTINCT
        // subject_not_coverable diagnostic (INFO, affected id = subject), NOT no_entries.
        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(TestCoverageDiagnosticCodes.SUBJECT_NOT_COVERABLE);
        Diagnostic diag = view.diagnostics().getFirst();
        assertThat(diag.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(diag.affectedArtifactIds()).containsExactly(table);
        assertThat(diag.code()).isNotEqualTo(TestCoverageDiagnosticCodes.NO_ENTRIES);
    }

    @Test
    void classSubjectWithNoMemberCallEvidenceAndNoNamingLinkIsEmpty() {
        // Feature 207 (I-1): the class declares a member but the member has NO inbound caller and there is NO
        // tests-link on the class → the rollup finds neither call- nor naming-evidence → honest empty.
        GraphSnapshot snap = base().buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_CLASS);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERED_BY);
        assertThat(view.entries()).isEmpty();
        // Feature 200 (FR-003) — a resolved coverable subject (it reached assemble) with zero entries keeps
        // status==ok and carries exactly one no_entries diagnostic (INFO, affected id = subject).
        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(TestCoverageDiagnosticCodes.NO_ENTRIES);
        Diagnostic diag = view.diagnostics().getFirst();
        assertThat(diag.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(diag.affectedArtifactIds()).containsExactly(IMPL_CLASS);
    }

    @Test
    void classSubjectUnionsMemberCallEvidenceEvenWithNoClassNamingLink() {
        // Feature 207 (I-1): a declared member with a test caller surfaces the covering test on the CLASS
        // subject, even though NO tests-link points at the class id itself (the prior pessimistic empty).
        GraphSnapshot snap = base().calls(TEST, IMPL_M, Confidence.EXACT).buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_CLASS);

        assertThat(view.direction()).isEqualTo(TestCoverageView.DIRECTION_COVERED_BY);
        assertThat(view.entries()).extracting(CoverageEntry::targetId).containsExactly(TEST);
        assertThat(view.entries().get(0).evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
        assertThat(view.diagnostics()).isEmpty();
    }

    @Test
    void coveredSubjectCarriesNoCoverageDiagnostic() {
        // Feature 200 (FR-005, absence) — a subject WITH entries carries NEITHER coverage diagnostic.
        GraphSnapshot snap = base().calls(TEST, IMPL_M, Confidence.INFERRED).buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, IMPL_M);

        assertThat(view.entries()).isNotEmpty();
        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(TestCoverageDiagnosticCodes.NO_ENTRIES,
                        TestCoverageDiagnosticCodes.SUBJECT_NOT_COVERABLE);
    }

    @Test
    void notIndexedSubjectCarriesNoCoverageDiagnostic() {
        // Feature 200 (FR-005, absence) — the not-indexed path stays diagnostic-free.
        GraphSnapshot snap = base().buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, "java.method:com.example.Unknown#nope()");

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(view.diagnostics()).isEmpty();
    }

    @Test
    void namingLinkToMethodWithoutDeclaresStillDroppedWhenCallEvidenceSameMethod() {
        // A tests link directly to the method id (method-level naming) is dropped by the same-target rule
        // even if the declaring class is unknown.
        GraphSnapshot snap = CoverageFixtures.builder()
                .add(TEST, "test.junit.method", "shouldDo")
                .add(IMPL_M, "java.method", "do")
                .calls(TEST, IMPL_M, Confidence.INFERRED)
                .tests(TEST, IMPL_M, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).hasSize(1);
        assertThat(view.entries().get(0).evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
        assertThat(view.notes().droppedRedundantNaming()).isEqualTo(1);
    }

    @Test
    void multipleNamingOnlyClassLinksAllSurfaceWhenNoCallEvidence() {
        String otherClass = "java.class:com.example.Helper";
        GraphSnapshot snap = base()
                .add(otherClass, "java.class", "Helper")
                .tests(TEST, IMPL_CLASS, Confidence.HEURISTIC)
                .tests(TEST, otherClass, Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(snap, TEST);

        assertThat(view.entries()).hasSize(2);
        assertThat(view.entries()).allMatch(e -> e.evidence().equals(TestCoverageView.EVIDENCE_NAMING));
        // tie-break by target id ascending: Helper before SvcImpl
        assertThat(view.entries()).extracting(CoverageEntry::targetId)
                .containsExactly(otherClass, IMPL_CLASS);
        assertThat(view.notes().droppedRedundantNaming()).isZero();
    }
}
