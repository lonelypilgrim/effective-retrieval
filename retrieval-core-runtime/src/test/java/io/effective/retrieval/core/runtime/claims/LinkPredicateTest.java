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
 * Feature 321 (T017 / FR-007, FR-012): {@code links} and {@code links-inbound}.
 *
 * <p>The load-bearing assertion here is {@link #anAbsentLinkIsNotInGraphAndNeverRefuted()}. Absence
 * is not contradiction: a refutation needs a positive witness, and collapsing "no such link was
 * extracted" into "this does not happen" is the false-confidence generator the whole six-verdict
 * model exists to prevent.
 */
class LinkPredicateTest {

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    private GraphSnapshot g() {
        return graph(List.of(
                artifact("java.method:save", "java.method", "save", "app.api.Svc#save(P)"),
                artifact("java.method:dao", "java.method", "daoSave", "app.api.db.Dao#daoSave(P)"),
                artifact("db.table:patient", "db.table", "patient", "patient"),
                artifact("test.junit.method:t", "test.junit.method", "savesIt", "app.SvcTest#savesIt")),
                List.of(link("java.method:save", "java.method:dao", "calls"),
                        link("test.junit.method:t", "java.method:save", "tests")));
    }

    @Test
    void anExistingLinkIsConfirmedWithTheLinksOwnEvidence() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, links("save", "calls", "daoSave"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.posture()).describedAs("posture is meaningful only on a negative").isNull();
        assertThat(r.evidence().get(0).sourcePath()).isEqualTo("api/link.java");
        assertThat(r.evidence().get(0).lineStart()).isEqualTo(42);
    }

    @Test
    void anAbsentLinkIsNotInGraphAndNeverRefuted() {
        // Both endpoints exist; the link does not. REFUTED would assert a fact about the program
        // that the graph cannot support.
        ClaimResult r = evaluator.evaluate(g(), registry(), null, links("save", "writes", "patient"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(r.verdict()).isNotEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.posture()).isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void anUnresolvableEndpointNamesWhichOneFailed() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, links("save", "calls", "Nonexistent"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.reason()).contains("Nonexistent");
    }

    @Test
    void inboundFindsTheLinkFromAnySourceAndNamesTheSource() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, linksInbound("save", "tests"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.witnesses()).containsExactly("test.junit.method:t");
    }

    @Test
    void inboundAbsenceIsNotInGraphWithPosture() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, linksInbound("patient", "writes"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(r.posture()).isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void anUndeclaredEdgeTypeIsAMalformedClaimNotANegativeVerdict() {
        // "I asked about a relation that does not exist in this schema" is a different event from
        // "that relation does not hold here", and an agent must be able to tell them apart.
        ClaimResult r = evaluator.evaluate(g(), registry(), null, links("save", "no.such.type", "daoSave"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.reason()).contains("no.such.type");
    }
}
