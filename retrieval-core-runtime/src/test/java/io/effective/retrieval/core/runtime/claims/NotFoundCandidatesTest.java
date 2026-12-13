package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.CandidateFixtures.*;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.graph;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.hasKind;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.links;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.linksInbound;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.reaches;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.registry;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.ClaimType;
import io.effective.retrieval.core.runtime.review.ArchitectureFactsIndex;
import io.effective.retrieval.core.runtime.review.LegacyClaimCheckAdapter;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 496 (T019; FR-003, FR-007, FR-009, US3): every SUBJECT_NOT_FOUND carries the nearest real references for the
 * reference that failed, and nothing else about the result moves.
 *
 * <p>Each expected result is the pre-feature literal, built with the 8-argument constructor that predates 496 (so it
 * has no candidates). A row passes only when the result, with its candidates stripped, equals that literal exactly,
 * AND its candidates are the exact expected list.
 */
class NotFoundCandidatesTest {

    private static final String PATINET_SUBJECT = "subject 'Patinet' is absent from the index";
    private static final List<String> PATINET = List.of(TABLE + "@1", PATIENT + "@1", PATIENT_FORM + "@1");
    private static final List<String> SAVE_PATINET = List.of(SAVE_1 + "@1", SAVE_2 + "@1", SAVES + "@2");

    private final GraphSnapshot snapshot = snapshot();
    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    private ClaimResult evaluate(FactClaim claim) {
        return evaluator.evaluate(snapshot, registry(), null, claim);
    }

    private static List<String> candidates(ClaimResult r) {
        return r.candidates().stream().map(c -> c.id() + "@" + c.distance()).toList();
    }

    private static ClaimReference unresolved(ClaimReference ref) {
        return ref.resolvedAs(ClaimReference.Resolution.UNRESOLVED, 0, null);
    }

    /** The pre-feature {@code absentEndpoint} literal. */
    private static ClaimResult absent(FactClaim claim, String reason, ClaimReference subjectEcho,
                                      ClaimReference objectEcho) {
        return new ClaimResult(claim, ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(),
                List.of(ClaimEvidence.structural(reason)), reason, subjectEcho, objectEcho);
    }

    private static void assertUnchangedApartFromCandidates(ClaimResult actual, ClaimResult preFeature) {
        assertThat(actual.witnessPath()).isNull();
        assertThat(actual.withCandidates(List.of())).isEqualTo(preFeature);
    }

    @Test
    void aMisspelledSubjectGainsCandidatesOnEveryNewPredicate() {
        List<FactClaim> claims = List.of(
                hasKind("Patinet", "java.class"),
                links("Patinet", "writes", TABLE),
                linksInbound("Patinet", "writes"),
                reaches("Patinet", TABLE, null, List.of()));
        for (FactClaim claim : claims) {
            ClaimResult r = evaluate(claim);
            String token = claim.predicate().token();
            assertUnchangedApartFromCandidates(r, absent(claim, PATINET_SUBJECT, unresolved(claim.subject()), null));
            assertThat(candidates(r)).as(token).containsExactlyElementsOf(PATINET);
        }
    }

    @Test
    void aMisspelledMemberSubjectListsTheOwnersMembersFirst() {
        FactClaim claim = reaches("PatientService#savePatinet", TABLE, null, List.of());
        ClaimResult r = evaluate(claim);
        assertUnchangedApartFromCandidates(r, absent(claim,
                "subject 'PatientService#savePatinet' is absent from the index", unresolved(claim.subject()), null));
        assertThat(candidates(r)).containsExactlyElementsOf(SAVE_PATINET);
    }

    @Test
    void aMisspelledObjectGainsCandidatesForTheObjectNotTheSubject() {
        ClaimReference subjectEcho = ClaimReference.of(SAVE_1)
                .resolvedAs(ClaimReference.Resolution.EXACT, 1, SAVE_1);
        for (FactClaim claim : List.of(links(SAVE_1, "writes", "Patinet"), reaches(SAVE_1, "Patinet", null, List.of()))) {
            ClaimResult r = evaluate(claim);
            assertUnchangedApartFromCandidates(r, absent(claim, "object 'Patinet' is absent from the index",
                    subjectEcho, unresolved(claim.object())));
            assertThat(candidates(r)).as(claim.predicate().token()).containsExactlyElementsOf(PATINET);
        }
    }

    @Test
    void aMisspelledOwnerSubjectGainsTheNearOwner() {
        FactClaim claim = hasKind("PatinetService", "java.class");
        ClaimResult r = evaluate(claim);
        assertUnchangedApartFromCandidates(r, absent(claim, "subject 'PatinetService' is absent from the index",
                unresolved(claim.subject()), null));
        assertThat(r.candidates()).containsExactly(
                new ClaimCandidate(SERVICE, "org.openmrs.api.PatientService", "java.class", 1));
    }

    @Test
    void theInheritedPredicatesGainCandidatesThroughTheService() {
        List<FactClaim> claims = List.of(
                new FactClaim(ClaimPredicate.DEPENDS_ONLY_ON, ClaimReference.of("Patinet"), null, null, List.of(),
                        null, "org.openmrs", null),
                new FactClaim(ClaimPredicate.NO_CYCLE, ClaimReference.of("Patinet"), null, null, List.of(), null,
                        null, null),
                new FactClaim(ClaimPredicate.LIVES_IN_LAYER, ClaimReference.of("Patinet"), null, null, List.of(),
                        null, "api", null));
        ClaimBatchResult batch = new CheckFactsService().check(snapshot, registry(), null, claims, "FRESH", "g");
        assertThat(batch.results()).hasSize(3);
        for (int i = 0; i < claims.size(); i++) {
            ClaimResult r = batch.results().get(i);
            assertUnchangedApartFromCandidates(r,
                    absent(claims.get(i), PATINET_SUBJECT, unresolved(claims.get(i).subject()), null));
            assertThat(candidates(r)).as(claims.get(i).predicate().token()).containsExactlyElementsOf(PATINET);
        }
        assertThat(batch.diagnostics()).isEmpty();
    }

    @Test
    void theLegacyAdapterOutputIsThePinnedPreFeatureClaimCheck() {
        ClaimCheck c = new LegacyClaimCheckAdapter().evaluate(snapshot, ArchitectureFactsIndex.of(snapshot),
                ClaimType.DEPENDS_ONLY_ON, null, "Patinet", "org.openmrs");
        assertThat(c).isEqualTo(new ClaimCheck("depends-only-on", "Patinet", "org.openmrs",
                io.effective.retrieval.core.api.model.review.ClaimVerdict.UNVERIFIABLE, List.of(),
                "claim subject did not resolve to a graph artifact"));
    }

    @Test
    void anEmptyIndexKeepsItsDiagnosticAndHasNoCandidates() {
        ClaimBatchResult batch = new CheckFactsService().check(graph(List.of(), List.of()), registry(), null,
                List.of(hasKind("Patinet", "java.class"), links("Patinet", "writes", "patient")), "FRESH", "g");
        assertThat(batch.diagnostics()).containsExactly(CheckFactsService.EMPTY_INDEX_CODE);
        assertThat(batch.results()).allSatisfy(r -> {
            assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
            assertThat(r.candidates()).isEmpty();
        });
    }

    @Test
    void verdictsOtherThanSubjectNotFoundNeverCarryCandidates() {
        for (FactClaim claim : List.of(hasKind(SAVE_1, "java.class"), links(SAVE_1, "writes", "Patient"),
                linksInbound(TABLE, "writes"), reaches(SAVE_1, TABLE, null, List.of()))) {
            assertThat(evaluate(claim).verdict()).isNotEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
            assertThat(evaluate(claim).candidates()).as(claim.predicate().token()).isEmpty();
        }
    }
}
