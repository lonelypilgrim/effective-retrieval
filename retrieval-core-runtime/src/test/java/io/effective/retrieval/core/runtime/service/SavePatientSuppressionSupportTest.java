package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 366, Phase 5 (T062) - <b>H3's named-artifact half, settled on the PRODUCTION predicate.</b>
 *
 * <p>H3's frozen refutation R3 reads: <em>{@code hasQueryTokenSupport} is computable from an id
 * alone. If for {@code savePatient callers} the policy retains {@code mergePatients} (its simple
 * qualified name contributes the token {@code patient}), H3 cannot explain that row's disappearance
 * and is refuted for the named-artifact half of the observation; its effect on the count half must
 * then be settled separately, not assumed away.</em>
 *
 * <p>FR-032 pins how that is executed: call
 * {@link Bm25SuppressionPolicy#hasQueryTokenSupport(RankedResult, Set)} ({@code :344-357}) with
 * {@code tokens} obtained from the production
 * {@link Bm25SuppressionPolicy#distinctiveQueryTokens(String)} ({@code :316-320}) - the set
 * {@code applyWithoutRoleDemote} actually passes it at {@code :160}. <b>{@code issuedBm25Tokens} is
 * NOT this predicate's input.</b> It is published under FR-003 in {@code evidence/tokens.json} and
 * the policy never sees it; feeding it here would test a composition production never makes and must
 * not be recorded as R3's result. Nothing in this file reads it.
 *
 * <p>The <b>count</b> half of H3 is settled separately, exactly as the frozen refutation requires:
 * by the {@code includeFuzzyMatches} on/off pair carried on every 2x2 in
 * {@link SavePatientContractionReproductionTest} (FR-031).
 *
 * <p>The row's {@code name} and {@code qualifiedName} are <b>derived from the artifact id</b> the
 * committed probe records for {@code PatientServiceImpl#mergePatients(Patient,Patient)} - the
 * qualified name is that id without its {@code java.method:} prefix, and the simple name is its
 * method segment. <b>The probe records neither field</b> (its per-row payload is ids, ranks and
 * membership: {@code probe-*.json} → {@code rows[].ranks} / {@code rows[].membership}), and an
 * earlier version of this comment claimed it did. The derivation is sound and is what
 * {@code hasQueryTokenSupport} would see, but it is a derivation, not a transcription, and the
 * distinction is the whole point of a pack that refuses self-reports. Nothing else about the arms is
 * used, no index is opened, and no arm is re-run.
 */
class SavePatientSuppressionSupportTest {

    private static final String QUERY = "savePatient callers";

    private static final String MERGE_PATIENTS_QUALIFIED_NAME =
            "org.openmrs.api.impl.PatientServiceImpl#mergePatients(Patient,Patient)";
    private static final String MERGE_PATIENTS_NAME = "mergePatients";

    private final Bm25SuppressionPolicy policy = new Bm25SuppressionPolicy();

    private static RankedResult row(String name, String qualifiedName) {
        return new RankedResult("java.method:" + qualifiedName, "java.method:" + qualifiedName, name,
                qualifiedName, MatchPhase.BM25, 1, 0.5, List.of("searchableText"),
                "src/main/java/org/openmrs/api/impl/PatientServiceImpl.java", true,
                "Query-local BM25 text match", Confidence.HEURISTIC, List.of(), "java.method",
                "api", null, null, null, null, List.of(), 0);
    }

    @Test
    void theDistinctiveTokenSetThePolicyFeedsItselfIsExactlyTheseFour() {
        // :160 - the set applyWithoutRoleDemote passes to hasQueryTokenSupport. Asserted exactly, in
        // both directions, because it is the input that DECIDES the boolean below.
        assertThat(policy.distinctiveQueryTokens(QUERY))
                .containsExactlyInAnyOrder("savepatient", "save", "patient", "callers");
        // The generic-noise stop set removed nothing here: none of the four is a member of
        // Bm25SuppressionPolicy.GENERIC_TOKENS, so significant == distinctive for this query.
        assertThat(policy.significantQueryTokens(QUERY))
                .containsExactlyInAnyOrderElementsOf(policy.distinctiveQueryTokens(QUERY));
    }

    @Test
    void mergePatientsIsRETAINEDByTheProductionPredicateSoH3IsRefutedForTheNamedArtifactHalf() {
        Set<String> tokens = policy.distinctiveQueryTokens(QUERY);
        RankedResult mergePatients = row(MERGE_PATIENTS_NAME, MERGE_PATIENTS_QUALIFIED_NAME);

        assertThat(policy.hasQueryTokenSupport(mergePatients, tokens))
                .as("R3: the policy RETAINS mergePatients, so suppression cannot explain that row's "
                        + "disappearance from the identifier-aware served list, and H3 is RAN-REFUTED "
                        + "for the named-artifact half")
                .isTrue();
        // The kind clause is the other operand of the keep expression at :175-177; recorded so the
        // retention above is not mistaken for "this kind was never suppressible in the first place".
        assertThat(Bm25SuppressionPolicy.isSuppressibleKind("java.method"))
                .as("the row IS suppression-eligible, so its retention is the predicate's verdict and "
                        + "not an exemption")
                .isTrue();
    }

    @Test
    void theSupportingTokenIsPatientAndItComesFromTheDECLARINGTYPE() {
        // The exact token that decides it: `patient` and nothing else. Each of the other three is
        // withheld one at a time, and only `patient` keeps the row.
        RankedResult mergePatients = row(MERGE_PATIENTS_NAME, MERGE_PATIENTS_QUALIFIED_NAME);
        assertThat(policy.hasQueryTokenSupport(mergePatients, Set.of("patient"))).isTrue();
        assertThat(policy.hasQueryTokenSupport(mergePatients, Set.of("savepatient"))).isFalse();
        assertThat(policy.hasQueryTokenSupport(mergePatients, Set.of("save"))).isFalse();
        assertThat(policy.hasQueryTokenSupport(mergePatients, Set.of("callers"))).isFalse();
        assertThat(policy.hasQueryTokenSupport(mergePatients, Set.of("save", "callers", "savepatient")))
                .as("the three non-patient distinctive tokens together do NOT support the row")
                .isFalse();

        // The simpleQualifiedName derivation (:368-382), demonstrated through the public predicate
        // rather than asserted about a private method. `mergePatients` alone expands to
        // {mergepatients, merge, patients} - note `patients`, not `patient` - so the supporting token
        // can only have come from the DECLARING TYPE `PatientServiceImpl`.
        assertThat(policy.hasQueryTokenSupport(row(MERGE_PATIENTS_NAME, "mergePatients"),
                Set.of("patient")))
                .as("with the declaring type removed from the qualified name the row loses support, "
                        + "which is what makes `patient` reachable through :368-382 and nowhere else")
                .isFalse();
        // The package is excluded and the parameter list is dropped FIRST: a `patient` segment in
        // either must NOT grant support (that would be corpus-dependent, FR-008).
        assertThat(policy.hasQueryTokenSupport(
                row("mergeThings", "org.openmrs.patient.LedgerImpl#mergeThings(Patient,Patient)"),
                Set.of("patient")))
                .as("neither the package segment `patient` nor the parameter type `Patient` may grant "
                        + "support - only the simple declaring type and the member name do")
                .isFalse();
    }

    @Test
    void anAbsentOrEmptyInputFailsCLOSEDRatherThanFallingThrough() {
        // FR-014: the predicate must not answer `true` when what it reads goes missing. A support
        // check that says "supported" for a null row is a check that disables itself.
        assertThat(policy.hasQueryTokenSupport(null, policy.distinctiveQueryTokens(QUERY))).isFalse();
        assertThat(policy.hasQueryTokenSupport(
                row(MERGE_PATIENTS_NAME, MERGE_PATIENTS_QUALIFIED_NAME), Set.of())).isFalse();
        assertThat(policy.distinctiveQueryTokens("")).isEmpty();
    }
}
