package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Feature 091a: {@link QueryFilters} normalization + the order-independent cursor fingerprint component (C2). */
class QueryFiltersTest {

    @Test
    void compactConstructorDropsBlanksAndDeduplicates() {
        QueryFilters filters = new QueryFilters(
                new LinkedHashSet<>(Set.of("java.class", "  java.class  ")),
                Set.of("  "),
                null,
                Set.of("test"),
                TestScope.PROD,
                Set.of());
        assertThat(filters.kindFilter()).containsExactly("java.class");
        assertThat(filters.producerFilter()).isEmpty();
        assertThat(filters.requiredTokens()).isEmpty();
        assertThat(filters.prohibitedTokens()).containsExactly("test");
        assertThat(filters.testScope()).isEqualTo(TestScope.PROD);
        assertThat(filters.pathFilter()).isEmpty();
    }

    @Test
    void nullTestScopeBecomesAny() {
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), null, Set.of());
        assertThat(filters.testScope()).isEqualTo(TestScope.ANY);
    }

    @Test
    void filterSetsAreImmutable() {
        QueryFilters filters = new QueryFilters(Set.of("a"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
        assertThatThrownBy(() -> filters.kindFilter().add("b"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void emptyIsTheNoOpFilter() {
        assertThat(QueryFilters.empty().isEmpty()).isTrue();
        assertThat(new QueryFilters(Set.of("k"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()).isEmpty()).isFalse();
        assertThat(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.PROD, Set.of()).isEmpty()).isFalse();
    }

    @Test
    void fingerprintComponentIsOrderIndependentForSameValueSets() {
        QueryFilters a = new QueryFilters(
                new LinkedHashSet<>(java.util.List.of("java.method", "java.class")),
                new LinkedHashSet<>(java.util.List.of("freemarker", "java-source")),
                new LinkedHashSet<>(java.util.List.of("transfer", "amount")),
                Set.of("test"), TestScope.PROD,
                Set.of());
        QueryFilters b = new QueryFilters(
                new LinkedHashSet<>(java.util.List.of("java.class", "java.method")),
                new LinkedHashSet<>(java.util.List.of("java-source", "freemarker")),
                new LinkedHashSet<>(java.util.List.of("amount", "transfer")),
                Set.of("test"), TestScope.PROD,
                Set.of());
        assertThat(a.fingerprintComponent()).isEqualTo(b.fingerprintComponent());
    }

    @Test
    void fingerprintComponentIsInjectiveAcrossDelimiterContainingValues() {
        // A single value containing the join delimiter MUST NOT collide with two separate values.
        QueryFilters singleCommaValue = new QueryFilters(
                Set.of("a,b"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
        QueryFilters twoValues = new QueryFilters(
                new LinkedHashSet<>(java.util.List.of("a", "b")), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
        assertThat(singleCommaValue.fingerprintComponent())
                .isNotEqualTo(twoValues.fingerprintComponent());

        // Same set, reordered insertion order ⇒ identical fingerprint (determinism preserved).
        QueryFilters twoValuesReordered = new QueryFilters(
                new LinkedHashSet<>(java.util.List.of("b", "a")), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
        assertThat(twoValues.fingerprintComponent())
                .isEqualTo(twoValuesReordered.fingerprintComponent());

        // The field-separator character inside a value must also not collide across fields.
        QueryFilters pipeValueInKind = new QueryFilters(
                Set.of("k=x"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
        QueryFilters pipeValueInProducer = new QueryFilters(
                Set.of(), Set.of("k=x"), Set.of(), Set.of(), TestScope.ANY, Set.of());
        assertThat(pipeValueInKind.fingerprintComponent())
                .isNotEqualTo(pipeValueInProducer.fingerprintComponent());
    }

    @Test
    void fingerprintComponentDiffersForDifferentValueSetsAndScope() {
        QueryFilters base = new QueryFilters(Set.of("java.class"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
        QueryFilters differentKind = new QueryFilters(Set.of("java.method"), Set.of(), Set.of(), Set.of(),
                TestScope.ANY, Set.of());
        QueryFilters differentScope = new QueryFilters(Set.of("java.class"), Set.of(), Set.of(), Set.of(),
                TestScope.PROD, Set.of());
        QueryFilters emptyComponent = QueryFilters.empty();
        assertThat(base.fingerprintComponent()).isNotEqualTo(differentKind.fingerprintComponent());
        assertThat(base.fingerprintComponent()).isNotEqualTo(differentScope.fingerprintComponent());
        assertThat(base.fingerprintComponent()).isNotEqualTo(emptyComponent.fingerprintComponent());
    }

    // ---- Feature 091b: pathFilter (6th component) ----

    @Test
    void pathFilterNullBecomesEmpty() {
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, null);
        assertThat(filters.pathFilter()).isEmpty();
    }

    @Test
    void pathFilterBlankElementsAreDropped() {
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                new LinkedHashSet<>(java.util.List.of("src/**", "  ", "  src/**  ")));
        // blank dropped; trimmed duplicate deduped
        assertThat(filters.pathFilter()).containsExactly("src/**");
    }

    @Test
    void pathFilterInsertionOrderPreserved() {
        LinkedHashSet<String> globs = new LinkedHashSet<>(java.util.List.of("c/**", "a/**", "b/**"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, globs);
        assertThat(filters.pathFilter()).containsExactly("c/**", "a/**", "b/**");
    }

    @Test
    void isEmptyFalseWhenOnlyPathFilterIsNonEmpty() {
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("src/**"));
        assertThat(filters.isEmpty()).isFalse();
    }

    @Test
    void emptyPathFilterStillEmitsStablePaGroupInFingerprint() {
        // D-3: empty pathFilter serializes a stable empty pa= group (NOT omitted).
        QueryFilters empty = QueryFilters.empty();
        assertThat(empty.fingerprintComponent()).contains("pa=");
        // Different pathFilters produce different fingerprints.
        QueryFilters withPath = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("src/**"));
        assertThat(empty.fingerprintComponent()).isNotEqualTo(withPath.fingerprintComponent());
    }

    @Test
    void pathFilterFingerprintIsOrderIndependent() {
        // Same globs in different insertion order ⇒ same fingerprint.
        QueryFilters a = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                new LinkedHashSet<>(java.util.List.of("src/**", "test/**")));
        QueryFilters b = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                new LinkedHashSet<>(java.util.List.of("test/**", "src/**")));
        assertThat(a.fingerprintComponent()).isEqualTo(b.fingerprintComponent());
    }

    @Test
    void pathFilterFingerprintDiffersForDifferentGlobSets() {
        QueryFilters a = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of("src/**"));
        QueryFilters b = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of("test/**"));
        assertThat(a.fingerprintComponent()).isNotEqualTo(b.fingerprintComponent());
    }

    @Test
    void emptyFactoryHasEmptyPathFilter() {
        assertThat(QueryFilters.empty().pathFilter()).isEmpty();
    }
}
