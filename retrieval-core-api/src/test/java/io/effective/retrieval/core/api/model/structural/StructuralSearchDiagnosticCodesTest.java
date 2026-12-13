package io.effective.retrieval.core.api.model.structural;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 — the closed {@code structural_search} diagnostic-code vocabulary contract: every code is
 * {@code structural_search.}-namespaced, all codes are DISTINCT (no two constants collide on the wire),
 * the {@code rejectionCodes()} set is a strict subset of {@code all()}, the exported lists are
 * immutable, and {@code all()} is exactly the published twelve tokens (a guard against silent
 * additions/removals that would desync the schema's {@code x-*-codes} lists).
 */
class StructuralSearchDiagnosticCodesTest {

    @Test
    void everyCodeCarriesTheStructuralSearchNamespace() {
        assertThat(StructuralSearchDiagnosticCodes.all())
                .allSatisfy(code -> assertThat(code).startsWith(StructuralSearchDiagnosticCodes.NAMESPACE + "."));
    }

    @Test
    void allCodesAreDistinct() {
        assertThat(StructuralSearchDiagnosticCodes.all())
                .doesNotHaveDuplicates();
    }

    @Test
    void allContainsExactlyThePublishedTwelveCodes() {
        assertThat(StructuralSearchDiagnosticCodes.all()).containsExactlyInAnyOrder(
                StructuralSearchDiagnosticCodes.ATTRIBUTE_CONFLICT,
                StructuralSearchDiagnosticCodes.ATTRIBUTE_ILLEGAL_KEY,
                StructuralSearchDiagnosticCodes.ATTRIBUTE_UNKNOWN_KIND,
                StructuralSearchDiagnosticCodes.NON_SCALAR_ATTRIBUTE,
                StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE,
                StructuralSearchDiagnosticCodes.ATTRIBUTE_KIND_MISMATCH,
                StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND,
                StructuralSearchDiagnosticCodes.GLOB_ON_EXACT_ATTRIBUTE,
                StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE,
                StructuralSearchDiagnosticCodes.PREDICATE_TOO_LARGE,
                StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE,
                StructuralSearchDiagnosticCodes.LEADING_WILDCARD_SCAN);
        assertThat(StructuralSearchDiagnosticCodes.all()).hasSize(12);
    }

    @Test
    void rejectionCodesAreAStrictSubsetOfAllAndExcludeNonRejectionCodes() {
        assertThat(StructuralSearchDiagnosticCodes.all())
                .containsAll(StructuralSearchDiagnosticCodes.rejectionCodes());
        // The non-rejection codes (registry-startup, index-time, advisory) are NOT rejection codes.
        assertThat(StructuralSearchDiagnosticCodes.rejectionCodes()).doesNotContain(
                StructuralSearchDiagnosticCodes.ATTRIBUTE_CONFLICT,
                StructuralSearchDiagnosticCodes.NON_SCALAR_ATTRIBUTE,
                StructuralSearchDiagnosticCodes.LEADING_WILDCARD_SCAN);
        assertThat(StructuralSearchDiagnosticCodes.rejectionCodes()).hasSize(7);
    }

    @Test
    void exportedListsAreImmutable() {
        List<String> all = StructuralSearchDiagnosticCodes.all();
        assertThatThrownBy(() -> all.add("structural_search.injected"))
                .isInstanceOf(UnsupportedOperationException.class);
        List<String> rejections = StructuralSearchDiagnosticCodes.rejectionCodes();
        assertThatThrownBy(() -> rejections.clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectionCodesCoverEveryValidatorRejectionPath() {
        // The seven rejection codes are exactly the validator's FR-007..FR-010c codes.
        assertThat(StructuralSearchDiagnosticCodes.rejectionCodes()).containsExactlyInAnyOrder(
                StructuralSearchDiagnosticCodes.UNKNOWN_ATTRIBUTE,
                StructuralSearchDiagnosticCodes.ATTRIBUTE_KIND_MISMATCH,
                StructuralSearchDiagnosticCodes.CONTRADICTORY_KIND,
                StructuralSearchDiagnosticCodes.GLOB_ON_EXACT_ATTRIBUTE,
                StructuralSearchDiagnosticCodes.UNBOUNDED_PREDICATE,
                StructuralSearchDiagnosticCodes.PREDICATE_TOO_LARGE,
                StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE);
    }
}
