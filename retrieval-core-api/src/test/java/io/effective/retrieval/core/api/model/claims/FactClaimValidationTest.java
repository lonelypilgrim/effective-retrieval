package io.effective.retrieval.core.api.model.claims;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T039a / RC-003, FR-008) — {@link FactClaim}'s input contract, pinned in the module
 * that owns it.
 *
 * <p><strong>The rule under test is "reject, never coerce".</strong> Passing the plural edge-type
 * form to a single-relation predicate, or the singular form to {@code reaches}, means the caller
 * asserted something different from what they wrote. Silently coercing it would answer a question
 * nobody asked and report the answer as if it were theirs. Every arity rule below therefore returns
 * a diagnostic naming the field the caller should have used.
 *
 * <p>{@link FactClaim#validationError()} is the whole reason this surface can promise "malformed
 * input is a per-claim diagnostic, never a batch failure" — so each of its rules gets a case, and
 * so does the well-formed shape for each predicate.
 */
class FactClaimValidationTest {

    private static final ClaimReference SUBJECT = ClaimReference.of("app.Svc");
    private static final ClaimReference OBJECT = ClaimReference.of("public.visit");

    // ===== canonicalization in the compact constructor =====

    @Test
    void aClaimRequiresAPredicateAndASubject() {
        assertThatThrownBy(() -> claim(null, SUBJECT, null, null, List.of(), null, "", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("predicate");
        assertThatThrownBy(() -> claim(ClaimPredicate.NO_CYCLE, null, null, null, List.of(), null, "", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("subject");
    }

    @Test
    void absentAndBlankOptionalFieldsCanonicalizeToOneShape() {
        // "  " and null must not be two different states downstream: an evaluator that has to ask
        // "blank or absent?" will eventually get it wrong in one of the two places it asks.
        FactClaim blanks = claim(ClaimPredicate.NO_CYCLE, SUBJECT, null, "   ", null, "  ", null, null);
        assertThat(blanks.edgeType()).isNull();
        assertThat(blanks.kind()).isNull();
        assertThat(blanks.edgeTypes()).isEmpty();
        assertThat(blanks.value()).isEmpty();

        FactClaim trimmed = claim(ClaimPredicate.HAS_KIND, SUBJECT, null, null, List.of(),
                "  db.table  ", "  api  ", null);
        assertThat(trimmed.kind()).isEqualTo("db.table");
        assertThat(trimmed.value()).isEqualTo("api");
    }

    @Test
    void theEdgeTypeSetIsDefensivelyCopied() {
        List<String> mutable = new java.util.ArrayList<>(List.of("calls"));
        FactClaim c = claim(ClaimPredicate.REACHES, SUBJECT, OBJECT, null, mutable, null, "", null);
        mutable.add("writes");
        assertThat(c.edgeTypes()).containsExactly("calls");
        assertThatThrownBy(() -> c.edgeTypes().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    // ===== hop bound (FR-008) =====

    @Test
    void anAbsentHopBoundTakesTheDefaultAndAStatedOneIsHonoured() {
        assertThat(claim(ClaimPredicate.REACHES, SUBJECT, OBJECT, null, List.of(), null, "", null)
                .effectiveMaxHops())
                .isEqualTo(FactClaim.DEFAULT_MAX_HOPS);
        assertThat(claim(ClaimPredicate.REACHES, SUBJECT, OBJECT, null, List.of(), null, "", 2)
                .effectiveMaxHops())
                .isEqualTo(2);
    }

    @Test
    void anOutOfRangeHopBoundIsMalformedRatherThanSilentlyClamped() {
        // A clamp answers a 10-hop question when the caller asked for 40 and then reports the answer
        // as if it were the one they asked for. The ceiling is a rejection, not a ceiling function.
        assertThat(reasonFor(ClaimPredicate.REACHES, SUBJECT, OBJECT, null, List.of(), null, "", 0))
                .contains("maxHops must be between 1 and " + FactClaim.MAX_HOPS_CEILING);
        assertThat(reasonFor(ClaimPredicate.REACHES, SUBJECT, OBJECT, null, List.of(), null, "",
                FactClaim.MAX_HOPS_CEILING + 1))
                .contains("never silently clamped");
        assertThat(errorFor(ClaimPredicate.REACHES, SUBJECT, OBJECT, null, List.of(), null, "",
                FactClaim.MAX_HOPS_CEILING))
                .describedAs("the ceiling itself is accepted")
                .isEmpty();
    }

    @Test
    void onlyAPathPredicateTakesAHopBound() {
        assertThat(reasonFor(ClaimPredicate.LINKS, SUBJECT, OBJECT, "calls", List.of(), null, "", 3))
                .isEqualTo("links does not take 'maxHops'");
    }

    // ===== arity rules =====

    @Test
    void aPredicateNamingASecondThingRequiresAnObject() {
        assertThat(reasonFor(ClaimPredicate.LINKS, SUBJECT, null, "calls", List.of(), null, "", null))
                .isEqualTo("links requires an object reference");
        assertThat(reasonFor(ClaimPredicate.REACHES, SUBJECT, null, null, List.of(), null, "", null))
                .isEqualTo("reaches requires an object reference");
    }

    @Test
    void hasKindNamesItsSecondThingAsAKindNotAnObject() {
        // has-kind reports takesObject() == true (the kind IS its second argument) but is excluded
        // from the object rule by name. That exclusion is load-bearing: requiring both would make
        // every kind assertion carry a redundant reference to itself.
        assertThat(errorFor(ClaimPredicate.HAS_KIND, SUBJECT, null, null, List.of(), "db.table", "", null))
                .isEmpty();
        assertThat(reasonFor(ClaimPredicate.HAS_KIND, SUBJECT, null, null, List.of(), null, "", null))
                .isEqualTo("has-kind requires 'kind'");
    }

    @Test
    void aPredicateNamingNoSecondThingNeedsNoObject() {
        assertThat(errorFor(ClaimPredicate.NO_CYCLE, SUBJECT, null, null, List.of(), null, "", null))
                .isEmpty();
        assertThat(errorFor(ClaimPredicate.LINKS_INBOUND, SUBJECT, null, "calls", List.of(), null, "", null))
                .describedAs("'something links INTO the subject' is complete without an object")
                .isEmpty();
    }

    @Test
    void aSingleRelationPredicateRequiresExactlyThatRelation() {
        assertThat(reasonFor(ClaimPredicate.LINKS, SUBJECT, OBJECT, null, List.of(), null, "", null))
                .isEqualTo("links requires 'edgeType' (exactly one relation)");
        assertThat(reasonFor(ClaimPredicate.LINKS_INBOUND, SUBJECT, null, null, List.of(), null, "", null))
                .isEqualTo("links-inbound requires 'edgeType' (exactly one relation)");
    }

    @Test
    void theWrongEdgeTypeArityNamesTheFieldTheCallerShouldHaveUsed() {
        // reaches given the singular form -> pointed at the plural
        assertThat(reasonFor(ClaimPredicate.REACHES, SUBJECT, OBJECT, "calls", List.of(), null, "", null))
                .isEqualTo("reaches does not take 'edgeType'; use 'edgeTypes' (a set)");
        // a predicate that takes NEITHER form gets no misleading suggestion
        assertThat(reasonFor(ClaimPredicate.HAS_KIND, SUBJECT, null, "calls", List.of(), "db.table", "", null))
                .isEqualTo("has-kind does not take 'edgeType'");
        // links given the plural form -> pointed at the singular
        assertThat(reasonFor(ClaimPredicate.LINKS, SUBJECT, OBJECT, "calls", List.of("calls"), null, "", null))
                .isEqualTo("links does not take 'edgeTypes'; use 'edgeType' (exactly one)");
        assertThat(reasonFor(ClaimPredicate.HAS_KIND, SUBJECT, null, null, List.of("calls"), "db.table", "",
                null))
                .isEqualTo("has-kind does not take 'edgeTypes'");
    }

    @Test
    void theTwoValueBearingInheritedPredicatesRequireTheirValue() {
        assertThat(reasonFor(ClaimPredicate.DEPENDS_ONLY_ON, SUBJECT, null, null, List.of(), null, "  ",
                null))
                .isEqualTo("depends-only-on requires a non-empty 'value'");
        assertThat(reasonFor(ClaimPredicate.LIVES_IN_LAYER, SUBJECT, null, null, List.of(), null, null,
                null))
                .isEqualTo("lives-in-layer requires a non-empty 'value'");
        assertThat(errorFor(ClaimPredicate.NO_CYCLE, SUBJECT, null, null, List.of(), null, "", null))
                .describedAs("no-cycle carries no value of its own")
                .isEmpty();
    }

    @Test
    void aWellFormedClaimOfEveryPredicateValidates() {
        assertThat(errorFor(ClaimPredicate.HAS_KIND, SUBJECT, null, null, List.of(), "db.table", "", null))
                .isEmpty();
        assertThat(errorFor(ClaimPredicate.LINKS, SUBJECT, OBJECT, "writes", List.of(), null, "", null))
                .isEmpty();
        assertThat(errorFor(ClaimPredicate.LINKS_INBOUND, SUBJECT, null, "tests", List.of(), null, "", null))
                .isEmpty();
        assertThat(errorFor(ClaimPredicate.REACHES, SUBJECT, OBJECT, null, List.of("calls", "writes"), null,
                "", 3))
                .isEmpty();
        assertThat(errorFor(ClaimPredicate.REACHES, SUBJECT, OBJECT, null, List.of(), null, "", null))
                .describedAs("an empty relation set means 'all followed types', not a malformed claim")
                .isEmpty();
        assertThat(errorFor(ClaimPredicate.DEPENDS_ONLY_ON, SUBJECT, null, null, List.of(), null, "app.api",
                null))
                .isEmpty();
        assertThat(errorFor(ClaimPredicate.NO_CYCLE, SUBJECT, null, null, List.of(), null, "", null))
                .isEmpty();
        assertThat(errorFor(ClaimPredicate.LIVES_IN_LAYER, SUBJECT, null, null, List.of(), null, "api", null))
                .isEmpty();
    }

    // ===== the caps (FR-002/FR-023) =====

    @Test
    void theAcceptedCapIsFarAboveTheEvaluatedCapOnPurpose() {
        assertThat(FactClaim.MAX_CLAIMS_ACCEPTED)
                .describedAs("an input bound equal to the evaluation cap rejects an over-cap batch at "
                        + "validation, making the omitted-count path unreachable on that surface — a "
                        + "parity test that passes while the surfaces genuinely differ (feature 215's "
                        + "schema has exactly that defect)")
                .isGreaterThan(FactClaim.MAX_CLAIMS_EVALUATED);
        assertThat(FactClaim.MAX_CLAIMS_EVALUATED).isEqualTo(50);
        assertThat(FactClaim.MAX_CLAIMS_ACCEPTED).isEqualTo(500);
        assertThat(FactClaim.MAX_EVIDENCE_PER_RESULT).isEqualTo(3);
        assertThat(FactClaim.REACHES_NODE_BUDGET).isEqualTo(50_000);
    }

    // ===== helpers =====

    // ===== Feature 496 (T012; FR-004): exists takes a subject and nothing else =====

    @Test
    void aBareExistsClaimIsWellFormedWithOrWithoutAKindHint() {
        assertThat(claim(ClaimPredicate.EXISTS, SUBJECT, null, null, List.of(), null, "", null).validationError())
                .isEmpty();
        assertThat(claim(ClaimPredicate.EXISTS, ClaimReference.of("app.Svc", "java.class"), null, null, List.of(),
                null, null, null).validationError()).isEmpty();
    }

    @Test
    void everyOtherFieldOnExistsIsMalformedAndNamed() {
        assertThat(claim(ClaimPredicate.EXISTS, SUBJECT, OBJECT, null, List.of(), null, "", null).validationError())
                .contains("exists does not take 'object'");
        assertThat(claim(ClaimPredicate.EXISTS, SUBJECT, null, null, List.of(), "java.class", "", null)
                .validationError())
                .contains("exists does not take 'kind'; put a kind hint on the subject reference");
        assertThat(claim(ClaimPredicate.EXISTS, SUBJECT, null, null, List.of(), null, "x", null).validationError())
                .contains("exists does not take 'value'");
        assertThat(claim(ClaimPredicate.EXISTS, SUBJECT, null, "calls", List.of(), null, "", null).validationError())
                .contains("exists does not take 'edgeType'");
        assertThat(claim(ClaimPredicate.EXISTS, SUBJECT, null, null, List.of("calls"), null, "", null)
                .validationError()).contains("exists does not take 'edgeTypes'");
        assertThat(claim(ClaimPredicate.EXISTS, SUBJECT, null, null, List.of(), null, "", 3).validationError())
                .contains("exists does not take 'maxHops'");
    }

    @Test
    void theExistsRulesDoNotReachAnyOtherPredicate() {
        // FR-003: an object on no-cycle, or a value on has-kind, was accepted before 496 and still is.
        assertThat(claim(ClaimPredicate.NO_CYCLE, SUBJECT, OBJECT, null, List.of(), null, "", null).validationError())
                .isEmpty();
        assertThat(claim(ClaimPredicate.HAS_KIND, SUBJECT, null, null, List.of(), "java.class", "x", null)
                .validationError()).isEmpty();
    }

    private static FactClaim claim(ClaimPredicate predicate, ClaimReference subject, ClaimReference object,
                                   String edgeType, List<String> edgeTypes, String kind, String value,
                                   Integer maxHops) {
        return new FactClaim(predicate, subject, object, edgeType, edgeTypes, kind, value, maxHops);
    }

    private static java.util.Optional<String> errorFor(ClaimPredicate predicate, ClaimReference subject,
                                                       ClaimReference object, String edgeType,
                                                       List<String> edgeTypes, String kind, String value,
                                                       Integer maxHops) {
        return claim(predicate, subject, object, edgeType, edgeTypes, kind, value, maxHops)
                .validationError();
    }

    private static String reasonFor(ClaimPredicate predicate, ClaimReference subject, ClaimReference object,
                                    String edgeType, List<String> edgeTypes, String kind, String value,
                                    Integer maxHops) {
        return errorFor(predicate, subject, object, edgeType, edgeTypes, kind, value, maxHops)
                .orElseThrow(() -> new AssertionError("expected a validation error, got a well-formed claim"));
    }
}
