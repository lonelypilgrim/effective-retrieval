package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (US4 Independent Test — T064) plus SC-008's {@code FAILED} binding rule (T064a).
 *
 * <p>US4's story is "one index state, one answer". Its falsifier is stated as a set: a
 * {@code test_coverage.not_indexed} answer against an {@code INVALID}, {@code FRESH}, {@code STALE} or
 * {@code PARTIAL} aggregate. {@code INVALID} is the load-bearing member — it is the state feature 345
 * introduces for exactly the zero-artifact generation whose {@code artifactCount() == 0L} used to route
 * straight to the not-indexed envelope, so a build that fixed the other three would leave the original
 * contradiction standing under a new name.
 */
class TestCoverageInvalidIndexedTest {

    private static final String SUBJECT = "java.method:com.example.Greeter#greet()";

    private final TestCoverageReadModel model = new TestCoverageReadModel();

    /** The generation an active extractor's domain matched files for, that published nothing (FR-015). */
    private static IndexStateSignal invalidGeneration() {
        return new IndexStateSignal(CoverageVerdictEvaluator.INVALID, List.of(violation()));
    }

    private static Diagnostic violation() {
        return new Diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION, DiagnosticSeverity.ERROR,
                "This generation published 0 artifact(s), and only 0 of 3 file(s) an active extractor's "
                        + "declared type domain matched contributed anything.",
                List.of(), null, List.of(), "Re-index the project (index --force).", "generation-test",
                "core-runtime", Map.of());
    }

    /** A bound generation that loaded and holds zero artifacts — the headline shape. */
    private static GraphSnapshot boundZeroArtifactSnapshot() {
        return CoverageFixtures.builder().buildNoUnboundedScan();
    }

    // ===== T064: the Independent Test =====

    @Test
    void aBoundZeroArtifactInvalidGenerationIsIndexedNotNotIndexed() {
        GraphSnapshot snapshot = boundZeroArtifactSnapshot();
        assertThat(snapshot.artifactCount()).isZero();

        TestCoverageView view = model.coverage(snapshot, SUBJECT, List.of(), invalidGeneration());

        // The exact falsifier from spec US4 AS3, asserted as an exact status rather than as `indexed()`
        // alone, so a third status value cannot satisfy this by accident.
        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.status()).isNotEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(view.indexed()).isTrue();
        assertThat(view.entries()).isEmpty();
    }

    @Test
    void theBoundEmptyEnvelopeIsNotTheBareNotIndexedOne() {
        // Feature 200's `notIndexed(...)` envelope is diagnostic-free BY DESIGN and its javadoc says so.
        // FR-025 narrows that decision for one case only: a BOUND generation. Returning the bare envelope
        // here is what US4 AS2 forbids — the surface would report an empty answer and say nothing about
        // why, while the index-state surface has a full explanation for the same generation.
        TestCoverageView view =
                model.coverage(boundZeroArtifactSnapshot(), SUBJECT, List.of(), invalidGeneration());

        assertThat(view.diagnostics()).isNotEmpty();
        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void theExplanatoryDiagnosticIsCopiedVerbatimFromTheIndexStateSurface() {
        // FR-025's "the SAME explanatory diagnostic": copied, not re-derived. A re-derived diagnostic is
        // a second producer of a code the feature pins to exactly one, and it drifts the moment either
        // message changes.
        Diagnostic expected = violation();

        TestCoverageView view =
                model.coverage(boundZeroArtifactSnapshot(), SUBJECT, List.of(), invalidGeneration());

        Diagnostic carried = view.diagnostics().stream()
                .filter(d -> IndexDiagnosticCodes.COVERAGE_VIOLATION.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(carried.message()).isEqualTo(expected.message());
        assertThat(carried.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(carried.generationId()).isEqualTo(expected.generationId());
        assertThat(carried.recommendedAction()).isEqualTo(expected.recommendedAction());
    }

    @Test
    void theRecallCaveatDoesNotFireForACoverageViolation() {
        // The widen must keep the two signals distinguishable (T067). A build that carried the coverage
        // ERROR through the feature-259 recall-signal parameter would pass "the diagnostic is present"
        // and silently raise an unrelated caveat about test-recall completeness.
        TestCoverageView view =
                model.coverage(boundZeroArtifactSnapshot(), SUBJECT, List.of(), invalidGeneration());

        assertThat(view.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND);
    }

    @Test
    void anUnboundGenerationIsStillNotIndexedOnBothHalvesOfTheVocabulary() {
        // The control for every cell above: FR-024's not-indexed half must keep answering not-indexed,
        // otherwise "indexed" would be the answer to everything and the cells above would prove nothing.
        assertThat(model.coverage(null, SUBJECT, List.of(), IndexStateSignal.of("NOT_INDEXED")).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        // The load-bearing one: a readable snapshot is on disk, but the index-state surface says the
        // generation cannot be read. Snapshot classification alone would answer "indexed" here.
        assertThat(model.coverage(boundZeroArtifactSnapshot(), SUBJECT, List.of(),
                IndexStateSignal.of("INCOMPATIBLE")).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(model.coverage(boundZeroArtifactSnapshot(), SUBJECT, List.of(),
                IndexStateSignal.of("NOT_INDEXED")).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
    }

    @Test
    void aNonEmptyGenerationWithAnUnknownSubjectIsUnchanged() {
        // The one-variable control for the FR-024 branch: same call, same signal, the ONLY difference is
        // that the generation holds artifacts. `not_indexed` is still the right answer — that subject
        // really is absent — so the branch must key on the generation being EMPTY, not merely on the
        // subject failing to resolve.
        GraphSnapshot populated = CoverageFixtures.builder()
                .add("java.class:com.example.Greeter", "java.class", "Greeter")
                .buildNoUnboundedScan();

        TestCoverageView view = model.coverage(populated, "java.method:com.example.Nope#x()", List.of(),
                invalidGeneration());

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(view.diagnostics()).isEmpty();
    }

    // ===== T064a: SC-008's FAILED binding rule =====

    /**
     * The {@code FAILED} status shape the concurrent-call guard produces (D14): zero partial work, one
     * {@code index.concurrent_call} ERROR, and NO generation of its own.
     */
    private static RetrievalStatus concurrentCallFailedStatus(String generationId) {
        Diagnostic concurrent = new Diagnostic("index.concurrent_call", DiagnosticSeverity.ERROR,
                "An indexing run is already in progress.", List.of(), null, List.of(), null, generationId,
                "core-runtime", Map.of());
        return new RetrievalStatus(generationId, generationId, "FAILED", List.of(concurrent));
    }

    /** The manifest shape of the same guard (`IndexingCoordinator`'s 6-arg convenience overload). */
    private static IndexingManifest concurrentCallManifest(String generationId) {
        Diagnostic concurrent = new Diagnostic("index.concurrent_call", DiagnosticSeverity.ERROR,
                "An indexing run is already in progress.", List.of(), null, List.of(), null, generationId,
                "core-runtime", Map.of());
        return new IndexingManifest(generationId, 0, Map.of(), List.of(), List.of(concurrent),
                Instant.now().toString());
    }

    @Test
    void failedWithAPriorGenerationStillBoundIsIndexedOnBothSurfaces() {
        // SC-008 cell (i). `FAILED` follows the BINDING, not the token: the concurrent-call guard refused
        // to start a run, it did not unbind the generation that is already there.
        GraphSnapshot priorGeneration = boundZeroArtifactSnapshot();
        RetrievalStatus indexState = concurrentCallFailedStatus("generation-test");
        IndexStateSignal signal = IndexStateSignal.of(indexState.freshness());

        // index-state surface
        assertThat(signal.indexed(priorGeneration)).isTrue();
        // coverage surface — the SAME predicate, which is what makes "one answer" structural
        assertThat(model.coverage(priorGeneration, SUBJECT, List.of(), signal).status())
                .isEqualTo(TestCoverageView.STATUS_OK);
    }

    @Test
    void failedWithNoBoundGenerationIsNotIndexedOnBothSurfaces() {
        // SC-008 cell (ii). One variable changes from the cell above: nothing is bound.
        IndexStateSignal signal = IndexStateSignal.of(concurrentCallFailedStatus("gen-x").freshness());

        assertThat(signal.indexed(null)).isFalse();
        assertThat(model.coverage(null, SUBJECT, List.of(), signal).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        // ...and it agrees with the aggregate that means the same thing.
        assertThat(IndexStateSignal.of("NOT_INDEXED").indexed(null)).isFalse();
    }

    @Test
    void theConcurrentCallStubIsNeverGivenACoverageVerdict() {
        // D14, and the reason this test cannot quietly become a second coverage-demotion test: the stub
        // is a refusal to start a generation, not a generation. Evaluating it would judge a run that is
        // still being written (FR-018).
        CoverageVerdictEvaluator.Verdict verdict =
                CoverageVerdictEvaluator.evaluate(concurrentCallManifest("gen-x"));

        assertThat(verdict.demotesToInvalid()).isFalse();
        assertThat(verdict.diagnostics()).isEmpty();
        assertThat(verdict.censusSummary()).isNull();
    }

    @Test
    void theTwoHalvesOfTheClosedVocabularyDoNotOverlap() {
        // FR-024 is a CLOSED vocabulary and the whole feature rests on it, so assert the table rather
        // than the two members this file happens to exercise.
        for (String indexed : List.of("FRESH", "CURRENT", "STALE", "PARTIAL", "INVALID")) {
            assertThat(IndexStateSignal.indexedAggregate(indexed)).as(indexed).isTrue();
            assertThat(IndexStateSignal.notIndexedAggregate(indexed)).as(indexed).isFalse();
        }
        for (String notIndexed : List.of("NOT_INDEXED", "INCOMPATIBLE")) {
            assertThat(IndexStateSignal.notIndexedAggregate(notIndexed)).as(notIndexed).isTrue();
            assertThat(IndexStateSignal.indexedAggregate(notIndexed)).as(notIndexed).isFalse();
        }
        // FAILED is in NEITHER half by token — it follows the binding.
        assertThat(IndexStateSignal.indexedAggregate("FAILED")).isFalse();
        assertThat(IndexStateSignal.notIndexedAggregate("FAILED")).isFalse();
    }

}
