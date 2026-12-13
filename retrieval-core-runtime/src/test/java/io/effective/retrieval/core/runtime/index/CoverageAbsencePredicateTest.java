package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (T011) — the THREE predicates on {@link StructuralPlausibilityRegistry}, and the two
 * ways a later reader could collapse them.
 *
 * <ol>
 *   <li>{@code implausible} — feature 337's own, {@code {IMPLAUSIBLE_HISTOGRAM}} only, UNCHANGED.</li>
 *   <li>{@code absenceUnreliable} — the FR-033 registration,
 *       {@code {IMPLAUSIBLE_HISTOGRAM, index.coverage_violation}}. The only one with
 *       negative-claim-suppression semantics.</li>
 *   <li>{@code demotesToInvalid} — {@code {index.coverage_violation, index.census_missing}}.
 *       Admission / degrade / carriage only; NOT registered with 337.</li>
 * </ol>
 *
 * <p>Each predicate is asserted against the codes that must be OUTSIDE it as well as inside. A test
 * that only checks membership passes for a single predicate that answers true to everything, which is
 * precisely the collapse this file exists to prevent.
 */
class CoverageAbsencePredicateTest {

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity) {
        return new Diagnostic(code, severity, "message for " + code, List.of(), null, List.of(),
                "recommended action", "gen-345", "core-runtime");
    }

    private static final Diagnostic HISTOGRAM =
            diagnostic(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM, DiagnosticSeverity.WARN);
    private static final Diagnostic VIOLATION =
            diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION, DiagnosticSeverity.ERROR);
    private static final Diagnostic EMPTY_EXTRACTOR =
            diagnostic(IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR, DiagnosticSeverity.WARN);
    private static final Diagnostic CENSUS_MISSING =
            diagnostic(IndexDiagnosticCodes.CENSUS_MISSING, DiagnosticSeverity.ERROR);
    private static final Diagnostic DRIFT =
            diagnostic("chain.generation_drift", DiagnosticSeverity.WARN);

    // ------------------------------------------------- (2) the 337 absence-unreliable code set

    @Test
    void theAbsenceSetHoldsTheHistogramAndTheCoverageError() {
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(List.of(HISTOGRAM))).isTrue();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(List.of(VIOLATION))).isTrue();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(List.of(DRIFT, VIOLATION))).isTrue();
    }

    @Test
    void theWarnObservationIsNotInTheAbsenceSet() {
        // The spec's measured inventory has six of sixteen domain-declaring default extractors hitting
        // FR-009 on a HEALTHY tree, so registering the WARN would strip the four read surfaces from
        // nearly every corpus. This is the assertion that stops that.
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(List.of(EMPTY_EXTRACTOR))).isFalse();
    }

    @Test
    void censusMissingIsNotInTheAbsenceSet() {
        // FR-033 / plan note 4: it says the evidence base is missing, which the INVALID aggregate and
        // the UNKNOWN completeness already carry. Widening 337's surface set on a corruption path is an
        // unmeasured change FR-033 forbids.
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(List.of(CENSUS_MISSING))).isFalse();
    }

    @Test
    void driftAloneStillDoesNotMakeAbsenceUnreliable() {
        // 337's recorded lesson, kept: PARTIAL is also produced by drift, a missing Lucene generation
        // and missing index pieces, none of which imply anything about graph shape.
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(List.of(DRIFT))).isFalse();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(List.of())).isFalse();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(null)).isFalse();
    }

    @Test
    void theAbsenceSetHasACodeListShapeToo() {
        // ExplainRelatedFormatter tests a List<String> of CODES and never calls the List<Diagnostic>
        // predicate at all, so a Diagnostic-only widen leaves that surface behind.
        assertThat(StructuralPlausibilityRegistry.absenceUnreliableByCode(
                List.of(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM))).isTrue();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliableByCode(
                List.of(IndexDiagnosticCodes.COVERAGE_VIOLATION))).isTrue();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliableByCode(
                List.of(IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR))).isFalse();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliableByCode(
                List.of(IndexDiagnosticCodes.CENSUS_MISSING))).isFalse();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliableByCode(null)).isFalse();
    }

    // ------------------------------------------------- (3) the INVALID-demoter admission set

    @Test
    void theDemoterSetHoldsBothCodesThatProduceInvalid() {
        // Pre-impl finding 8: the TraverseReadModel admission and degraded-load guards must recognise
        // EVERY code that demotes to INVALID — including the one deliberately kept out of the 337 set.
        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(List.of(VIOLATION))).isTrue();
        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(List.of(CENSUS_MISSING))).isTrue();
    }

    @Test
    void theDemoterSetIsNotTheAbsenceSet() {
        // The falsifier for the collapse: a build that "simplified" the two predicates into one would
        // pass every membership assertion above and fail exactly here.
        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(List.of(CENSUS_MISSING))).isTrue();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(List.of(CENSUS_MISSING))).isFalse();

        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(List.of(HISTOGRAM))).isFalse();
        assertThat(StructuralPlausibilityRegistry.absenceUnreliable(List.of(HISTOGRAM))).isTrue();
    }

    @Test
    void theDemoterSetExcludesTheWarnObservation() {
        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(List.of(EMPTY_EXTRACTOR))).isFalse();
        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(List.of(DRIFT))).isFalse();
        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(List.of())).isFalse();
        assertThat(StructuralPlausibilityRegistry.demotesToInvalid(null)).isFalse();
    }

    @Test
    void theDemoterSetHasACodeListShapeToo() {
        assertThat(StructuralPlausibilityRegistry.demotesToInvalidByCode(
                List.of(IndexDiagnosticCodes.COVERAGE_VIOLATION))).isTrue();
        assertThat(StructuralPlausibilityRegistry.demotesToInvalidByCode(
                List.of(IndexDiagnosticCodes.CENSUS_MISSING))).isTrue();
        assertThat(StructuralPlausibilityRegistry.demotesToInvalidByCode(
                List.of(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM))).isFalse();
        assertThat(StructuralPlausibilityRegistry.demotesToInvalidByCode(null)).isFalse();
    }

    // ------------------------------------------------- (1) 337's own predicate, unchanged

    @Test
    void thirtySevensOwnPredicateKeepsItsExactMeaning() {
        // NegativeClaimSuppressionTest#driftAloneKeepsTheHonestZero is pinned on THIS predicate. If the
        // coverage code leaked into it, 337's PARTIAL-vs-diagnostic distinction would silently change
        // meaning and that test would keep passing for the wrong reason.
        assertThat(StructuralPlausibilityRegistry.implausible(List.of(HISTOGRAM))).isTrue();
        assertThat(StructuralPlausibilityRegistry.implausible(List.of(VIOLATION))).isFalse();
        assertThat(StructuralPlausibilityRegistry.implausible(List.of(CENSUS_MISSING))).isFalse();
        assertThat(StructuralPlausibilityRegistry.implausible(List.of(EMPTY_EXTRACTOR))).isFalse();
        assertThat(StructuralPlausibilityRegistry.implausible(List.of(DRIFT))).isFalse();
    }

    @Test
    void theFourCoverageCodeStringsAreDistinctAndStable() {
        // FR-010's whole point: a reader — and 337's diagnostic-keyed suppression — must never confuse
        // the demoting code with the non-demoting one.
        assertThat(List.of(IndexDiagnosticCodes.COVERAGE_VIOLATION,
                        IndexDiagnosticCodes.COVERAGE_EMPTY_EXTRACTOR,
                        IndexDiagnosticCodes.HONEST_ZERO,
                        IndexDiagnosticCodes.CENSUS_MISSING))
                .containsExactly("index.coverage_violation", "index.coverage_empty_extractor",
                        "index.honest_zero", "index.census_missing");
    }
}
