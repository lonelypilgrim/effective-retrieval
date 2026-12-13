package io.effective.retrieval.core.api.model.claims;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T039a) — the three claim enums, pinned in the module that OWNS them.
 *
 * <p><strong>Why this test lives here and not in core-runtime.</strong> Every behavioural test for
 * the claim surface sits in {@code retrieval-core-runtime}, exercising these enums transitively
 * through {@code ClaimEvaluator}. That leaves the vocabulary itself — the wire tokens other surfaces
 * serialize, and the classification predicates the verdict invariants are built on — asserted only
 * as a side effect of something else. A token rename would pass every runtime test that never
 * spells the token out. These are contract statements about the vocabulary, so they are pinned
 * against the vocabulary.
 */
class ClaimVocabularyTest {

    // ===== ClaimPredicate (FR-010): closed and versioned =====

    @Test
    void theVocabularyIsEightPredicatesAtVersionTwo() {
        // Feature 496 (FR-005): `exists` was added, so the version moved 1 -> 2 as 321's FR-010 requires.
        assertThat(ClaimPredicate.values()).hasSize(8);
        assertThat(ClaimPredicate.VOCABULARY_VERSION)
                .describedAs("adding a predicate MUST bump this; a caller observes the change rather "
                        + "than inferring it from a response that silently answers more than it used to")
                .isEqualTo(2);
    }

    @Test
    void everyPredicateTokenRoundTripsAndIsStable() {
        for (ClaimPredicate p : ClaimPredicate.values()) {
            assertThat(ClaimPredicate.fromToken(p.token())).contains(p);
        }
        // The tokens themselves, spelled out: this is the wire, and a rename must break here.
        assertThat(ClaimPredicate.HAS_KIND.token()).isEqualTo("has-kind");
        assertThat(ClaimPredicate.LINKS.token()).isEqualTo("links");
        assertThat(ClaimPredicate.LINKS_INBOUND.token()).isEqualTo("links-inbound");
        assertThat(ClaimPredicate.REACHES.token()).isEqualTo("reaches");
        assertThat(ClaimPredicate.DEPENDS_ONLY_ON.token()).isEqualTo("depends-only-on");
        assertThat(ClaimPredicate.NO_CYCLE.token()).isEqualTo("no-cycle");
        assertThat(ClaimPredicate.LIVES_IN_LAYER.token()).isEqualTo("lives-in-layer");
        assertThat(ClaimPredicate.EXISTS.token()).isEqualTo("exists");
    }

    @Test
    void existsIsAppendedLastSoEveryEarlierTokenKeepsItsPlace() {
        // Feature 496 (FR-005, research R6): the diagnostic lists the old tokens in their old order, then `exists`.
        assertThat(ClaimPredicate.acceptedTokens()).isEqualTo(
                "has-kind, links, links-inbound, reaches, depends-only-on, no-cycle, lives-in-layer, exists");
        assertThat(ClaimPredicate.EXISTS.takesObject()).isFalse();
        assertThat(ClaimPredicate.EXISTS.takesSingleEdgeType()).isFalse();
        assertThat(ClaimPredicate.EXISTS.takesEdgeTypeSet()).isFalse();
        assertThat(ClaimPredicate.EXISTS.isInherited()).isFalse();
    }

    @Test
    void tokenLookupNormalizesCaseAndWhitespaceButNeverGuesses() {
        assertThat(ClaimPredicate.fromToken("  HAS-KIND  ")).contains(ClaimPredicate.HAS_KIND);
        assertThat(ClaimPredicate.fromToken(null)).isEmpty();
        assertThat(ClaimPredicate.fromToken("")).isEmpty();
        assertThat(ClaimPredicate.fromToken("has_kind"))
                .describedAs("closed vocabulary: a near miss is REJECTED, never resolved to the "
                        + "nearest match — that is what makes the accepted-token diagnostic honest")
                .isEmpty();
        assertThat(ClaimPredicate.fromToken("covered-by-test"))
                .describedAs("deliberately absent from v1: it scored 0 of 3 decisive in the gate")
                .isEmpty();
    }

    @Test
    void theRejectionDiagnosticNamesEveryAcceptedToken() {
        String accepted = ClaimPredicate.acceptedTokens();
        for (ClaimPredicate p : ClaimPredicate.values()) {
            assertThat(accepted).contains(p.token());
        }
        assertThat(accepted).startsWith("has-kind, ").doesNotEndWith(", ");
    }

    @Test
    void edgeTypeArityIsExclusive() {
        // Singular and plural are never both accepted by one predicate: that exclusivity is what
        // lets FactClaim treat the wrong form as malformed rather than silently coercing it.
        for (ClaimPredicate p : ClaimPredicate.values()) {
            assertThat(p.takesSingleEdgeType() && p.takesEdgeTypeSet())
                    .describedAs("%s must not take both arities", p.token())
                    .isFalse();
        }
        assertThat(ClaimPredicate.LINKS.takesSingleEdgeType()).isTrue();
        assertThat(ClaimPredicate.LINKS_INBOUND.takesSingleEdgeType()).isTrue();
        assertThat(ClaimPredicate.REACHES.takesEdgeTypeSet())
                .describedAs("only a PATH filters a set of relations")
                .isTrue();
        assertThat(ClaimPredicate.REACHES.takesSingleEdgeType()).isFalse();
        assertThat(ClaimPredicate.HAS_KIND.takesEdgeTypeSet()).isFalse();
    }

    @Test
    void exactlyTheThreeFeature215PredicatesAreInherited() {
        assertThat(java.util.Arrays.stream(ClaimPredicate.values())
                .filter(ClaimPredicate::isInherited)
                .toList())
                .describedAs("FR-022: these three keep byte-identical semantics inside the review packet")
                .containsExactly(ClaimPredicate.DEPENDS_ONLY_ON, ClaimPredicate.NO_CYCLE,
                        ClaimPredicate.LIVES_IN_LAYER);
        assertThat(ClaimPredicate.LINKS.isInherited()).isFalse();
    }

    @Test
    void onlyPredicatesThatNameASecondThingTakeAnObject() {
        assertThat(ClaimPredicate.LINKS.takesObject()).isTrue();
        assertThat(ClaimPredicate.REACHES.takesObject()).isTrue();
        assertThat(ClaimPredicate.NO_CYCLE.takesObject()).isFalse();
        assertThat(ClaimPredicate.LINKS_INBOUND.takesObject())
                .describedAs("'something links INTO the subject' names no second thing")
                .isFalse();
    }

    // ===== ClaimVerdict (FR-011/FR-013) =====

    @Test
    void everyVerdictTokenRoundTripsAndIsStable() {
        for (ClaimVerdict v : ClaimVerdict.values()) {
            assertThat(ClaimVerdict.fromToken(v.token())).contains(v);
        }
        assertThat(ClaimVerdict.CONFIRMED.token()).isEqualTo("confirmed");
        assertThat(ClaimVerdict.REFUTED.token()).isEqualTo("refuted");
        assertThat(ClaimVerdict.NOT_IN_GRAPH.token()).isEqualTo("not-in-graph");
        assertThat(ClaimVerdict.SUBJECT_NOT_FOUND.token()).isEqualTo("subject-not-found");
        assertThat(ClaimVerdict.NOT_REPRESENTABLE.token()).isEqualTo("not-representable");
        assertThat(ClaimVerdict.BUDGET_PARTIAL.token()).isEqualTo("budget-partial");
    }

    @Test
    void verdictLookupNormalizesAndRejectsUnknowns() {
        assertThat(ClaimVerdict.fromToken(" NOT-IN-GRAPH ")).contains(ClaimVerdict.NOT_IN_GRAPH);
        assertThat(ClaimVerdict.fromToken(null)).isEmpty();
        assertThat(ClaimVerdict.fromToken("unknown")).isEmpty();
    }

    @Test
    void notInGraphIsTheOnlyVerdictThatCarriesAPosture() {
        // FR-013 is enforced in ClaimResult's constructor; this pins the predicate it is enforced
        // FROM, so the invariant cannot be widened by editing one enum method.
        for (ClaimVerdict v : ClaimVerdict.values()) {
            assertThat(v.requiresPosture())
                    .describedAs("%s", v.token())
                    .isEqualTo(v == ClaimVerdict.NOT_IN_GRAPH);
        }
    }

    @Test
    void subjectNotFoundIsDecisiveAndThatIsWorthTwentyOnePoints() {
        assertThat(ClaimVerdict.CONFIRMED.isDecisive()).isTrue();
        assertThat(ClaimVerdict.REFUTED.isDecisive()).isTrue();
        assertThat(ClaimVerdict.SUBJECT_NOT_FOUND.isDecisive())
                .describedAs("'what you named is not in this index' is actionable; folding it into "
                        + "undecided drops the measured decisive rate from 83.0% to 61.7%")
                .isTrue();
        assertThat(ClaimVerdict.NOT_IN_GRAPH.isDecisive())
                .describedAs("an absence under an OPEN posture settles nothing about the program")
                .isFalse();
        assertThat(ClaimVerdict.NOT_REPRESENTABLE.isDecisive()).isFalse();
        assertThat(ClaimVerdict.BUDGET_PARTIAL.isDecisive())
                .describedAs("a bounded search that stopped early is UNKNOWN, never a negative")
                .isFalse();
    }

    // ===== NegativeClaimPosture (FR-019) =====

    @Test
    void theUndeclaredDefaultIsOpen() {
        assertThat(NegativeClaimPosture.defaultPosture()).isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(NegativeClaimPosture.CLOSED.token()).isEqualTo("closed");
        assertThat(NegativeClaimPosture.OPEN.token()).isEqualTo("open");
    }

    @Test
    void mergeIsOpenWinsWhichIsTheInverseOfFeature268() {
        assertThat(NegativeClaimPosture.merge(NegativeClaimPosture.CLOSED, NegativeClaimPosture.CLOSED))
                .isEqualTo(NegativeClaimPosture.CLOSED);
        assertThat(NegativeClaimPosture.merge(NegativeClaimPosture.CLOSED, NegativeClaimPosture.OPEN))
                .describedAs("CLOSED is the stronger claim, so a co-declarer that declines it wins — "
                        + "copying 268's reportWhenDropped OR by analogy would let one plugin's "
                        + "completeness claim speak for another plugin's extractor")
                .isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(NegativeClaimPosture.merge(NegativeClaimPosture.OPEN, NegativeClaimPosture.CLOSED))
                .isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(NegativeClaimPosture.merge(NegativeClaimPosture.OPEN, NegativeClaimPosture.OPEN))
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void anEdgeTypeDeclaringNoPostureGetsOpenRatherThanAnError() {
        // The safe default is applied in the compact constructor, so a plugin that passes null
        // explicitly lands in the same place as one that uses the pre-321 constructor.
        assertThat(new EdgeTypeDeclaration("x", "", "varies", 1, false, null).negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(new EdgeTypeDeclaration("x", "", "varies", 1, false).negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(new EdgeTypeDeclaration("x", "", "varies", 1).negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(new EdgeTypeDeclaration("x", "", "EXACT", 1, false, NegativeClaimPosture.CLOSED)
                .negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.CLOSED);
    }
}
