package io.effective.retrieval.core.runtime.validate;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CG3 (275) — validate-refactoring promotes a {@code java.caller} finding REVIEW→BREAKING iff the underlying
 * {@code calls} link is the bytecode-confirmed {@code EXACT} band (US2 / FR-006/FR-007). Heuristic, stray
 * (EXACT without the {@code bytecode-confirmed} marker), and pure-indirect (override-reached) callers stay
 * REVIEW. The promotion is asserted across {@code java.class} + {@code java.method} subjects × RENAME + DELETE,
 * with the echoed confidence kept consistent (no BREAKING/INFERRED mismatch), and the overall severity raised.
 */
class ValidateRefactoringBandPromotionTest {

    private static final String GEN = "generation-cg3";
    private static final String METHOD_TARGET = "java.method:org.x.Target#t()";
    private static final String CLASS_TARGET = "java.class:org.x.Target";

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    // ---- T9/T11: java.method subject × {RENAME, DELETE} -----------------------------------------------

    @Test
    void confirmedCallerOfMethodPromotesToBreakingOnDelete() {
        assertMethodCaller(ChangeType.DELETE, Confidence.EXACT, "bytecode-confirmed", Severity.BREAKING, "EXACT");
    }

    @Test
    void confirmedCallerOfMethodPromotesToBreakingOnRename() {
        assertMethodCaller(ChangeType.RENAME, Confidence.EXACT, "bytecode-confirmed", Severity.BREAKING, "EXACT");
    }

    @Test
    void heuristicCallerOfMethodStaysReviewOnDelete() {
        assertMethodCaller(ChangeType.DELETE, Confidence.HEURISTIC, "declaring-class-fallback",
                Severity.REVIEW, "HEURISTIC");
    }

    @Test
    void inferredCallerOfMethodStaysReviewOnRename() {
        assertMethodCaller(ChangeType.RENAME, Confidence.INFERRED, "exact-member", Severity.REVIEW, "INFERRED");
    }

    // ---- T10: java.class subject × {RENAME, DELETE} --------------------------------------------------

    @Test
    void confirmedCallerOfClassPromotesToBreakingOnDelete() {
        assertClassCaller(ChangeType.DELETE, Confidence.EXACT, "bytecode-confirmed", Severity.BREAKING, "EXACT");
    }

    @Test
    void confirmedCallerOfClassPromotesToBreakingOnRename() {
        assertClassCaller(ChangeType.RENAME, Confidence.EXACT, "bytecode-confirmed", Severity.BREAKING, "EXACT");
    }

    @Test
    void heuristicCallerOfClassStaysReviewOnDelete() {
        assertClassCaller(ChangeType.DELETE, Confidence.HEURISTIC, "declaring-class-fallback",
                Severity.REVIEW, "HEURISTIC");
    }

    // ---- T12: stray EXACT calls WITHOUT the bytecode-confirmed marker stays REVIEW -------------------

    @Test
    void strayExactCallsWithoutMarkerStaysReviewDefenseInDepth() {
        // A hypothetical future producer emits an EXACT calls edge WITHOUT the bytecode-confirmed marker.
        // FR-006 defense-in-depth: the promotion is gated on the MARKER, not the value, so this stays REVIEW.
        Link stray = callsLink("java.method:org.x.A#m()", METHOD_TARGET, Confidence.EXACT, "symbol-solver");
        Finding f = onlyCaller(methodSnapshot(stray), METHOD_TARGET, ChangeType.DELETE);
        assertThat(f.severity()).isEqualTo(Severity.REVIEW);
        assertThat(f.confidence()).isEqualTo("EXACT");
    }

    @Test
    void exactCallsWithMarkerInOnlyOneCarrierFieldStaysReviewDefenseInDepth() {
        // Defense-in-depth: the marker must agree across BOTH carrier fields (resolutionStrategy AND
        // targetPrecision), which JavaCallEvidenceFactory always writes from the same source value. A link
        // with the marker in only resolutionStrategy (a hypothetical producer divergence) does NOT promote.
        Evidence ev = new Evidence("java-source", "A.java", 12, 12, "t()", "call", Confidence.EXACT);
        Link split = new Link("calls:A->Target", "java.method:org.x.A#m()", METHOD_TARGET, "calls",
                Confidence.EXACT, "call reason",
                Map.of("resolutionStrategy", "bytecode-confirmed", "targetPrecision", "symbol-solver"),
                "java-source", GEN, List.of(ev));
        Finding f = onlyCaller(methodSnapshot(split), METHOD_TARGET, ChangeType.DELETE);
        assertThat(f.severity()).isEqualTo(Severity.REVIEW);
    }

    // ---- T15 / SC-003 AC2: a stale / heuristic-only caller stays REVIEW at the validate layer ---------

    @Test
    void staleSourceResolvedCallerStaysReviewAtValidateLayer() {
        // SC-003 AC2: a stale caller never yields a bytecode-confirmed edge — source resolution wins at
        // INFERRED/HEURISTIC (no `bytecode-confirmed` marker). validate-refactoring therefore keeps it REVIEW,
        // never promoted. Modelled here as the resolved heuristic edge a stale caller produces (strategy is the
        // source-heuristic label, NOT bytecode-confirmed), matching the producer-side staleness gate.
        Link staleResolved = callsLink("java.method:org.x.A#m()", METHOD_TARGET, Confidence.HEURISTIC,
                "declaring-class-fallback");
        Finding f = onlyCaller(methodSnapshot(staleResolved), METHOD_TARGET, ChangeType.DELETE);
        assertThat(f.severity()).isEqualTo(Severity.REVIEW);
        assertThat(f.confidence()).isEqualTo("HEURISTIC");
    }

    // ---- T13: overall severity reflects a promoted finding -------------------------------------------

    @Test
    void overallSeverityIsBreakingWhenAtLeastOneConfirmedCallerPresent() {
        // One confirmed (EXACT bytecode-confirmed) caller + one heuristic caller of the same method.
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Target#t()", "java.method", "t", "T.java")
                .add("java.method:org.x.A#m()", "java.method", "m", "A.java")
                .add("java.method:org.x.B#n()", "java.method", "n", "B.java")
                .rawLink(callsLink("java.method:org.x.A#m()", "java.method:org.x.Target#t()",
                        Confidence.EXACT, "bytecode-confirmed"))
                .rawLink(callsLink("java.method:org.x.B#n()", "java.method:org.x.Target#t()",
                        Confidence.HEURISTIC, "declaring-class-fallback"))
                .build();
        ValidationResult result = readModel.validate(g, "java.method:org.x.Target#t()", ChangeType.DELETE,
                null, null, null, true);
        assertThat(result.overall()).isEqualTo(Severity.BREAKING);
        List<Finding> callers = callerFindings(result);
        assertThat(callers).hasSize(2);
        assertThat(callers).filteredOn(f -> f.dependentId().equals("java.method:org.x.A#m()"))
                .singleElement().satisfies(f -> {
                    assertThat(f.severity()).isEqualTo(Severity.BREAKING);
                    assertThat(f.confidence()).isEqualTo("EXACT");
                });
        assertThat(callers).filteredOn(f -> f.dependentId().equals("java.method:org.x.B#n()"))
                .singleElement().satisfies(f -> {
                    assertThat(f.severity()).isEqualTo(Severity.REVIEW);
                    assertThat(f.confidence()).isEqualTo("HEURISTIC");
                });
    }

    // ---- includeInferred gating (CG3 leaves the pre-existing java.caller gate unchanged) -------------

    @Test
    void includeInferredFalseDropsTheJavaCallerDomainEntirelyEvenForConfirmed() {
        // CG3 does NOT change the includeInferred gate: java.caller findings are emitted ONLY when
        // includeInferred==true (the whole domain is gated, pre-CG3 behavior). So with includeInferred=false
        // there is NO java.caller finding at all — not even a promoted confirmed one. This locks the contract:
        // CG3's promotion operates WITHIN the existing gate, it does not bypass it.
        Link confirmed = callsLink("java.method:org.x.A#m()", METHOD_TARGET, Confidence.EXACT,
                "bytecode-confirmed");
        List<Finding> callers = callerFindings(readModel.validate(methodSnapshot(confirmed), METHOD_TARGET,
                ChangeType.DELETE, null, null, null, /* includeInferred */ false));
        assertThat(callers).isEmpty();
    }

    // ---- T14: CG2 union path — direct confirmed promotes, pure-indirect stays REVIEW ----------------

    @Test
    void directConfirmedPolymorphicCallerPromotesIndirectStaysReview() {
        // The CG2 union path (addPolymorphicCallerFindings) cannot bypass the marker predicate: a DIRECT
        // bytecode-confirmed caller of the subject promotes to BREAKING via the calls-typed finding; an
        // override-reached pure-indirect caller is anchored on the `overrides` bridge link (type != "calls")
        // so the calls-typed promotion predicate inherently never fires for it — it stays REVIEW/INFERRED.
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Svc#m()", "java.method", "m", "Svc.java")
                .add("java.method:org.x.ImplA#m()", "java.method", "m", "ImplA.java")
                .add("java.method:org.x.Cd#run()", "java.method", "run", "Cd.java")
                .add("java.method:org.x.Ca#run()", "java.method", "run", "Ca.java")
                .rawLink(callsLink("java.method:org.x.Cd#run()", "java.method:org.x.Svc#m()",
                        Confidence.EXACT, "bytecode-confirmed"))                   // direct confirmed caller
                .rawLink(makeOverrides("java.method:org.x.ImplA#m()", "java.method:org.x.Svc#m()"))
                .rawLink(callsLink("java.method:org.x.Ca#run()", "java.method:org.x.ImplA#m()",
                        Confidence.EXACT, "bytecode-confirmed"))                   // reaches Svc#m via overrides
                .build();
        ValidationResult result = readModel.validate(g, "java.method:org.x.Svc#m()", ChangeType.DELETE,
                null, null, null, true);
        List<Finding> callers = callerFindings(result);
        assertThat(callers).filteredOn(f -> f.dependentId().equals("java.method:org.x.Cd#run()"))
                .singleElement().satisfies(f -> {
                    assertThat(f.severity()).isEqualTo(Severity.BREAKING);
                    assertThat(f.confidence()).isEqualTo("EXACT");
                });
        assertThat(callers).filteredOn(f -> f.dependentId().equals("java.method:org.x.Ca#run()"))
                .singleElement().satisfies(f -> {
                    // The override-reached (pure-indirect) caller is anchored on the `overrides` bridge link,
                    // whose type is "overrides" (NOT "calls"). The CG3 promotion predicate is calls-typed, so
                    // it inherently NEVER fires for this finding — it stays REVIEW regardless of the bridge
                    // link's own confidence. This is the structural guarantee that the union path cannot
                    // bypass the marker predicate (the calls-only gate, not a separate code branch).
                    assertThat(f.severity()).isEqualTo(Severity.REVIEW);   // override-reached: never promoted
                    assertThat(f.linkType()).isEqualTo("overrides");       // anchored on the bridge link
                });
    }

    // ---- shared assertions + fixtures ---------------------------------------------------------------

    private void assertMethodCaller(ChangeType change, Confidence confidence, String strategy,
            Severity expectedSeverity, String expectedConfidence) {
        Link caller = callsLink("java.method:org.x.A#m()", METHOD_TARGET, confidence, strategy);
        Finding f = onlyCaller(methodSnapshot(caller), METHOD_TARGET, change);
        assertThat(f.severity()).isEqualTo(expectedSeverity);
        assertThat(f.confidence()).isEqualTo(expectedConfidence);
    }

    private void assertClassCaller(ChangeType change, Confidence confidence, String strategy,
            Severity expectedSeverity, String expectedConfidence) {
        Link caller = callsLink("java.method:org.x.A#m()", CLASS_TARGET, confidence, strategy);
        Finding f = onlyCaller(classSnapshot(caller), CLASS_TARGET, change);
        assertThat(f.severity()).isEqualTo(expectedSeverity);
        assertThat(f.confidence()).isEqualTo(expectedConfidence);
    }

    private Finding onlyCaller(GraphSnapshot g, String subjectId, ChangeType change) {
        List<Finding> callers = callerFindings(
                readModel.validate(g, subjectId, change, null, null, null, true));
        assertThat(callers).hasSize(1);
        return callers.get(0);
    }

    private static List<Finding> callerFindings(ValidationResult result) {
        return result.findings().stream().filter(f -> f.domain().equals(Domains.JAVA_CALLER)).toList();
    }

    private GraphSnapshot methodSnapshot(Link caller) {
        return ValidateRefactoringFixtures.builder()
                .add(METHOD_TARGET, "java.method", "t", "T.java")
                .add("java.method:org.x.A#m()", "java.method", "m", "A.java")
                .rawLink(caller)
                .build();
    }

    private GraphSnapshot classSnapshot(Link caller) {
        return ValidateRefactoringFixtures.builder()
                .add(CLASS_TARGET, "java.class", "Target", "T.java")
                .add("java.method:org.x.A#m()", "java.method", "m", "A.java")
                .rawLink(caller)
                .build();
    }

    /** A {@code calls} link with the given confidence + {@code resolutionStrategy}/{@code targetPrecision}. */
    private static Link callsLink(String sourceId, String targetId, Confidence confidence, String strategy) {
        Evidence ev = new Evidence("java-source", "A.java", 12, 12, "t()", "call", confidence);
        return new Link("calls:" + sourceId + "->" + targetId, sourceId, targetId, "calls", confidence,
                "call reason", Map.of("resolutionStrategy", strategy, "targetPrecision", strategy),
                "java-source", GEN, List.of(ev));
    }

    private static Link makeOverrides(String overrideMethodId, String baseMethodId) {
        Evidence ev = new Evidence("java-source", "ImplA.java", 5, 5, "@Override", "override", Confidence.EXACT);
        return new Link("overrides:" + overrideMethodId + "->" + baseMethodId, overrideMethodId, baseMethodId,
                "overrides", Confidence.EXACT, "override reason", Map.of(), "java-source", GEN, List.of(ev));
    }
}
