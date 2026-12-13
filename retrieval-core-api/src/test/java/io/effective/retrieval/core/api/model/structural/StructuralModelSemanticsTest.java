package io.effective.retrieval.core.api.model.structural;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 — structural-model semantics NOT covered by {@code StructuralPredicateTest} /
 * {@code StructuralSearchRequestTest} / {@code MatchedAttributeTest}: record EQUALITY (the basis of any
 * dedup and of the registry's byte-identical-redeclaration rule), exact lower-bound acceptance of the
 * request controls (the boundary value one above the reject), and {@code MatchedAttribute} defensive
 * copy + trimming. Each asserts a distinct observable behavior.
 */
class StructuralModelSemanticsTest {

    // --- predicate equality (And/Or/Leaf value semantics) -----------------------------------------

    @Test
    void leavesAreEqualIffKeyAndGlobAreEqual() {
        assertThat(new Leaf("name", "*Service")).isEqualTo(new Leaf("name", "*Service"));
        assertThat(new Leaf("name", "*Service")).isNotEqualTo(new Leaf("name", "*Svc"));
        assertThat(new Leaf("name", "*Service")).isNotEqualTo(new Leaf("qualifiedName", "*Service"));
    }

    @Test
    void andEqualityIsClauseOrderSensitive() {
        Leaf a = new Leaf("kind", "java.class");
        Leaf b = new Leaf("name", "*Service");
        assertThat(new And(List.of(a, b))).isEqualTo(new And(List.of(a, b)));
        // Order matters: AND(a,b) != AND(b,a) as records compare the list element-wise.
        assertThat(new And(List.of(a, b))).isNotEqualTo(new And(List.of(b, a)));
    }

    @Test
    void andAndOrWithIdenticalClausesAreNotEqualToEachOther() {
        Leaf a = new Leaf("kind", "java.class");
        Leaf b = new Leaf("name", "*Service");
        // Different record types -> never equal even with identical clause lists.
        assertThat(new And(List.of(a, b))).isNotEqualTo(new Or(List.of(a, b)));
    }

    @Test
    void equalPredicatesHaveEqualHashCodesForSetDedup() {
        And first = new And(List.of(new Leaf("kind", "java.method"), new Leaf("name", "save*")));
        And second = new And(List.of(new Leaf("kind", "java.method"), new Leaf("name", "save*")));
        assertThat(first.hashCode()).isEqualTo(second.hashCode());
        // Equal predicates collapse to one entry in a hash set (the basis of any predicate dedup).
        java.util.Set<StructuralPredicate> dedup = new java.util.HashSet<>();
        dedup.add(first);
        dedup.add(second);
        assertThat(dedup).hasSize(1);
    }

    @Test
    void orClauseListIsDefensivelyCopied() {
        ArrayList<StructuralPredicate> mutable = new ArrayList<>();
        mutable.add(new Leaf("kind", "java.class"));
        Or or = new Or(mutable);
        mutable.add(new Leaf("name", "x"));
        assertThat(or.clauses()).hasSize(1);
    }

    // --- request controls: exact lower-bound acceptance -------------------------------------------

    @Test
    void maxResultsOfExactlyOneIsAccepted() {
        // The reject boundary is < 1; the value 1 (one above the reject) is the smallest legal cap.
        StructuralSearchRequest request = new StructuralSearchRequest(new Leaf("kind", "java.method"), 1);
        assertThat(request.maxResults()).isEqualTo(1);
    }

    @Test
    void maxResponseSizeOfExactlyTheMinimumIsAccepted() {
        StructuralSearchRequest request = new StructuralSearchRequest(
                new Leaf("kind", "java.method"), 10,
                StructuralSearchRequest.MIN_MAX_RESPONSE_SIZE, null, DetailLevel.STANDARD, "json");
        assertThat(request.maxResponseSize()).isEqualTo(1024);
    }

    @Test
    void maxResponseSizeOneBelowTheMinimumIsRejected() {
        assertThatThrownBy(() -> new StructuralSearchRequest(
                new Leaf("kind", "java.method"), 10,
                StructuralSearchRequest.MIN_MAX_RESPONSE_SIZE - 1, null, DetailLevel.STANDARD, "json"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void responseFormatRetainsAnExplicitNonJsonValueTrimmed() {
        StructuralSearchRequest request = new StructuralSearchRequest(
                new Leaf("kind", "java.method"), 10, 4096, null, DetailLevel.FULL, "  markdown  ");
        assertThat(request.responseFormat()).isEqualTo("markdown");
        assertThat(request.detailLevel()).isEqualTo(DetailLevel.FULL);
    }

    @Test
    void cursorConvenienceConstructorNormalizesABlankCursorToNull() {
        StructuralSearchRequest request = new StructuralSearchRequest(new Leaf("kind", "java.method"), 5, "   ");
        assertThat(request.cursor()).isNull();
    }

    // --- MatchedAttribute defensive copy + trim ---------------------------------------------------

    @Test
    void matchedAttributeDefensivelyCopiesValuesAndTrimsKey() {
        ArrayList<String> values = new ArrayList<>();
        values.add("a");
        MatchedAttribute matched = new MatchedAttribute("  tag  ", values, true);
        values.add("b");
        assertThat(matched.key()).isEqualTo("tag");
        assertThat(matched.matchedValues()).containsExactly("a");
    }

    @Test
    void matchedAttributeRejectsBlankKey() {
        assertThatThrownBy(() -> new MatchedAttribute("   ", List.of("v"), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void matchedAttributeWithNullValuesNormalizesToEmptyList() {
        assertThat(new MatchedAttribute("name", null, false).matchedValues()).isEmpty();
    }

    @Test
    void matchedAttributesAreEqualByValueForSidecarComparison() {
        assertThat(new MatchedAttribute("tag", List.of("red"), true))
                .isEqualTo(new MatchedAttribute("tag", List.of("red"), true));
        assertThat(new MatchedAttribute("tag", List.of("red"), true))
                .isNotEqualTo(new MatchedAttribute("tag", List.of("red"), false));
    }
}
