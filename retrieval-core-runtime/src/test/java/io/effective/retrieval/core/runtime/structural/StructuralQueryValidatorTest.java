package io.effective.retrieval.core.runtime.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T027, US1) — one exact-assert case per validator code, plus the FR-008/FR-009/FR-010a/
 * FR-010b named fixtures. Every assertion pins the EXACT stable diagnostic code (and, for FR-007, the
 * near-name suggestion) — never merely "rejected".
 */
class StructuralQueryValidatorTest {

    private static final Set<String> REGISTERED_KINDS = Set.of(
            "java.class", "java.interface", "java.method", "java.constructor", "java.field", "config.property");

    // The structural-attribute registry over a representative declared set (java + properties shape).
    private static final StructuralAttributeRegistry REGISTRY = StructuralAttributeRegistry.build(
            List.of(descriptor()), REGISTERED_KINDS);

    private static PluginDescriptor descriptor() {
        List<StructuralAttribute> attrs = List.of(
                new StructuralAttribute("java.class", "name", Cardinality.SINGLE, MatchStyle.GLOB),
                new StructuralAttribute("java.class", "visibility", Cardinality.SINGLE, MatchStyle.EXACT),
                new StructuralAttribute("java.method", "name", Cardinality.SINGLE, MatchStyle.GLOB),
                new StructuralAttribute("java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB),
                new StructuralAttribute("java.method", "parameterTypes", Cardinality.MULTI, MatchStyle.GLOB),
                new StructuralAttribute("java.method", "visibility", Cardinality.SINGLE, MatchStyle.EXACT),
                new StructuralAttribute("config.property", "key", Cardinality.SINGLE, MatchStyle.GLOB));
        // 17-arg descriptor; structuralAttributes is the LAST argument.
        return new PluginDescriptor("validator-fixture", "0.1.0", List.of(), List.of(),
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

    // --- happy paths ---------------------------------------------------------------------------

    @Test
    void wellFormedCrossKindQueryHasNoRejections() {
        StructuralPredicate ok = new Or(List.of(
                new And(List.of(new Leaf("kind", "java.class"), new Leaf("name", "*Service"))),
                new And(List.of(new Leaf("kind", "java.method"),
                        new Leaf("containingType", "org.openmrs.api.*"),
                        new Leaf("parameterTypes", "org.openmrs.Patient")))));
        assertThat(validator().validate(ok)).isEmpty();
    }

    @Test
    void kindOnlyBranchIsBounded() {
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Leaf("parameterTypes", "*")))))
                .isEmpty();
    }

    // --- one case per rejection code -----------------------------------------------------------

    @Test
    void unknownAttributeIsRejectedWithNearNameSuggestion() {
        // "containgType" is a typo of "containingType" (a declared attribute) — FR-007.
        List<StructuralQueryValidator.Rejection> rejections =
                validator().validate(new Leaf("containgType", "org.openmrs.api.PatientService"));
        assertThat(rejections).hasSize(1);
        StructuralQueryValidator.Rejection rejection = rejections.get(0);
        assertThat(rejection.code()).isEqualTo(StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE);
        assertThat(rejection.suggestions()).contains("containingType");
    }

    @Test
    void attributeKindMismatchIsRejected() {
        // "key" is declared for config.property only; constrained to java.method here.
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Leaf("key", "hibernate.*")))))
                .containsExactly(StructuralSearchDiagnosticCodes.ATTRIBUTE_KIND_MISMATCH);
    }

    @Test
    void contradictoryKindIsRejected() {
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Leaf("kind", "java.class")))))
                .containsExactly(StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND);
    }

    @Test
    void satisfiableMultiKindAndIsAccepted() {
        // java.method AND java.* — intersection {java.method}; FR-010a satisfiable.
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Leaf("kind", "java.*")))))
                .isEmpty();
    }

    @Test
    void globOnExactAttributeIsRejected() {
        // visibility is EXACT; a metacharacter value is rejected.
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Leaf("visibility", "pub*")))))
                .containsExactly(StructuralSearchDiagnosticCodes.GLOB_ON_EXACT_ATTRIBUTE);
    }

    @Test
    void unboundedPredicateRejected_orBranchWithOnlyBareWildcard() {
        // FR-009 named fixture: AND(OR(name=*), kind=java.method) — the OR-branch is unbounded because
        // the enclosing AND's kind sibling does NOT credit the disjunct.
        assertThat(codes(new And(List.of(new Or(List.of(new Leaf("name", "*"))), new Leaf("kind", "java.method")))))
                .containsExactly(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE);
    }

    @Test
    void flattenedKindBoundedFormIsAccepted() {
        // FR-009 named fixture: AND(kind=java.method, name=*) — bounded by the conjunctive kind.
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Leaf("name", "*")))))
                .isEmpty();
    }

    @Test
    void literalBearingLeafBoundsAnOrBranchWithoutKind() {
        // A ≥3-char literal run bounds the branch even with no kind leaf (declared for some kind).
        assertThat(codes(new Or(List.of(new Leaf("name", "Patient*"))))).isEmpty();
        // <3-char literal + no kind -> unbounded.
        assertThat(codes(new Or(List.of(new Leaf("name", "Pa*")))))
                .containsExactly(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE);
    }

    @Test
    void predicateTooLargeByDepthIsRejected() {
        // Nest 9 ANDs deep (> maxDepth 8).
        StructuralPredicate node = new Leaf("kind", "java.method");
        for (int i = 0; i < 9; i++) {
            node = new And(List.of(node));
        }
        assertThat(codes(node)).contains(StructuralSearchDiagnosticCodes.PREDICATE_TOO_LARGE);
    }

    @Test
    void predicateTooLargeByNodeCountIsRejected() {
        // One AND with 64 leaf children -> 65 nodes (> maxNodes 64).
        java.util.List<StructuralPredicate> leaves = new java.util.ArrayList<>();
        for (int i = 0; i < 64; i++) {
            leaves.add(new Leaf("kind", "java.method"));
        }
        assertThat(codes(new And(leaves))).contains(StructuralSearchDiagnosticCodes.PREDICATE_TOO_LARGE);
    }

    @Test
    void depthExactlyEightIsAccepted() {
        // Exactly maxDepth (8) nested ANDs ending in a bounded leaf is within bounds.
        StructuralPredicate node = new Leaf("kind", "java.method");
        for (int i = 0; i < 7; i++) { // 7 AND wrappers + the leaf = depth 8
            node = new And(List.of(node));
        }
        assertThat(codes(node)).doesNotContain(StructuralSearchDiagnosticCodes.PREDICATE_TOO_LARGE);
    }

    @Test
    void nodeCountExactlySixtyFourIsAccepted() {
        // One AND + 63 leaf children = 64 nodes, exactly at the cap.
        java.util.List<StructuralPredicate> leaves = new java.util.ArrayList<>();
        for (int i = 0; i < 63; i++) {
            leaves.add(new Leaf("kind", "java.method"));
        }
        assertThat(codes(new And(leaves))).doesNotContain(StructuralSearchDiagnosticCodes.PREDICATE_TOO_LARGE);
    }

    @Test
    void malformedEmptyAndIsRejected() {
        assertThat(codes(new And(List.of()))).containsExactly(StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE);
    }

    @Test
    void malformedEmptyOrNestedInsideAndIsRejected() {
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Or(List.of())))))
                .containsExactly(StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE);
    }

    @Test
    void contradictoryKindViaGlobIntersectionIsRejected() {
        // java.method AND config.* -> empty intersection over registered kinds.
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Leaf("kind", "config.*")))))
                .containsExactly(StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND);
    }

    @Test
    void unknownAttributeWithNoNearNameStillRejectsWithEmptySuggestions() {
        // A literal-bearing value (>=3 chars) keeps the branch bounded, isolating the unknown-attribute code.
        java.util.List<StructuralQueryValidator.Rejection> rejections =
                validator().validate(new Leaf("zzzzzzzz", "literal"));
        assertThat(rejections.stream().map(StructuralQueryValidator.Rejection::code).toList())
                .containsExactly(StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE);
        assertThat(rejections.get(0).suggestions()).isEmpty();
    }

    @Test
    void malformedMissingRootIsRejected() {
        assertThat(validator().validate(null).stream().map(StructuralQueryValidator.Rejection::code).toList())
                .containsExactly(StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE);
    }

    // --- FR-008: kind inside an OR does NOT bind a sibling attribute leaf -----------------------

    @Test
    void kindInsideOrDoesNotBindSiblingAttributeLeaf() {
        // AND( OR(kind=java.method), key=* ) — key is declared (config.property) so NOT unknown; the
        // OR-bound kind does NOT conjunctively bind key, so the empty-context rule applies: key is
        // declared for SOME kind -> accepted (no attribute_kind_mismatch). The OR branch is bounded
        // by its kind leaf.
        assertThat(codes(new And(List.of(new Or(List.of(new Leaf("kind", "java.method"))), new Leaf("key", "hibernate.*")))))
                .isEmpty();
    }

    // --- FR-010b: same non-kind attribute with non-co-occurring literals is well-formed --------

    @Test
    void conjunctiveSameAttributeContradictionIsWellFormed() {
        // AND(kind=java.method, visibility=public, visibility=protected) — only kind contradiction is
        // special-cased; this is an honest zero, NOT a rejection.
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"),
                new Leaf("visibility", "public"), new Leaf("visibility", "protected")))))
                .isEmpty();
    }
}
