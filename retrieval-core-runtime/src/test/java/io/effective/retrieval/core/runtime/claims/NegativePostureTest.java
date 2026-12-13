package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T016 / FR-013, FR-020): every {@code NOT_IN_GRAPH} carries a posture, so an agent can
 * tell a negative that licenses a conclusion from one that licenses nothing.
 *
 * <p>Moved into US1 by the pre-impl gate's Critical: US1's own acceptance scenario requires posture
 * on the first negative-link path, so an MVP without it would be non-conformant.
 *
 * <p>Note the honest framing this encodes — on the measured corpora ZERO negatives landed on a
 * CLOSED posture. The machinery ships for correctness, not because it will often change an answer.
 */
class NegativePostureTest {

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    private GraphSnapshot g() {
        return graph(List.of(
                artifact("java.class:Svc", "java.class", "Svc", "app.api.Svc"),
                artifact("java.method:m", "java.method", "m", "app.api.Svc#m()"),
                artifact("db.table:patient", "db.table", "patient", "patient")), List.of());
    }

    @Test
    void aClosedPostureNegativeIsMarkedClosedWorld() {
        // `declares` is declared CLOSED by the fixture registry: a type's member list is read off the
        // declaration, so absence really does mean absence.
        ClaimResult r = evaluator.evaluate(g(), registry(), null, links("Svc", "declares", "m"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(r.posture()).isEqualTo(NegativeClaimPosture.CLOSED);
    }

    @Test
    void anUndeclaredTypeDefaultsToOpenAndSaysAbsenceLicensesNothing() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, links("m", "writes", "patient"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(r.posture()).isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(r.reason())
                .describedAs("an open-posture negative must SAY it licenses nothing, not leave the "
                        + "reader to infer it")
                .containsIgnoringCase("does not");
    }

    @Test
    void postureIsPresentOnlyOnNotInGraph() {
        assertThat(evaluator.evaluate(g(), registry(), null, hasKind("Svc", "java.class")).posture())
                .isNull();
        assertThat(evaluator.evaluate(g(), registry(), null, hasKind("Svc", "db.table")).posture())
                .isNull();
        assertThat(evaluator.evaluate(g(), registry(), null, hasKind("Gone", "java.class")).posture())
                .isNull();
    }

    @Test
    void aNullRegistryFallsBackToOpenRatherThanClaimingCompleteness() {
        ClaimResult r = evaluator.evaluate(g(), null, null, links("Svc", "declares", "m"));
        assertThat(r.posture())
                .describedAs("no registry means no completeness claim is available; never assume CLOSED")
                .isEqualTo(NegativeClaimPosture.OPEN);
    }
}
