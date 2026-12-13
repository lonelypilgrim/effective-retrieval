package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.artifact;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.graph;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.hasKind;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.registry;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T015 / FR-006): {@code has-kind} — "C is (not) a db.table".
 *
 * <p>The soundest predicate in the vocabulary and the one the measured gate answered 21 of 21,
 * because the ARTIFACT SET is closed for a snapshot: either the thing is there with that kind, or it
 * is there with a different kind, or it is not there. No completeness posture applies, which is why
 * {@link #neverEmitsNotInGraph()} is an assertion and not an omission.
 */
class HasKindPredicateTest {

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    private GraphSnapshot g() {
        return graph(List.of(
                artifact("java.class:Svc", "java.class", "Svc", "app.api.Svc"),
                artifact("db.table:visit", "db.table", "visit", "visit")), List.of());
    }

    @Test
    void matchingKindIsConfirmedWithTheSubjectsOwnEvidence() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, hasKind("Svc", "java.class"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.subject().resolvedId()).isEqualTo("java.class:Svc");
        assertThat(r.evidence()).hasSize(1);
        assertThat(r.evidence().get(0).sourcePath()).isEqualTo("api/Svc.java");
        assertThat(r.evidence().get(0).lineStart()).isEqualTo(10);
    }

    @Test
    void aDifferentKindIsRefutedBecauseThatIsAPositiveContradictingWitness() {
        // The subject EXISTS and is demonstrably something else. That is a witness, so REFUTED is
        // correct here where it would be wrong for an absent link (see LinkPredicateTest).
        ClaimResult r = evaluator.evaluate(g(), registry(), null, hasKind("Svc", "db.table"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.REFUTED);
        assertThat(r.witnesses()).containsExactly("java.class");
        assertThat(r.reason()).contains("java.class");
    }

    @Test
    void anAbsentSubjectIsNotFoundRatherThanRefuted() {
        ClaimResult r = evaluator.evaluate(g(), registry(), null, hasKind("Nonexistent", "java.class"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.reason()).contains("Nonexistent");
    }

    @Test
    void neverEmitsNotInGraph() {
        // The artifact set is closed for the snapshot, so this predicate has no posture and must
        // never take the not-in-graph branch, whatever the answer.
        for (String kind : List.of("java.class", "db.table", "java.method", "nonsense.kind")) {
            assertThat(evaluator.evaluate(g(), registry(), null, hasKind("Svc", kind)).verdict())
                    .isNotEqualTo(ClaimVerdict.NOT_IN_GRAPH);
        }
    }

    @Test
    void theAssertedKindIsNotUsedToDisambiguateTheSubject() {
        // Two artifacts share a simple name across kinds. Filtering the subject BY the asserted kind
        // would beg the question -- it would confirm "X is a db.table" merely because a db.table
        // named X exists, even when the caller meant the class.
        // Both must match by SIMPLE NAME only. An exact qualified-name match legitimately wins
        // outright, so the table's qualified name is schema-qualified here — otherwise the fixture
        // would be testing exact-match precedence rather than the question-begging rule.
        GraphSnapshot ambiguous = graph(List.of(
                artifact("java.class:visit", "java.class", "visit", "app.api.visit"),
                artifact("db.table:visit", "db.table", "visit", "public.visit")), List.of());
        ClaimResult r = evaluator.evaluate(ambiguous, registry(), null, hasKind("visit", "db.table"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.subject().candidatesTotal())
                .describedAs("both candidates must be disclosed, not silently narrowed away")
                .isEqualTo(2);
    }
}
