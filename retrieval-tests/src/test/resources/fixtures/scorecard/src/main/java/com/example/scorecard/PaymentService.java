package com.example.scorecard;

/**
 * Feature 121 scorecard fixture — call target for the BOTH-naming-and-call subject (T001 c2 / I1).
 *
 * <p>{@code BarServiceTest} CALLS {@link #charge()} (call-evidence) while BDD-resolving by name to the
 * unrelated {@link BarService} class (naming-only). That gives the {@code BarServiceTest} coverage
 * subject BOTH callEvidenceCount &gt; 0 AND namingOnlyCount &gt; 0 — the only subject on which the
 * strict call-vs-naming inequality and the call-evidence-vs-naming ratio are non-vacuous (I1).
 */
public class PaymentService {

    public String charge() {
        return "charged";
    }

    /**
     * Feature 170 (US4/FR-009) ground-truth INPUT — a genuinely uncovered method: NOTHING calls it (no
     * call-evidence) and there is NO {@code PaymentServiceTest} (no class-naming match), so
     * {@code recommend_tests} reports it as a {@code no-test-link} coverage gap BY CONSTRUCTION. Not
     * behavior under test, not LOC-counted. (The pre-existing {@code FooService#unusedThing} is class-naming
     * covered by {@code FooServiceTest} — it is NOT a gap — so the spec's original anchor was corrected to
     * this genuinely-uncovered subject at impl; see specs/170-agent-benchmark-rows/spec.md
     * Clarifications 2026-06-09.)
     */
    public void settleUnobserved() {
    }
}
