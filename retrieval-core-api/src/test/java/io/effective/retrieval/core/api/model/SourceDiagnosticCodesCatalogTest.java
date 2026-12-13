package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 317 (FR-005) — the closed {@code source.*} catalog.
 *
 * <p>{@link SourceDiagnosticCodes} shipped without an {@code all()} accessor, unlike its siblings
 * {@code SearchDiagnosticCodes}, {@code ResolveDiagnosticCodes} and {@code FragmentDiagnosticCodes}.
 * This feature adds the new {@code source.excluded_by_rule} code, so the catalog and its drift guard
 * are added with it — a namespace that grows without a closed set is how the next code ships
 * undocumented.
 */
class SourceDiagnosticCodesCatalogTest {

    @Test
    void all_contains_exactly_the_five_source_codes() {
        // Feature 397 adds source.identifier_shaped_query: four codes become five, and the exact-set
        // assertion is the reason that addition cannot be silent.
        assertThat(SourceDiagnosticCodes.all())
                .containsExactlyInAnyOrder(
                        "source.empty_query",
                        "source.pattern_rejected",
                        "source.scope_empty",
                        "source.excluded_by_rule",
                        "source.identifier_shaped_query");
    }

    @Test
    void identifier_shaped_query_is_the_frozen_string_feature_397_names() {
        assertThat(SourceDiagnosticCodes.IDENTIFIER_SHAPED_QUERY)
                .isEqualTo("source.identifier_shaped_query");
    }

    @Test
    void excluded_by_rule_is_the_frozen_string_the_spec_names() {
        // FR-005 freezes the code in the existing source.* family; a scope.* rename would fork the
        // namespace for a single code on a surface that already owns one.
        assertThat(SourceDiagnosticCodes.EXCLUDED_BY_RULE).isEqualTo("source.excluded_by_rule");
    }

    @Test
    void all_is_immutable() {
        assertThat(SourceDiagnosticCodes.all())
                .isUnmodifiable();
    }

    @Test
    void every_declared_source_code_constant_is_a_member_of_all() {
        // The drift guard: adding a `source.*` constant without adding it to all() fails here,
        // rather than silently shipping a code no catalog consumer knows about. Reflection is used
        // deliberately so the guard cannot be satisfied by editing a hand-written list twice.
        List<String> declared = new ArrayList<>();
        for (Field field : SourceDiagnosticCodes.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) || field.getType() != String.class) {
                continue;
            }
            field.setAccessible(true);
            try {
                String value = (String) field.get(null);
                if (value != null && value.startsWith("source.")) {
                    declared.add(value);
                }
            } catch (IllegalAccessException ex) {
                throw new AssertionError("unable to read " + field.getName(), ex);
            }
        }

        assertThat(declared)
                .as("every source.* constant must be catalogued in all()")
                .isNotEmpty()
                .allSatisfy(code -> assertThat(SourceDiagnosticCodes.all()).contains(code));
        assertThat(SourceDiagnosticCodes.all()).hasSameSizeAs(declared);
    }

    @Test
    void producer_constant_is_not_catalogued_as_a_diagnostic_code() {
        // PRODUCER is a String constant on the same class but is not a code; the reflection guard
        // above must not sweep it in, which the `source.` prefix filter guarantees.
        assertThat(SourceDiagnosticCodes.PRODUCER).isEqualTo("source-content-search");
        assertThat(SourceDiagnosticCodes.all()).doesNotContain(SourceDiagnosticCodes.PRODUCER);
    }
}
