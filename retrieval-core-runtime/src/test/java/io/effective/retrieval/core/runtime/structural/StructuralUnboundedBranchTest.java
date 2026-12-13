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
 * Feature 272 — the FR-009 per-branch unboundedness arithmetic in {@code collectUnbounded}/
 * {@code branchBounded} that the existing validator suites touch only with single cases: each OR disjunct
 * is its OWN branch (one unbounded disjunct among bounded ones -> exactly ONE rejection, not duplicated
 * onto the OR), the OR-bounding rule is ALL disjuncts bounded, a nested AND credits its sibling kind/
 * literal leaf to the whole AND, and a kind leaf anywhere in a conjunctive branch bounds it. Each pins
 * the EXACT count + code list.
 */
class StructuralUnboundedBranchTest {

    private static final Set<String> REGISTERED_KINDS = Set.of("java.class", "java.method", "config.property");

    private static final StructuralAttributeRegistry REGISTRY = StructuralAttributeRegistry.build(
            List.of(descriptor()), REGISTERED_KINDS);

    private static PluginDescriptor descriptor() {
        List<StructuralAttribute> attrs = List.of(
                new StructuralAttribute("java.class", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("java.method", "name", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT),
                new StructuralAttribute("config.property", "key", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT));
        return new PluginDescriptor("unbounded-fixture", "0.1.0", List.of(), List.of(),
                List.copyOf(REGISTERED_KINDS), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), attrs);
    }

    private static List<String> codes(StructuralPredicate predicate) {
        return new StructuralQueryValidator(REGISTRY, REGISTERED_KINDS).validate(predicate).stream()
                .map(StructuralQueryValidator.Rejection::code).toList();
    }

    @Test
    void oneUnboundedDisjunctAmongBoundedOnesYieldsExactlyOneRejection() {
        // OR( kind=java.class, name=* ) — first disjunct kind-bounded, second (name=*) unbounded.
        // Exactly ONE unbounded rejection (for the second disjunct), NOT also reported on the OR itself.
        assertThat(codes(new Or(List.of(
                new Leaf("kind", "java.class"),
                new Leaf("name", "*")))))
                .containsExactly(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE);
    }

    @Test
    void twoUnboundedDisjunctsYieldTwoSeparateRejections() {
        assertThat(codes(new Or(List.of(
                new Leaf("name", "*"),
                new Leaf("name", "a*")))))
                .containsExactly(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE,
                        StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE);
    }

    @Test
    void everyDisjunctBoundedYieldsNoRejection() {
        // Each disjunct carries a kind or a >=3-char literal run.
        assertThat(codes(new Or(List.of(
                new Leaf("kind", "java.class"),
                new Leaf("name", "Patient*")))))
                .isEmpty();
    }

    @Test
    void aSiblingKindLeafBoundsTheWholeAndBranch() {
        // AND( kind=java.method, name=* ) — the name=* leaf is unbounded ALONE, but its sibling kind leaf
        // bounds the conjunctive branch (branchBounded uses anyMatch over AND clauses).
        assertThat(codes(new And(List.of(new Leaf("kind", "java.method"), new Leaf("name", "*")))))
                .isEmpty();
    }

    @Test
    void aSiblingLiteralBearingLeafBoundsTheWholeAndBranch() {
        // No kind leaf, but a >=3-char literal run on one leaf bounds the whole AND.
        assertThat(codes(new And(List.of(new Leaf("name", "Patient*"), new Leaf("name", "*"))))).isEmpty();
    }

    @Test
    void nestedAndInsideAnOrDisjunctIsBoundedByItsOwnKindLeaf() {
        // OR( AND(kind=java.class, name=*), name=Patient* ) — the AND disjunct is bounded by its kind
        // sibling; the second disjunct by its literal run. No rejection.
        assertThat(codes(new Or(List.of(
                new And(List.of(new Leaf("kind", "java.class"), new Leaf("name", "*"))),
                new Leaf("name", "Patient*")))))
                .isEmpty();
    }

    @Test
    void nestedAndInsideAnOrDisjunctIsUnboundedWhenNeitherSiblingBounds() {
        // OR( AND(name=*, name=a*), kind=java.class ) — the AND disjunct has neither a kind nor a >=3-char
        // literal -> exactly one unbounded rejection; the kind disjunct is fine.
        assertThat(codes(new Or(List.of(
                new And(List.of(new Leaf("name", "*"), new Leaf("name", "a*"))),
                new Leaf("kind", "java.class")))))
                .containsExactly(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE);
    }

    @Test
    void rootLevelBareWildcardLeafIsUnbounded() {
        assertThat(codes(new Leaf("name", "*")))
                .containsExactly(StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE);
    }
}
