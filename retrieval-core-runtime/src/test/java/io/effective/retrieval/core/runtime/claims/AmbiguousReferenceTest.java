package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T018 / FR-017, research D1): existential evaluation of ambiguous references.
 *
 * <p><strong>This is the measured decision, so it gets its own suite.</strong> The shipped
 * {@code TargetResolver} refuses to pick on ambiguity ("NEVER an auto-pick on a score tie"). This
 * surface picks — existentially — and that departure was settled by re-scoring the pinned 47-claim
 * corpus both ways: 20 of 47 claims carry an ambiguous reference, and strict refusal scores 48.9%
 * decisive against existential's 83.0%, below the bar the feature's own gate set.
 *
 * <p>What makes it safe is disclosure, not the argument. Every assertion below checks that the
 * candidate count is reported and that a positive names the candidate that actually witnessed it —
 * and, critically, that a NEGATIVE requires every candidate to disagree.
 */
class AmbiguousReferenceTest {

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    /** Two methods share the simple name {@code get}; only the second one calls the target. */
    private GraphSnapshot g() {
        return graph(List.of(
                artifact("java.method:a", "java.method", "get", "app.A#get()"),
                artifact("java.method:b", "java.method", "get", "app.B#get()"),
                artifact("java.method:target", "java.method", "target", "app.T#target()")),
                List.of(link("java.method:b", "java.method:target", "calls")));
    }

    @Test
    void aPositiveFromAnyCandidateConfirmsAndNamesTheWitness() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, links("get", "calls", "target"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.subject().resolution()).isEqualTo(ClaimReference.Resolution.AMBIGUOUS);
        assertThat(r.subject().candidatesTotal()).isEqualTo(2);
        assertThat(r.subject().resolvedId())
                .describedAs("a positive must name WHICH candidate witnessed it, never present the "
                        + "result as though the reference were unambiguous")
                .isEqualTo("java.method:b");
    }

    @Test
    void aNegativeRequiresEveryCandidateToDisagree() {
        // Neither `get` writes anything. Only then may the verdict be negative.
        ClaimResult r = evaluator.evaluate(g(), registry(), null, links("get", "writes", "target"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(r.subject().candidatesTotal()).isEqualTo(2);
    }

    @Test
    void candidateCountIsDisclosedEvenWhenTheAnswerIsPositive() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, hasKind("get", "java.method"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.subject().candidatesTotal()).isEqualTo(2);
        assertThat(r.subject().resolution()).isEqualTo(ClaimReference.Resolution.AMBIGUOUS);
    }

    @Test
    void aKindHintNarrowsTheCandidateSet() {
        // The caller's escape hatch from ambiguity, and the follow-up that would let a stricter rule
        // be revisited later.
        GraphSnapshot mixed = graph(List.of(
                artifact("java.class:visit", "java.class", "visit", "app.visit"),
                artifact("db.table:visit", "db.table", "visit", "visit")), List.of());
        FactClaim hinted = new FactClaim(ClaimPredicate.HAS_KIND,
                ClaimReference.of("visit", "db.table"), null, null, List.of(), "db.table", null, null);
        ClaimResult r = evaluator.evaluate(mixed, registry(), null, hinted);
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.subject().candidatesTotal()).isEqualTo(1);
        assertThat(r.subject().resolution()).isNotEqualTo(ClaimReference.Resolution.AMBIGUOUS);
    }

    @Test
    void anExactQualifiedNameResolvesExactlyEvenWhenTheSimpleNameIsAmbiguous() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, hasKind("app.A#get()", "java.method"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.subject().resolution()).isEqualTo(ClaimReference.Resolution.EXACT);
        assertThat(r.subject().resolvedId()).isEqualTo("java.method:a");
    }
}
