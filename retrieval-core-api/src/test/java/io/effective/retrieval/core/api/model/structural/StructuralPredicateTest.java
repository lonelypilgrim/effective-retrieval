package io.effective.retrieval.core.api.model.structural;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 (T026, US1) — the sealed {@link StructuralPredicate} tree: {@code And|Or|Leaf}. The
 * record models the SHAPE only; emptiness/missing-root are validation concerns handled downstream
 * (the validator), so the records themselves accept what JSON can express, EXCEPT the structurally
 * impossible: a {@code Leaf} with a blank key, and a null clause list.
 */
class StructuralPredicateTest {

    @Test
    void leafCarriesKeyAndGlobVerbatim() {
        Leaf leaf = new Leaf("parameterTypes", "org.openmrs.*");
        assertThat(leaf.key()).isEqualTo("parameterTypes");
        assertThat(leaf.glob()).isEqualTo("org.openmrs.*");
        assertThat(leaf).isInstanceOf(StructuralPredicate.class);
    }

    @Test
    void leafRejectsBlankKey() {
        assertThatThrownBy(() -> new Leaf("  ", "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Leaf(null, "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void leafNormalizesNullGlobToEmpty() {
        // A null glob from a missing JSON value is normalized to "" (a literal empty-string match),
        // never a NullPointerException downstream.
        assertThat(new Leaf("name", null).glob()).isEqualTo("");
    }

    @Test
    void andOrPreserveClauseOrderAndAreImmutableCopies() {
        Leaf a = new Leaf("kind", "java.class");
        Leaf b = new Leaf("name", "*Service");
        And and = new And(List.of(a, b));
        assertThat(and.clauses()).containsExactly(a, b);
        Or or = new Or(List.of(a, b));
        assertThat(or.clauses()).containsExactly(a, b);
        assertThat(and).isInstanceOf(StructuralPredicate.class);
        assertThat(or).isInstanceOf(StructuralPredicate.class);
    }

    @Test
    void emptyAndOrAreConstructibleButMarkedMalformedByTheModel() {
        // FR-010: empty And/Or is malformed — but the RECORD does not throw (the JSON parser can
        // legitimately build an empty list and the validator must emit malformed_predicate, not an
        // exception). The record exposes a structural malformedness predicate so the validator and
        // tests share one definition.
        assertThat(new And(List.of()).isStructurallyMalformed()).isTrue();
        assertThat(new Or(List.of()).isStructurallyMalformed()).isTrue();
        assertThat(new And(List.of(new Leaf("kind", "java.class"))).isStructurallyMalformed()).isFalse();
        assertThat(new Leaf("name", "*Service").isStructurallyMalformed()).isFalse();
    }

    @Test
    void clauseListIsDefensivelyCopied() {
        java.util.ArrayList<StructuralPredicate> mutable = new java.util.ArrayList<>();
        mutable.add(new Leaf("kind", "java.class"));
        And and = new And(mutable);
        mutable.add(new Leaf("name", "x"));
        assertThat(and.clauses()).hasSize(1);
    }

    @Test
    void nullClauseListIsRejected() {
        assertThatThrownBy(() -> new And(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Or(null)).isInstanceOf(NullPointerException.class);
    }
}
