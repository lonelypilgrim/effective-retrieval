package io.effective.retrieval.plugin.springdata;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T011 (US2, C2/I-5/M-1) — the entity FQN resolver. Strip generics → simple name → scan {@code normal}
 * imports for a {@code .SimpleName} suffix → same-package fallback. A wildcard-only package or two
 * same-simple-name {@code normal} imports are genuinely ambiguous → unresolved (NEVER a guessed FQN).
 */
class EntityFqnResolverTest {

    private static Map<String, List<String>> imports(List<String> normal, List<String> statics,
            List<String> wildcard) {
        return Map.of("normal", normal, "static", statics, "wildcard", wildcard);
    }

    @Test
    void normalImportSuffixResolvesToTheImportedFqn() {
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of("com.example.model.Order", "java.util.List"), List.of(), List.of()),
                "com.example.repo");
        assertThat(r.resolved()).isTrue();
        assertThat(r.fqn()).isEqualTo("com.example.model.Order");
    }

    @Test
    void genericArgsAreStrippedBeforeResolution() {
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order<X>",
                imports(List.of("com.example.model.Order"), List.of(), List.of()), "com.example.repo");
        assertThat(r.fqn()).isEqualTo("com.example.model.Order");
    }

    @Test
    void samePackageFallbackWhenNoImportMatches() {
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of("java.util.List"), List.of(), List.of()), "com.example.model");
        assertThat(r.resolved()).isTrue();
        assertThat(r.fqn()).isEqualTo("com.example.model.Order");
    }

    @Test
    void wildcardOnlyPackageIsAmbiguousAndUnresolved() {
        // Only a non-static <pkg>.* could supply Order — genuinely ambiguous (I-5): NO guess.
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of(), List.of(), List.of("com.example.model.*")), "");
        assertThat(r.resolved()).isFalse();
        assertThat(r.fqn()).isNull();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.ENTITY_UNRESOLVED);
    }

    @Test
    void staticWildcardIsNeverConsideredForEntityResolution() {
        // M-1: a static wildcard ("static com.x.*") must be ignored by the entity scan; with no normal
        // import and no package fallback (blank package), Order is unresolved (NOT resolved via static).
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of(), List.of(), List.of("static com.example.util.*")), "");
        assertThat(r.resolved()).isFalse();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.ENTITY_UNRESOLVED);
    }

    @Test
    void wildcardPlusSamePackageFallbackStillUnresolvedBecauseWildcardIsAmbiguous() {
        // A package-relative fallback would resolve, but a matching non-static wildcard makes it
        // genuinely ambiguous — honesty wins: unresolved, no guess.
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of(), List.of(), List.of("com.example.model.*")), "com.example.repo");
        assertThat(r.resolved()).isFalse();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.ENTITY_UNRESOLVED);
    }

    @Test
    void twoSameSimpleNameNormalImportsAreAmbiguousAndUnresolved() {
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of("com.example.model.Order", "com.other.model.Order"), List.of(), List.of()),
                "com.example.repo");
        assertThat(r.resolved()).isFalse();
        assertThat(r.fqn()).isNull();
        assertThat(r.diagnosticCode()).isEqualTo(SpringDataDiagnosticCodes.ENTITY_UNRESOLVED);
    }

    @Test
    void normalImportWinsOverAWildcardOfADifferentPackage() {
        // An explicit normal import for Order is unambiguous even when an unrelated wildcard is present.
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of("com.example.model.Order"), List.of(), List.of("com.other.*")),
                "com.example.repo");
        assertThat(r.resolved()).isTrue();
        assertThat(r.fqn()).isEqualTo("com.example.model.Order");
    }

    @Test
    void blankSimpleNameIsUnresolved() {
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("", imports(List.of(), List.of(), List.of()), "");
        assertThat(r.resolved()).isFalse();
    }

    @Test
    void alreadyFullyQualifiedTypeArgumentIsUsedVerbatim() {
        // A param-0 that already carries a package (e.g. java.lang or a FQ entity) needs no import lookup.
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("com.example.model.Order",
                imports(List.of(), List.of(), List.of()), "com.example.repo");
        assertThat(r.resolved()).isTrue();
        assertThat(r.fqn()).isEqualTo("com.example.model.Order");
    }

    @Test
    void staticNonWildcardImportIsNotConsideredForEntityResolution() {
        // A static (non-wildcard) import of Order.SOMETHING must not resolve the Order entity simple name.
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of(), List.of("com.example.model.Order.CONSTANT"), List.of()), "");
        assertThat(r.resolved()).isFalse();
    }

    @Test
    void duplicateIdenticalNormalImportsAreNotAmbiguous() {
        // Two IDENTICAL normal imports collapse to one candidate (distinct) — resolved, not ambiguous.
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of("com.example.model.Order", "com.example.model.Order"), List.of(), List.of()),
                "com.example.repo");
        assertThat(r.resolved()).isTrue();
        assertThat(r.fqn()).isEqualTo("com.example.model.Order");
    }

    @Test
    void resolvedResolutionHasNoDiagnosticCode() {
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order",
                imports(List.of("com.example.model.Order"), List.of(), List.of()), "com.example.repo");
        assertThat(r.diagnosticCode()).isNull();
    }

    @Test
    void nullImportsMapIsToleratedAndFallsBackToPackage() {
        EntityFqnResolver.Resolution r = EntityFqnResolver.resolve("Order", null, "com.example.model");
        assertThat(r.fqn()).isEqualTo("com.example.model.Order");
    }
}
