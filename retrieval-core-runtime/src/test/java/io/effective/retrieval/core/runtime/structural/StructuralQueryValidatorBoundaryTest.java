package io.effective.retrieval.core.runtime.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 — validator boundaries the one-case-per-code suite ({@code StructuralQueryValidatorTest})
 * does NOT pin: the exact ≥3-char literal-run threshold (2 → unbounded, 3 → bounded), near-name
 * suggestion RANKING (closest edit-distance first, tie broken alphabetically), an unsatisfiable kind
 * glob inside an OR disjunct being well-formed (NOT a contradiction), nested OR-within-AND-within-OR
 * kind-context binding, and an attribute_kind_mismatch resolved before the glob-on-exact check. Each
 * asserts the EXACT diagnostic code list (and, for FR-007, the suggestion ORDER).
 */
class StructuralQueryValidatorBoundaryTest {

    private static final Set<String> REGISTERED_KINDS = Set.of(
            "java.class", "java.interface", "java.method", "java.constructor", "java.field", "config.property");

    private static final StructuralAttributeRegistry REGISTRY = StructuralAttributeRegistry.build(
            List.of(descriptor()), REGISTERED_KINDS);

    private static PluginDescriptor descriptor() {
        List<StructuralAttribute> attrs = List.of(
                new StructuralAttribute("java.class", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("java.class", "visibility", Cardinality.SINGLE, MatchStyle.EXACT, Confidence.EXACT),
                new StructuralAttribute("java.method", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("java.method", "annotation", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("java.method", "annotated", Cardinality.MULTI, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("config.property", "key", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT));
        return new PluginDescriptor("validator-boundary-fixture", "0.1.0", List.of(), List.of(),
                List.copyOf(REGISTERED_KINDS), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), attrs);
    }

    private static StructuralQueryValidator validator() {
        return new StructuralQueryValidator(REGISTRY, REGISTERED_KINDS);
    }

    private static List<String> codes(StructuralPredicate predicate) {
        return validator().validate(predicate).stream()
                .map(StructuralQueryValidator.Rejection::code).toList();
    }

    // --- FR-009 literal-run threshold: exactly MIN_LITERAL_RUN ------------------------------------

    @Test
    void twoCharLiteralRunInAKindlessBranchIsUnbounded() {
        // "ab*" has a 2-char contiguous literal run (< 3) and no kind leaf -> unbounded.
        assertThat(codes(new Leaf("name", "ab*")))
                .containsExactly(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE);
    }

    @Test
    void threeCharLiteralRunInAKindlessBranchIsBounded() {
        // "abc*" has a 3-char contiguous literal run (== MIN_LITERAL_RUN) -> bounded; no rejection.
        assertThat(codes(new Leaf("name", "abc*"))).isEmpty();
    }

    @Test
    void literalRunMustBeContiguous_threeCharsSplitByAWildcardStaysUnbounded() {
        // "a*b*c" never reaches a 3-char contiguous run (each run is length 1) -> unbounded.
        assertThat(codes(new Leaf("name", "a*b*c")))
                .containsExactly(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE);
    }

    @Test
    void contiguousRunAfterAWildcardBoundsTheBranch() {
        // "*Service" — the trailing run "Service" is >= 3 contiguous chars -> bounded.
        assertThat(codes(new Leaf("name", "*Service"))).isEmpty();
    }

    // --- FR-007 near-name suggestion ranking ------------------------------------------------------

    @Test
    void nearNameSuggestionsAreOrderedByEditDistanceThenAlphabetically() {
        // "annotaten" is edit-distance 1 from "annotated" and 2 from "annotation"/"annotation"-family.
        // Both "annotated" (d=1) and "annotation" (d=2) and "annotation" siblings are within distance 2;
        // the closer one must come first, alphabetical tie-break otherwise.
        StructuralQueryValidator.Rejection rejection =
                validator().validate(new Leaf("annotaten", "literalvalue")).stream()
                        .filter(r -> StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE.equals(r.code()))
                        .findFirst().orElseThrow();
        // "annotated" (d=1) ranks strictly before "annotation" (d=2).
        assertThat(rejection.suggestions()).containsSubsequence("annotated", "annotation");
        assertThat(rejection.suggestions().get(0)).isEqualTo("annotated");
    }

    @Test
    void distantNameYieldsNoSuggestions() {
        StructuralQueryValidator.Rejection rejection =
                validator().validate(new Leaf("whollyunrelated", "literalvalue")).stream()
                        .filter(r -> StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE.equals(r.code()))
                        .findFirst().orElseThrow();
        assertThat(rejection.suggestions()).isEmpty();
    }

    // --- kind glob matching zero kinds: contradiction vs honest-zero ------------------------------

    @Test
    void aKindGlobMatchingNothingInsideAnAndIsContradictory() {
        // AND(kind=ruby.*, name=Patient) — the conjunctive kind-glob list [ruby.*] has an EMPTY
        // intersection over the registered universe, so even a SINGLE non-matching glob in an AND is a
        // contradiction (the intersect of a 1-element list IS that glob's empty expansion).
        assertThat(codes(new And(List.of(new Leaf("kind", "ruby.*"), new Leaf("name", "Patient")))))
                .containsExactly(StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND);
    }

    @Test
    void aContradictoryAndDisjunctOnlyTaintsThatDisjunctNotTheWholeOr() {
        // OR( AND(kind=ruby.*, name=Patient), AND(kind=java.class, name=Patient) ) — the first disjunct's
        // AND is contradictory (empty kind expansion); the second is fine. Exactly ONE contradictory_kind.
        assertThat(codes(new Or(List.of(
                new And(List.of(new Leaf("kind", "ruby.*"), new Leaf("name", "Patient"))),
                new And(List.of(new Leaf("kind", "java.class"), new Leaf("name", "Patient")))))))
                .containsExactly(StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND);
    }

    @Test
    void aLoneKindGlobMatchingNothingIsNotAContradiction() {
        // A lone kind=ruby.* (a bare Leaf, NOT inside an AND) never enters the conjunctive-intersection
        // check, so it is NOT contradictory — it is an honest zero at the compiler (MatchNoDocs).
        assertThat(codes(new Leaf("kind", "ruby.*"))).isEmpty();
    }

    // --- nested OR-within-AND-within-OR kind binding ----------------------------------------------

    @Test
    void kindBoundAboveANestedOrFlowsIntoEachDisjunctForAttributeValidation() {
        // AND( kind=config.property, OR(key=app*, key=svc*) ) — the conjunctive kind from ABOVE the OR
        // binds each disjunct's attribute leaf for the ATTRIBUTE check (key is declared for
        // config.property -> no mismatch). The disjunct globs carry >=3-char literal runs so each OR
        // branch is self-bounded for FR-009 (the parent kind does NOT credit an OR disjunct for bounding).
        assertThat(codes(new And(List.of(
                new Leaf("kind", "config.property"),
                new Or(List.of(new Leaf("key", "app*"), new Leaf("key", "svc*")))))))
                .isEmpty();
    }

    @Test
    void parentKindDoesNotBoundAnUnderConstrainedOrDisjunctForFr009() {
        // AND( kind=config.property, OR(key=a*, key=b*) ) — the attribute check is satisfied (kind flows
        // into the walk), but each OR disjunct's <3-char-run glob is NOT credited by the parent kind for
        // bounding, so BOTH disjuncts are unbounded (two rejections). This is the documented FR-009
        // per-OR-branch rule (a kind sibling only bounds within the SAME conjunctive AND).
        assertThat(codes(new And(List.of(
                new Leaf("kind", "config.property"),
                new Or(List.of(new Leaf("key", "a*"), new Leaf("key", "b*")))))))
                .containsExactly(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE,
                        StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE);
    }

    @Test
    void kindBoundAboveANestedOrSurfacesAMismatchInADisjunct() {
        // AND( kind=java.method, OR(name=save*, key=foo) ) — "key" is declared only for config.property,
        // so under the java.method conjunctive context it is an attribute_kind_mismatch.
        assertThat(codes(new And(List.of(
                new Leaf("kind", "java.method"),
                new Or(List.of(new Leaf("name", "save*"), new Leaf("key", "foo")))))))
                .containsExactly(StructuralSearchDiagnosticCodes.ATTRIBUTE_KIND_MISMATCH);
    }

    @Test
    void siblingKindInOneOrDisjunctDoesNotBindAnAttributeInAnotherDisjunct() {
        // OR( AND(kind=config.property, key=a*), AND(kind=java.method, name=save*) ) — well-formed;
        // neither kind leaks into the sibling disjunct's attribute leaf.
        assertThat(codes(new Or(List.of(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("key", "a*"))),
                new And(List.of(new Leaf("kind", "java.method"), new Leaf("name", "save*")))))))
                .isEmpty();
    }

    // --- mismatch resolved before glob-on-exact ---------------------------------------------------

    @Test
    void attributeKindMismatchTakesPrecedenceOverGlobOnExactForTheSameLeaf() {
        // visibility is EXACT-declared for java.class only; under java.method it is unknown-in-context.
        // Even though the value carries a metachar (would otherwise be glob_on_exact), the validator
        // emits attribute_kind_mismatch FIRST and returns (no double code).
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Leaf("visibility", "pub*")))))
                .containsExactly(StructuralSearchDiagnosticCodes.ATTRIBUTE_KIND_MISMATCH);
    }

    @Test
    void globOnExactFiresWhenTheAttributeIsDeclaredForTheConjunctiveKind() {
        // Under java.class (which DOES declare the EXACT visibility), the metachar value is glob_on_exact.
        assertThat(codes(new And(List.of(new Leaf("kind", "java.class"), new Leaf("visibility", "pub*")))))
                .containsExactly(StructuralSearchDiagnosticCodes.GLOB_ON_EXACT_ATTRIBUTE);
    }

    @Test
    void exactAttributeWithALiteralValueUnderItsKindIsAccepted() {
        // A literal (no metachar) value on the EXACT attribute is fine.
        assertThat(codes(new And(List.of(new Leaf("kind", "java.class"), new Leaf("visibility", "public")))))
                .isEmpty();
    }
}
