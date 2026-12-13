package io.effective.retrieval.core.api.model.claims;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T039a / FR-013, FR-023, FR-024, FR-003) — the two invariants that make a claim result
 * interpretable in isolation, enforced in the constructor rather than left to callers.
 *
 * <p><strong>Posture present iff NOT_IN_GRAPH.</strong> A negative without its posture is exactly the
 * un-interpretable answer this feature exists to prevent: the reader cannot tell whether "no such
 * link" means "the program does not do this" or "nothing extracted it". Enforcing it in the record
 * means no future caller can construct that answer at all — including a caller written after this
 * feature merges, which is the only kind of enforcement that survives.
 *
 * <p><strong>Evidence is never empty.</strong> Every negative verdict takes the structural shape by
 * definition; an empty list would be indistinguishable from a bug that dropped the evidence.
 */
class ClaimResultInvariantsTest {

    private static final ClaimReference SUBJECT =
            ClaimReference.of("app.Svc").resolvedAs(ClaimReference.Resolution.EXACT, 1, "java.class:svc");
    private static final ClaimEvidence EV = ClaimEvidence.source("java-source", "src/Svc.java", 3, 9);
    private static final ClaimEvidence MARKER = ClaimEvidence.structural("absence has no source line");

    // ===== ClaimResult =====

    @Test
    void aResultRequiresItsClaimVerdictAndSubject() {
        assertThatThrownBy(() -> result(null, ClaimVerdict.CONFIRMED, null, List.of(EV)))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("claim");
        assertThatThrownBy(() -> new ClaimResult(claim(), null, null, List.of(), List.of(EV), "", SUBJECT,
                null))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("verdict");
        assertThatThrownBy(() -> new ClaimResult(claim(), ClaimVerdict.CONFIRMED, null, List.of(),
                List.of(EV), "", null, null))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("subject");
    }

    @Test
    void notInGraphWithoutAPostureIsUnconstructable() {
        assertThatThrownBy(() -> result(claim(), ClaimVerdict.NOT_IN_GRAPH, null, List.of(MARKER)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("FR-013")
                .hasMessageContaining("must carry a negative-claim posture");
    }

    @Test
    void aPostureOnAnyOtherVerdictIsUnconstructable() {
        // Posture answers "does absence mean anything?". On a CONFIRMED there is no absence, so a
        // posture there is noise a reader would reasonably try to interpret.
        for (ClaimVerdict v : ClaimVerdict.values()) {
            if (v == ClaimVerdict.NOT_IN_GRAPH) {
                continue;
            }
            assertThatThrownBy(() -> result(claim(), v, NegativeClaimPosture.OPEN, List.of(EV)))
                    .describedAs("%s must not carry a posture", v.token())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("posture is only meaningful on not-in-graph");
        }
    }

    @Test
    void notInGraphWithItsPostureIsTheOneAcceptedNegativeShape() {
        ClaimResult open = result(claim(), ClaimVerdict.NOT_IN_GRAPH, NegativeClaimPosture.OPEN,
                List.of(MARKER));
        assertThat(open.posture()).isEqualTo(NegativeClaimPosture.OPEN);
        ClaimResult closed = result(claim(), ClaimVerdict.NOT_IN_GRAPH, NegativeClaimPosture.CLOSED,
                List.of(MARKER));
        assertThat(closed.posture()).isEqualTo(NegativeClaimPosture.CLOSED);
    }

    @Test
    void aResultWithNoEvidenceIsUnconstructable() {
        assertThatThrownBy(() -> result(claim(), ClaimVerdict.CONFIRMED, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("FR-023")
                .hasMessageContaining("indistinguishable from a bug");
        assertThatThrownBy(() -> result(claim(), ClaimVerdict.CONFIRMED, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("FR-023");
    }

    @Test
    void evidenceIsCappedAtThree() {
        assertThat(result(claim(), ClaimVerdict.CONFIRMED, null, List.of(EV, EV, EV)).evidence())
                .hasSize(FactClaim.MAX_EVIDENCE_PER_RESULT);
        assertThatThrownBy(() -> result(claim(), ClaimVerdict.CONFIRMED, null, List.of(EV, EV, EV, EV)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at most 3 evidence items (was 4)");
    }

    @Test
    void witnessesAndEvidenceAreDifferentThingsAndBothAreImmutable() {
        // A witness is WHAT made the verdict (an offending FQN, a cycle path); evidence is WHERE to
        // look. Feature 215's ClaimCheck.evidence is a witness list in everything but name, which is
        // why the legacy adapter maps witnesses — not evidence — onto it.
        ClaimResult r = new ClaimResult(claim(), ClaimVerdict.REFUTED, null, List.of("app.web.Http"),
                List.of(EV), "1 dependency outside app.api", SUBJECT, null);
        assertThat(r.witnesses()).containsExactly("app.web.Http");
        assertThat(r.evidence()).containsExactly(EV);
        assertThatThrownBy(() -> r.witnesses().add("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> r.evidence().add(EV)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void absentWitnessesAndReasonCanonicalizeRatherThanStayingNull() {
        ClaimResult r = new ClaimResult(claim(), ClaimVerdict.CONFIRMED, null, null, List.of(EV), null,
                SUBJECT, null);
        assertThat(r.witnesses()).isEmpty();
        assertThat(r.reason()).isEmpty();
    }

    // ===== ClaimBatchResult (FR-003/FR-024) =====

    @Test
    void theRollupAlwaysCarriesAllSixKeysIncludingZeros() {
        ClaimBatchResult batch = batch(List.of(), Map.of(), 0);
        assertThat(batch.rollup())
                .describedAs("a caller must never have to distinguish 'no refutations' from "
                        + "'the key is missing'")
                .containsOnlyKeys(ClaimVerdict.values());
        assertThat(batch.rollup().values()).allMatch(n -> n == 0);
        assertThat(batch.rollup().keySet())
                .describedAs("declaration order, so the serialized batch is byte-stable")
                .containsExactly(ClaimVerdict.values());
    }

    @Test
    void aPartialRollupIsCompletedWithoutLosingTheGivenCounts() {
        ClaimBatchResult batch = batch(List.of(), Map.of(ClaimVerdict.REFUTED, 2), 0);
        assertThat(batch.rollup().get(ClaimVerdict.REFUTED)).isEqualTo(2);
        assertThat(batch.rollup().get(ClaimVerdict.CONFIRMED)).isZero();
    }

    @Test
    void theRollupIsUnmodifiable() {
        assertThatThrownBy(() -> batch(List.of(), Map.of(), 0).rollup().put(ClaimVerdict.CONFIRMED, 9))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rollupOfCountsEveryResultIncludingDuplicates() {
        ClaimResult confirmed = result(claim(), ClaimVerdict.CONFIRMED, null, List.of(EV));
        ClaimResult refuted = result(claim(), ClaimVerdict.REFUTED, null, List.of(EV));
        Map<ClaimVerdict, Integer> counts =
                ClaimBatchResult.rollupOf(List.of(confirmed, confirmed, refuted));
        assertThat(counts).containsEntry(ClaimVerdict.CONFIRMED, 2)
                .containsEntry(ClaimVerdict.REFUTED, 1);
        assertThatThrownBy(() -> ClaimBatchResult.rollupOf(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void hasRefutationIsTheOneLineAnswerAVerifyPhaseReads() {
        assertThat(batch(List.of(), Map.of(ClaimVerdict.REFUTED, 1), 0).hasRefutation()).isTrue();
        assertThat(batch(List.of(), Map.of(ClaimVerdict.NOT_IN_GRAPH, 5), 0).hasRefutation())
                .describedAs("an absence is not a contradiction; a phase that fails on NOT_IN_GRAPH "
                        + "fails on every open-posture relation in the graph")
                .isFalse();
        assertThat(batch(List.of(), Map.of(), 0).hasRefutation()).isFalse();
    }

    @Test
    void theMandatoryCaveatIsAppliedWhenAbsentAndKeptWhenGiven() {
        assertThat(batch(List.of(), Map.of(), 0).caveat()).isEqualTo(ClaimBatchResult.MANDATORY_CAVEAT);
        assertThat(ClaimBatchResult.MANDATORY_CAVEAT)
                .describedAs("FR-024: the caveat must say what an open-posture absence does NOT mean")
                .contains("never that it does not occur in the program");
        ClaimBatchResult withBlank = new ClaimBatchResult(List.of(), Map.of(), 0, 1, "FRESH", "g",
                List.of(), "   ");
        assertThat(withBlank.caveat()).isEqualTo(ClaimBatchResult.MANDATORY_CAVEAT);
        ClaimBatchResult withOwn = new ClaimBatchResult(List.of(), Map.of(), 0, 1, "FRESH", "g",
                List.of(), "caller supplied");
        assertThat(withOwn.caveat()).isEqualTo("caller supplied");
    }

    @Test
    void aNegativeOmittedCountIsRejectedAndTheListsAreDefensivelyCopied() {
        assertThatThrownBy(() -> batch(List.of(), Map.of(), -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("omittedCount must be >= 0");
        ClaimBatchResult b = new ClaimBatchResult(null, null, 7, 1, "FRESH", "g", null, null);
        assertThat(b.results()).isEmpty();
        assertThat(b.diagnostics()).isEmpty();
        assertThat(b.omittedCount())
                .describedAs("exact, never a silent drop")
                .isEqualTo(7);
    }

    // ===== Feature 496 (T005; plan D1): witnessPath and candidates =====

    private static final WitnessHop HOP = new WitnessHop("java.class:a", "java.class:b", "calls", EV);
    private static final ClaimCandidate CAND = new ClaimCandidate("java.class:svc", "app.Svc", "java.class", 1);

    @Test
    void theEightArgumentConstructorCarriesNoPathAndNoCandidates() {
        ClaimResult r = result(claim(), ClaimVerdict.CONFIRMED, null, List.of(EV));
        assertThat(r.witnessPath()).isNull();
        assertThat(r.candidates()).isEmpty();
        assertThat(r).isEqualTo(result(claim(), ClaimVerdict.CONFIRMED, null, List.of(EV)));
        assertThat(r.hashCode()).isEqualTo(result(claim(), ClaimVerdict.CONFIRMED, null, List.of(EV)).hashCode());
    }

    @Test
    void aWitnessPathIsAcceptedOnlyOnAConfirmedReaches() {
        ClaimResult confirmed = reachesResult(ClaimVerdict.CONFIRMED, null).withWitnessPath(List.of(HOP, HOP));
        assertThat(confirmed.witnessPath()).containsExactly(HOP, HOP);
        assertThat(reachesResult(ClaimVerdict.CONFIRMED, null).withWitnessPath(List.of()).witnessPath()).isEmpty();
        assertThatThrownBy(() -> reachesResult(ClaimVerdict.NOT_IN_GRAPH, NegativeClaimPosture.OPEN)
                .withWitnessPath(List.of(HOP)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("496 FR-001: witnessPath is only carried by a confirmed reaches, not not-in-graph reaches");
        assertThatThrownBy(() -> result(claim(), ClaimVerdict.CONFIRMED, null, List.of(EV))
                .withWitnessPath(List.of(HOP)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("496 FR-001: witnessPath is only carried by a confirmed reaches, not confirmed no-cycle");
    }

    @Test
    void aWitnessPathLongerThanTheHopCeilingIsUnconstructable() {
        List<WitnessHop> ten = java.util.Collections.nCopies(FactClaim.MAX_HOPS_CEILING, HOP);
        assertThat(reachesResult(ClaimVerdict.CONFIRMED, null).withWitnessPath(ten).witnessPath()).hasSize(10);
        List<WitnessHop> eleven = java.util.Collections.nCopies(FactClaim.MAX_HOPS_CEILING + 1, HOP);
        assertThatThrownBy(() -> reachesResult(ClaimVerdict.CONFIRMED, null).withWitnessPath(eleven))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("496 FR-011: witnessPath has at most 10 hops (was 11)");
    }

    @Test
    void theWitnessPathIsCopiedAndNullHopsAreRejected() {
        List<WitnessHop> mutable = new java.util.ArrayList<>(List.of(HOP));
        ClaimResult r = reachesResult(ClaimVerdict.CONFIRMED, null).withWitnessPath(mutable);
        mutable.add(HOP);
        assertThat(r.witnessPath()).hasSize(1);
        assertThatThrownBy(() -> r.witnessPath().add(HOP)).isInstanceOf(UnsupportedOperationException.class);
        List<WitnessHop> withNull = new java.util.ArrayList<>();
        withNull.add(null);
        assertThatThrownBy(() -> reachesResult(ClaimVerdict.CONFIRMED, null).withWitnessPath(withNull))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void candidatesAreAcceptedOnlyOnSubjectNotFound() {
        ClaimResult notFound = result(claim(), ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(MARKER))
                .withCandidates(List.of(CAND));
        assertThat(notFound.candidates()).containsExactly(CAND);
        assertThat(result(claim(), ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(MARKER)).withCandidates(null)
                .candidates()).isEmpty();
        for (ClaimVerdict v : ClaimVerdict.values()) {
            if (v == ClaimVerdict.SUBJECT_NOT_FOUND) {
                continue;
            }
            NegativeClaimPosture posture = v == ClaimVerdict.NOT_IN_GRAPH ? NegativeClaimPosture.OPEN : null;
            assertThatThrownBy(() -> result(claim(), v, posture, List.of(MARKER)).withCandidates(List.of(CAND)))
                    .describedAs(v.token())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("496 FR-007: candidates are only carried by subject-not-found, not " + v.token());
        }
    }

    @Test
    void candidatesAreBoundedAndDistinct() {
        ClaimResult base = result(claim(), ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(MARKER));
        List<ClaimCandidate> three = List.of(cand("a"), cand("b"), cand("c"));
        assertThat(base.withCandidates(three).candidates()).containsExactlyElementsOf(three);
        assertThat(FactClaim.MAX_CANDIDATES).isEqualTo(3);
        assertThatThrownBy(() -> base.withCandidates(List.of(cand("a"), cand("b"), cand("c"), cand("d"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("496 FR-007: at most 3 candidates (was 4)");
        assertThatThrownBy(() -> base.withCandidates(List.of(cand("a"), cand("a"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("496 FR-008: candidate ids are distinct (a repeats)");
    }

    @Test
    void withCopiesKeepEveryOtherComponent() {
        ClaimResult base = reachesResult(ClaimVerdict.CONFIRMED, null);
        ClaimResult withPath = base.withWitnessPath(List.of(HOP));
        assertThat(withPath).usingRecursiveComparison().ignoringFields("witnessPath").isEqualTo(base);
        assertThat(withPath).isNotEqualTo(base);
        ClaimResult nf = result(claim(), ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(MARKER));
        ClaimResult withCands = nf.withCandidates(List.of(CAND));
        assertThat(withCands).usingRecursiveComparison().ignoringFields("candidates").isEqualTo(nf);
        assertThat(withCands).isNotEqualTo(nf);
    }

    private static ClaimCandidate cand(String id) {
        return new ClaimCandidate(id, id, "k", 1);
    }

    private static ClaimResult reachesResult(ClaimVerdict verdict, NegativeClaimPosture posture) {
        FactClaim reaches = new FactClaim(ClaimPredicate.REACHES, ClaimReference.of("app.Svc"),
                ClaimReference.of("app.Repo"), null, List.of(), null, "", null);
        return new ClaimResult(reaches, verdict, posture, List.of(), List.of(EV), "", SUBJECT, null);
    }

    // ===== helpers =====

    private static FactClaim claim() {
        return new FactClaim(ClaimPredicate.NO_CYCLE, ClaimReference.of("app.Svc"), null, null,
                List.of(), null, "", null);
    }

    private static ClaimResult result(FactClaim claim, ClaimVerdict verdict, NegativeClaimPosture posture,
                                      List<ClaimEvidence> evidence) {
        return new ClaimResult(claim, verdict, posture, List.of(), evidence, "", SUBJECT, null);
    }

    private static ClaimBatchResult batch(List<ClaimResult> results, Map<ClaimVerdict, Integer> rollup,
                                          int omitted) {
        return new ClaimBatchResult(results, rollup, omitted, ClaimPredicate.VOCABULARY_VERSION, "FRESH",
                "gen-1", List.of(), null);
    }
}
