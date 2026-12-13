package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.CandidateFixtures.*;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.registry;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 496 (T011; FR-004, FR-006, US2): the `exists` predicate. */
class ExistsPredicateTest {

    private final GraphSnapshot snapshot = snapshot();
    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    private static FactClaim exists(ClaimReference subject) {
        return new FactClaim(ClaimPredicate.EXISTS, subject, null, null, List.of(), null, null, null);
    }

    private ClaimResult check(String ref) {
        return check(ClaimReference.of(ref));
    }

    private ClaimResult check(ClaimReference ref) {
        return evaluator.evaluate(snapshot, registry(), null, exists(ref));
    }

    @Test
    void everyResolvingSpellingConfirmsWithTheSortedIdsAndTheFirstArtifactsEvidence() {
        for (String ref : List.of(SAVE_1, "org.openmrs.api.PatientService#savePatient(Patient)",
                "PatientService#savePatient(Patient)", "PatientService#savePatient(Patient, boolean)")) {
            ClaimResult r = check(ref);
            assertThat(r.verdict()).as(ref).isEqualTo(ClaimVerdict.CONFIRMED);
            assertThat(r.witnesses()).as(ref).hasSize(1);
            assertThat(r.reason()).as(ref).isEqualTo("resolves to 1 artifact(s)");
            assertThat(r.candidates()).isEmpty();
            assertThat(r.witnessPath()).isNull();
        }
        ClaimResult single = check("PatientService#savePatient(Patient)");
        assertThat(single.witnesses()).containsExactly(SAVE_1);
        assertThat(single.evidence()).containsExactly(ClaimEvidence.source("test", "api/savePatient.java", 10, 10));
        assertThat(single.subject().resolvedId()).isEqualTo(SAVE_1);
    }

    @Test
    void anAmbiguousSubjectConfirmsAndDisclosesTheCount() {
        ClaimResult r = check("PatientService.savePatient");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.CONFIRMED);
        assertThat(r.witnesses()).containsExactly(SAVE_1, SAVE_2);
        assertThat(r.subject().resolution()).isEqualTo(ClaimReference.Resolution.AMBIGUOUS);
        assertThat(r.subject().candidatesTotal()).isEqualTo(2);
        assertThat(r.subject().resolvedId()).isEqualTo(SAVE_1);
        assertThat(r.reason()).isEqualTo("resolves to 2 artifact(s)");
        assertThat(check("Patient").witnesses()).as("a simple name over two classes and a table, case-insensitive")
                .containsExactly(TABLE, PATIENT, PATIENT_FORM);
    }

    @Test
    void aKindHintThatRemovesEveryMatchIsNotFoundWithTheNearestOfAnyKind() {
        ClaimResult r = check(ClaimReference.of("org.openmrs.Patient", "db.table"));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        // The qualifier tier (org.openmrs) outranks the kind tier, so the real class leads and its kind shows the
        // mismatch; the hinted table comes next, ahead of the unqualified, unhinted class.
        assertThat(r.candidates()).extracting(ClaimCandidate::id).containsExactly(PATIENT, TABLE, PATIENT_FORM);
        assertThat(r.candidates()).extracting(ClaimCandidate::kind).containsExactly("java.class", "db.table", "java.class");
    }

    @Test
    void aMisspelledMemberOfAResolvedOwnerNamesTheOwnerAndListsItsMembers() {
        ClaimResult r = check("PatientService#savePatinet");
        String reason = "subject 'PatientService#savePatinet' is absent from the index; owner 'PatientService' "
                + "resolved, but only members declared on it are indexed, so inherited, generated or unindexed "
                + "members are not checked";
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.reason()).isEqualTo(reason);
        assertThat(r.evidence()).containsExactly(ClaimEvidence.structural(reason));
        assertThat(r.posture()).isNull();
        assertThat(r.witnesses()).isEmpty();
        assertThat(r.subject()).isEqualTo(ClaimReference.of("PatientService#savePatinet")
                .resolvedAs(ClaimReference.Resolution.UNRESOLVED, 0, null));
        assertThat(r.candidates()).extracting(ClaimCandidate::id).containsExactly(SAVE_1, SAVE_2, SAVES);
    }

    @Test
    void aWrongSignatureIsNotFoundWithTheRealOverloads() {
        ClaimResult r = check("PatientService#savePatient(String)");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.reason()).startsWith("subject 'PatientService#savePatient(String)' is absent from the index; "
                + "owner 'PatientService' resolved");
        assertThat(r.candidates()).extracting(ClaimCandidate::id).containsExactly(SAVE_1, SAVE_2, SAVES);
        assertThat(r.candidates()).extracting(ClaimCandidate::distance).containsExactly(0, 0, 1);
    }

    @Test
    void anUnresolvedNonMemberKeepsTheAbsentEndpointReason() {
        ClaimResult r = check("org.openmrs.Patinet");
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.SUBJECT_NOT_FOUND);
        assertThat(r.reason()).isEqualTo("subject 'org.openmrs.Patinet' is absent from the index");
        assertThat(r.candidates()).extracting(ClaimCandidate::id).containsExactly(PATIENT, TABLE, PATIENT_FORM);
        ClaimResult nothing = check("Zzzzzzzz");
        assertThat(nothing.reason()).isEqualTo("subject 'Zzzzzzzz' is absent from the index");
        assertThat(nothing.candidates()).isEmpty();
    }

    @Test
    void existsNeverAnswersRefutedNotInGraphOrBudgetPartial() {
        List<String> refs = new java.util.ArrayList<>();
        snapshot.artifacts().forEach(a -> {
            refs.add(a.id());
            refs.add(a.qualifiedName());
            refs.add(a.name());
            refs.add(a.name() + "x");
            refs.add("x" + a.qualifiedName());
        });
        for (String ref : refs) {
            ClaimVerdict v = check(ref).verdict();
            assertThat(v).as(ref).isIn(ClaimVerdict.CONFIRMED, ClaimVerdict.SUBJECT_NOT_FOUND);
        }
    }

    @Test
    void aMalformedExistsIsNotRepresentableWithoutCandidates() {
        ClaimResult r = evaluator.evaluate(snapshot, registry(), null, new FactClaim(ClaimPredicate.EXISTS,
                ClaimReference.of("Patinet"), ClaimReference.of("x"), null, List.of(), null, null, null));
        assertThat(r.verdict()).isEqualTo(ClaimVerdict.NOT_REPRESENTABLE);
        assertThat(r.reason()).isEqualTo("exists does not take 'object'");
        assertThat(r.candidates()).isEmpty();
    }
}
