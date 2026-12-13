package io.effective.retrieval.core.api.model;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RefinementHintTest {
    @Test
    void storesReasonStructuredPatchAndExpectedEffect() {
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("kind", "java.class");

        RefinementHint hint = new RefinementHint(
                SearchDiagnosticCodes.KIND_FILTER_SUGGESTED,
                patch,
                "Narrows results to one artifact kind");

        assertThat(hint.reason()).isEqualTo(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED);
        assertThat(hint.suggestedPatch()).containsExactlyEntriesOf(Map.of("kind", "java.class"));
        assertThat(hint.expectedEffect()).isEqualTo("Narrows results to one artifact kind");

        patch.put("minScore", 0.25);
        assertThat(hint.suggestedPatch()).containsExactlyEntriesOf(Map.of("kind", "java.class"));
    }

    @Test
    void rejectsInvalidReasonEmptyPatchAndBlankEffect() {
        assertThatThrownBy(() -> new RefinementHint("java.unsupported_construct",
                Map.of("kind", "java.class"), "Narrows"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reason");

        assertThatThrownBy(() -> new RefinementHint(SearchDiagnosticCodes.TOO_MANY_RESULTS,
                Map.of(), "Use cursor"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("suggestedPatch");

        assertThatThrownBy(() -> new RefinementHint(SearchDiagnosticCodes.TOO_MANY_RESULTS,
                Map.of("cursor", "next"), "   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expectedEffect");
    }

    // ------------------------------------------------------------ feature 390: per-value ceiling

    private static String ascii(int bytes) {
        return "x".repeat(bytes);
    }

    private static RefinementHint hintWith(Map<String, Object> patch) {
        return new RefinementHint(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED, patch, "effect");
    }

    @Test
    void aStringValueAtExactlyTheCeilingIsAccepted() {
        // FR-003 / FR-010: 4,096 UTF-8 bytes is the largest string a payload may carry. Far above any
        // bounded producer output (~300 B) and far below the smallest measured defect (22,157 B).
        RefinementHint hint = hintWith(Map.of("query", ascii(4096), "keptCount", 1));

        assertThat(((String) hint.suggestedPatch().get("query")).getBytes(StandardCharsets.UTF_8))
                .hasSize(4096);
    }

    @Test
    void aStringValueOneByteOverTheCeilingIsRejectedNamingTheKey() {
        // Also FR-014: a payload whose ONLY entry is oversized query text fails loudly at construction
        // rather than being dropped -- the same rule, the same exception, whatever else the map holds.
        assertThatThrownBy(() -> hintWith(Map.of("query", ascii(4097))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("suggestedPatch.query");
        assertThatThrownBy(() -> hintWith(Map.of("query", ascii(4097), "keptCount", 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("suggestedPatch.query")
                .hasMessageContaining("4096");
    }

    @Test
    void aStringInsideAListValueIsInspectedRecursively() {
        assertThat(hintWith(Map.of("queryTerms", List.of("a", ascii(4096)))).suggestedPatch())
                .containsKey("queryTerms");
        assertThatThrownBy(() -> hintWith(Map.of("queryTerms", List.of("a", ascii(4097)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("suggestedPatch.queryTerms");
    }

    @Test
    void nestedMapsAndListsOfMapsAreInspectedRecursivelyAndIntegersAreIgnored() {
        // The first draft inspected one level; the feature's own sweep then found a 208,007-code-point
        // token inside skips[].tokenSurface (a String in a Map in a List). Depth is not an exemption.
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("inner", ascii(5000));
        assertThatThrownBy(() -> hintWith(Map.of("count", 12, "detail", nested)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("suggestedPatch.detail.inner");

        Map<String, Object> skip = new LinkedHashMap<>();
        skip.put("tokenSurface", ascii(4097));
        skip.put("reason", "UNRESOLVED");
        assertThatThrownBy(() -> hintWith(Map.of("skips", List.of(skip))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("suggestedPatch.skips.tokenSurface");

        Map<String, Object> small = new LinkedHashMap<>();
        small.put("inner", ascii(4096));
        assertThat(hintWith(Map.of("count", 12, "detail", small)).suggestedPatch()).containsKeys("count", "detail");
    }

    @Test
    void ceilingCountsUtf8BytesNotJavaCharacters() {
        // 2,048 x "é" = 4,096 B (accepted); 2,049 x "é" = 4,098 B (rejected) — String.length() would
        // pass both, which is exactly the under-measurement a byte ceiling exists to prevent.
        assertThat(hintWith(Map.of("query", "é".repeat(2048))).suggestedPatch()).containsKey("query");
        assertThatThrownBy(() -> hintWith(Map.of("query", "é".repeat(2049))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("suggestedPatch.query");
    }
}
