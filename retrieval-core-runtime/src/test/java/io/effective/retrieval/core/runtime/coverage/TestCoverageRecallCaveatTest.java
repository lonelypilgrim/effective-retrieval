package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 259 lane (caveat) — the {@code test_coverage.recall_lower_bound} diagnostic: fires on
 * empty/naming-only coverage WHEN a persisted recall-incompleteness signal is present; never fires when an
 * EXACT/call-evidence entry exists OR when no signal is present (FR-013/FR-016). Core matches the signal by
 * the GENERIC suffix ONLY — no framework name (Principle I / FR-018).
 */
class TestCoverageRecallCaveatTest {

    private static final TestCoverageReadModel MODEL = new TestCoverageReadModel();

    // A generic recall signal carrier (suffix-only match; the producer/code may be any plugin's).
    private static Diagnostic recallSignal(String code) {
        return new Diagnostic(code, DiagnosticSeverity.INFO, "recall incomplete", List.of(), null,
                List.of(), null, "generation-test", "some-plugin");
    }

    // T010 — caveat FIRES on zero tests entries for the subject + a persisted recall signal.
    @Test
    void caveatFiresOnZeroEntriesWithSignal() {
        // A java.method subject with NO inbound tests and no callers.
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.method:com.x.Foo#bar", "java.method", "bar")
                .buildNoUnboundedScan();

        TestCoverageView view = MODEL.coverage(snapshot, "java.method:com.x.Foo#bar",
                List.of(recallSignal("tests.recall_incomplete")));

        Diagnostic caveat = view.diagnostics().stream()
                .filter(d -> TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(caveat.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(caveat.producer()).isEqualTo("core-runtime");
        assertThat(caveat.message()).contains("NEVER that no test exists");
        assertThat(caveat.recommendedAction()).isNotBlank();
    }

    // T011 — caveat FIRES on naming-only entries + signal present.
    @Test
    void caveatFiresOnNamingOnlyEntriesWithSignal() {
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.class:com.x.Foo", "java.class", "Foo")
                .add("test.junit.method:com.x.FooTest#testBar", "test.junit.method", "testBar")
                // a naming-only (HEURISTIC) tests edge, NO call evidence
                .tests("test.junit.method:com.x.FooTest#testBar", "java.class:com.x.Foo",
                        Confidence.HEURISTIC)
                .buildNoUnboundedScan();

        TestCoverageView view = MODEL.coverage(snapshot, "java.class:com.x.Foo",
                List.of(recallSignal("tests.recall_incomplete")));

        assertThat(view.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
        // The naming-only entry is still surfaced.
        assertThat(view.notes().namingOnlyCount()).isEqualTo(1);
    }

    // T012 — caveat does NOT fire when an EXACT/call-evidence tests entry exists (truth-table row 1).
    @Test
    void caveatDoesNotFireWhenCallEvidenceExists() {
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.method:com.x.Foo#bar", "java.method", "bar")
                .add("test.junit.method:com.x.FooTest#testBar", "test.junit.method", "testBar")
                // call evidence: the test calls the production method
                .calls("test.junit.method:com.x.FooTest#testBar", "java.method:com.x.Foo#bar",
                        Confidence.EXACT)
                .buildNoUnboundedScan();

        TestCoverageView view = MODEL.coverage(snapshot, "java.method:com.x.Foo#bar",
                List.of(recallSignal("tests.recall_incomplete")));

        assertThat(view.notes().callEvidenceCount()).isEqualTo(1);
        assertThat(view.diagnostics()).noneSatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
    }

    // T013 — caveat does NOT fire when NO signal present, even with zero entries (false-alarm guard).
    @Test
    void caveatDoesNotFireWithoutSignal() {
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.method:com.x.Foo#bar", "java.method", "bar")
                .buildNoUnboundedScan();

        TestCoverageView withEmptyList = MODEL.coverage(snapshot, "java.method:com.x.Foo#bar", List.of());
        TestCoverageView legacy = MODEL.coverage(snapshot, "java.method:com.x.Foo#bar");

        assertThat(withEmptyList.diagnostics()).noneSatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
        assertThat(legacy.diagnostics()).noneSatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
    }

    // T013b — a non-recall diagnostic does NOT trip the caveat (suffix match is specific).
    @Test
    void unrelatedDiagnosticDoesNotTripTheCaveat() {
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.method:com.x.Foo#bar", "java.method", "bar")
                .buildNoUnboundedScan();

        TestCoverageView view = MODEL.coverage(snapshot, "java.method:com.x.Foo#bar",
                List.of(recallSignal("spring.injection_ambiguous")));

        assertThat(view.diagnostics()).noneSatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
    }

    // covered_by class direction with a member that HAS call evidence → no caveat (call evidence present).
    @Test
    void caveatSuppressedOnClassWithMemberCallEvidence() {
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.class:com.x.Svc", "java.class", "Svc")
                .add("java.method:com.x.Svc#do", "java.method", "do")
                .add("test.junit.method:com.x.SvcTest#testDo", "test.junit.method", "testDo")
                .declares("java.class:com.x.Svc", "java.method:com.x.Svc#do")
                .calls("test.junit.method:com.x.SvcTest#testDo", "java.method:com.x.Svc#do",
                        Confidence.EXACT)
                .buildNoUnboundedScan();

        TestCoverageView view = MODEL.coverage(snapshot, "java.class:com.x.Svc",
                List.of(recallSignal("tests.recall_incomplete")));

        assertThat(view.notes().callEvidenceCount()).isGreaterThanOrEqualTo(1);
        assertThat(view.diagnostics()).noneSatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
    }

    // The caveat coexists with the existing no_entries diagnostic on an empty-but-resolved subject.
    @Test
    void caveatCoexistsWithNoEntriesDiagnostic() {
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.method:com.x.Foo#bar", "java.method", "bar")
                .buildNoUnboundedScan();

        TestCoverageView view = MODEL.coverage(snapshot, "java.method:com.x.Foo#bar",
                List.of(recallSignal("tests.recall_incomplete")));

        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .contains(TestCoverageDiagnosticCodes.NO_ENTRIES,
                        TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND);
    }

    // The caveat is stable across runs (deterministic message/code/action) for the same input.
    @Test
    void caveatIsDeterministicAcrossRuns() {
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.method:com.x.Foo#bar", "java.method", "bar")
                .buildNoUnboundedScan();
        List<Diagnostic> signals = List.of(recallSignal("tests.recall_incomplete"));

        Diagnostic first = caveat(MODEL.coverage(snapshot, "java.method:com.x.Foo#bar", signals));
        Diagnostic second = caveat(MODEL.coverage(snapshot, "java.method:com.x.Foo#bar", signals));

        assertThat(second.code()).isEqualTo(first.code());
        assertThat(second.message()).isEqualTo(first.message());
        assertThat(second.recommendedAction()).isEqualTo(first.recommendedAction());
    }

    // After a coverage() call WITH a signal, a subsequent call WITHOUT a signal does not carry it over
    // (the per-call transient is reset).
    @Test
    void signalStateDoesNotLeakAcrossCalls() {
        GraphSnapshot snapshot = CoverageFixtures.builder()
                .add("java.method:com.x.Foo#bar", "java.method", "bar")
                .buildNoUnboundedScan();

        MODEL.coverage(snapshot, "java.method:com.x.Foo#bar",
                List.of(recallSignal("tests.recall_incomplete")));
        TestCoverageView clean = MODEL.coverage(snapshot, "java.method:com.x.Foo#bar", List.of());

        assertThat(clean.diagnostics()).noneSatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
    }

    private static Diagnostic caveat(TestCoverageView view) {
        return view.diagnostics().stream()
                .filter(d -> TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND.equals(d.code()))
                .findFirst().orElseThrow();
    }

    // T014 — the generic matcher matches ANY *.recall_incomplete code and NEVER a framework name.
    @Test
    void recallSignalMatchedByGenericSuffixOnly() {
        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal("tests.recall_incomplete")).isTrue();
        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal("anything.recall_incomplete"))
                .isTrue();
        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal("junit.something")).isFalse();
        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal("ofbiz.entity.reads")).isFalse();
        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal(null)).isFalse();
        // The suffix constant itself carries no framework name.
        assertThat(TestCoverageDiagnosticCodes.RECALL_INCOMPLETE_SUFFIX)
                .doesNotContain("junit").doesNotContain("ofbiz");
    }
}
