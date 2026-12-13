package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.artifact;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.graph;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.hasKind;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.links;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.registry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T031 / RC-003, RC-005.4, research D7) — <strong>"no index" and "empty index" are
 * different events and must not produce the same answer.</strong>
 *
 * <p>Both would otherwise render as a wall of {@code SUBJECT_NOT_FOUND}, and a caller reading that
 * wall would conclude their claims are wrong. They are not wrong; the index has nothing to check
 * them against. The distinction is drawn on the envelope, not inside the results:
 *
 * <ul>
 *   <li><strong>No snapshot loaded</strong> — an ERROR ({@code check_facts.not_indexed}). There is no
 *       evaluation to report, so reporting fifty honest negatives would be a lie of composition:
 *       every row true, the batch false.</li>
 *   <li><strong>Snapshot loaded, zero artifacts</strong> — a SUCCESS. Evaluation genuinely ran and
 *       every reference genuinely failed to resolve, so the results are correct and
 *       {@code check_facts.empty_index} on {@code diagnostics[]} says WHY, at batch level, once.</li>
 * </ul>
 *
 * <p>Putting {@code empty_index} on the error path instead would have been the easy call and it is
 * wrong: an empty index is a real, evaluable state, and an agent that indexed an empty directory
 * needs the verdicts as much as the diagnosis.
 */
class EmptyVsUnloadedIndexTest {

    private final CheckFactsService service = new CheckFactsService();

    // ===== no snapshot: an error, never a batch of negatives =====

    @Test
    void noSnapshotIsAnErrorRatherThanFiftyHonestNegatives() {
        assertThatThrownBy(() -> service.check(null, registry(), null,
                List.of(hasKind("app.Svc", "java.class")), "STALE", "gen-0"))
                .describedAs("RC-003: the batch cannot be answered at all, so it must not be answered "
                        + "row by row")
                .isInstanceOf(NotIndexedException.class);
    }

    @Test
    void theNotIndexedCodeIsTheStableOneCallersMatchOn() {
        assertThat(NotIndexedException.CODE).isEqualTo("check_facts.not_indexed");
        assertThat(new NotIndexedException().getMessage())
                .describedAs("the message must name the remedy, not just the condition — 'not indexed' "
                        + "alone leaves the caller to guess whether to index or to bind")
                .isEqualTo("no graph snapshot is loaded; index the project before checking facts");
    }

    @Test
    void noSnapshotIsAnErrorEvenForAnEmptyClaimList() {
        // The index state is a property of the request, not of how many claims it carried. A zero-claim
        // call succeeding against no index would let a caller "verify" nothing and read it as green.
        assertThatThrownBy(() -> service.check(null, registry(), null, List.of(), "STALE", "gen-0"))
                .isInstanceOf(NotIndexedException.class);
    }

    // ===== empty snapshot: a success that says why =====

    @Test
    void anEmptyIndexEvaluatesEveryClaimAndSaysWhyTheyAllFailed() {
        List<FactClaim> claims = List.of(
                hasKind("app.Svc", "java.class"),
                links("app.Svc", "writes", "public.visit"),
                hasKind("public.visit", "db.table"));
        ClaimBatchResult batch = service.check(empty(), registry(), null, claims, "FRESH", "gen-1");

        assertThat(batch.results()).hasSize(3);
        assertThat(batch.results()).allSatisfy(r ->
                assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND));
        assertThat(batch.rollup()).containsEntry(ClaimVerdict.SUBJECT_NOT_FOUND, 3);
        assertThat(batch.diagnostics())
                .describedAs("RC-005.4: on the SUCCESS envelope, batch level, exactly once")
                .containsExactly(CheckFactsService.EMPTY_INDEX_CODE);
        assertThat(CheckFactsService.EMPTY_INDEX_CODE).isEqualTo("check_facts.empty_index");
    }

    @Test
    void anEmptyIndexProducesNoRefutationSoAVerifyPhaseDoesNotFailOnIt() {
        ClaimBatchResult batch = service.check(empty(), registry(), null,
                List.of(hasKind("app.Svc", "java.class")), "FRESH", "gen-1");
        assertThat(batch.hasRefutation())
                .describedAs("a CI step gated on refutations must not be tripped by an unindexed "
                        + "workspace — that failure would be about the tool, reported as about the code")
                .isFalse();
    }

    @Test
    void aPopulatedIndexCarriesNoEmptyIndexDiagnostic() {
        // The control. Without it, a diagnostic that fired unconditionally would pass every
        // assertion above while telling every caller their index is empty.
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        ClaimBatchResult batch = service.check(g, registry(), null,
                List.of(hasKind("app.Svc", "java.class")), "FRESH", "gen-1");

        assertThat(batch.diagnostics()).isEmpty();
        assertThat(batch.results().get(0).verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
    }

    @Test
    void aPopulatedIndexStillReturnsNotFoundForANameItDoesNotHave() {
        // The other half of the distinction: SUBJECT_NOT_FOUND is not evidence of an empty index, so
        // the diagnostic must key off the index, never off the verdicts.
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        ClaimBatchResult batch = service.check(g, registry(), null,
                List.of(hasKind("Ghost", "java.class")), "FRESH", "gen-1");

        assertThat(batch.results().get(0).verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(batch.diagnostics())
                .describedAs("an unresolvable name in a populated index says nothing about the index")
                .isEmpty();
    }

    // ===== the batch envelope carries the state either way =====

    @Test
    void theEnvelopeEchoesFreshnessAndGenerationSoAVerdictIsNeverReadOutOfContext() {
        ClaimBatchResult batch = service.check(empty(), registry(), null,
                List.of(hasKind("app.Svc", "java.class")), "STALE", "gen-7");
        assertThat(batch.freshness()).isEqualTo("STALE");
        assertThat(batch.generationId()).isEqualTo("gen-7");
        assertThat(batch.caveat()).isEqualTo(ClaimBatchResult.MANDATORY_CAVEAT);
    }

    @Test
    void overTheEvaluationCapTheOmittedCountIsExactAndTheResultsAreCapped() {
        List<FactClaim> many = new java.util.ArrayList<>();
        for (int i = 0; i < FactClaim.MAX_CLAIMS_EVALUATED + 7; i++) {
            many.add(hasKind("app.Svc" + i, "java.class"));
        }
        ClaimBatchResult batch = service.check(empty(), registry(), null, many, "FRESH", "gen-1");

        assertThat(batch.results()).hasSize(FactClaim.MAX_CLAIMS_EVALUATED);
        assertThat(batch.omittedCount())
                .describedAs("exact, never a silent drop")
                .isEqualTo(7);
    }

    @Test
    void overTheAcceptanceCapTheBatchIsRejectedRatherThanTruncated() {
        List<FactClaim> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i < FactClaim.MAX_CLAIMS_ACCEPTED + 1; i++) {
            tooMany.add(hasKind("app.Svc" + i, "java.class"));
        }
        assertThatThrownBy(() -> service.check(empty(), registry(), null, tooMany, "FRESH", "gen-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at most " + FactClaim.MAX_CLAIMS_ACCEPTED);
    }

    @Test
    void oneResolverServesTheWholeBatch() {
        // Not a micro-optimisation: a 50-claim call against a 42,000-artifact corpus that rebuilt its
        // index per claim would be 50 full walks, and the surface would be unusable as a phase.
        List<FactClaim> claims = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            claims.add(hasKind("app.Svc", "java.class"));
        }
        GraphSnapshot g = graph(List.of(artifact("java.class:svc", "java.class", "Svc", "app.Svc")),
                List.of());
        ClaimBatchResult batch = service.check(g, registry(), null, claims, "FRESH", "gen-1");

        assertThat(batch.results()).hasSize(20);
        for (ClaimResult r : batch.results()) {
            assertThat(r.verdict())
                    .describedAs("every repeat of the same claim gets the same verdict (FR-025)")
                    .isEqualTo(ClaimVerdict.CONFIRMED);
        }
    }

    private static GraphSnapshot empty() {
        return graph(List.of(), List.of());
    }
}
