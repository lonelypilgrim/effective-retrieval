package io.effective.retrieval.core.runtime.shaping;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;

/**
 * Feature 390 (T010/T025, FR-004, FR-010, FR-011, FR-011a, FR-014): the pure arithmetic of the hint
 * term reference, tested before the read model wires it in — the {@code EnvelopeEchoBoundsTest}
 * split. What this file cannot prove is that the three producer sites call it; that is
 * {@code HintQuerySweepTest}'s job.
 */
class HintQueryTermsTest {

    /** The production cost function shape: wire bytes plus the quotes-and-comma overhead of 3. */
    private static final ToIntFunction<String> COST = t -> EnvelopeEchoBounds.wireBytes(t) + 3;
    private static final String PLACEHOLDER = EnvelopeEchoBounds.QUERY_PLACEHOLDER;

    @Test
    void anEmptyIssuedListIsExactlyThePlaceholder() {
        Map<String, Object> fragment = HintQueryTerms.reference(List.of(), COST, 256);

        assertThat(fragment).containsExactly(Map.entry("query", PLACEHOLDER));
    }

    @Test
    void aNullIssuedListIsTreatedAsEmpty() {
        assertThat(HintQueryTerms.reference(null, COST, 256)).containsExactly(Map.entry("query", PLACEHOLDER));
    }

    @Test
    void termsThatFitAreCarriedWholeInIssueOrderWithNoOmittedKey() {
        Map<String, Object> fragment = HintQueryTerms.reference(
                List.of("orchestrator", "jmeter", "undertow"), COST, 256);

        assertThat(fragment).containsExactly(Map.entry("queryTerms", List.of("orchestrator", "jmeter", "undertow")));
        assertThat(fragment).doesNotContainKeys("query", "queryTermsOmitted");
    }

    @Test
    void oneTermOverBudgetIsOmittedWholeAndCountedAsOne() {
        // "abc" costs 6; a 300-char term costs 303 > 256: omitted WHOLE, never shortened (FR-011).
        Map<String, Object> fragment = HintQueryTerms.reference(List.of("abc", "x".repeat(300)), COST, 256);

        assertThat(fragment).containsExactly(
                Map.entry("queryTerms", List.of("abc")),
                Map.entry("queryTermsOmitted", 1));
    }

    @Test
    void aFirstTermOverBudgetYieldsThePlaceholderAndCountsEveryTerm() {
        // Prefix fit: if the FIRST term does not fit nothing is retained, so the placeholder names the
        // query and the omitted count is the whole list (the 386 rule — a shortened identifier is a
        // wrong identifier).
        Map<String, Object> fragment = HintQueryTerms.reference(
                List.of("x".repeat(300), "abc", "def"), COST, 256);

        assertThat(fragment).containsExactly(
                Map.entry("query", PLACEHOLDER),
                Map.entry("queryTermsOmitted", 3));
    }

    @Test
    void queryTermsAndThePlaceholderAreNeverBothPresentAndTheFragmentIsNeverEmpty() {
        for (List<String> issued : List.of(List.<String>of(), List.of("a1"), List.of("x".repeat(300)),
                List.of("a1", "x".repeat(300)))) {
            Map<String, Object> fragment = HintQueryTerms.reference(issued, COST, 256);
            assertThat(fragment).as("issued=%s", issued).isNotEmpty();
            assertThat(fragment.containsKey("queryTerms") ^ PLACEHOLDER.equals(fragment.get("query")))
                    .as("exactly one of queryTerms / placeholder for issued=%s", issued).isTrue();
        }
    }

    @Test
    void theExactBudgetBoundaryOnBothSides() {
        // Terms of 10 chars cost 13 each; 19 of them cost 247, leaving 9. A 6-char term costs exactly 9:
        // it fits and lands the total on 256 precisely. A 7-char term costs 10: one byte over, omitted.
        List<String> nineteen = java.util.stream.IntStream.range(0, 19)
                .mapToObj(i -> "term" + String.format("%06d", i)).toList();
        assertThat(nineteen).allSatisfy(t -> assertThat(t).hasSize(10));

        List<String> lands = new java.util.ArrayList<>(nineteen);
        lands.add("sixsix");
        Map<String, Object> exactlyFits = HintQueryTerms.reference(lands, COST, 256);
        assertThat(exactlyFits).containsExactly(Map.entry("queryTerms", lands));

        List<String> over = new java.util.ArrayList<>(nineteen);
        over.add("seven77");
        Map<String, Object> oneOver = HintQueryTerms.reference(over, COST, 256);
        assertThat(oneOver).containsExactly(
                Map.entry("queryTerms", nineteen),
                Map.entry("queryTermsOmitted", 1));
    }

    @Test
    void wireCostNotCharacterCountDecidesTheFit() {
        // T025: a term full of JSON-escaped characters fits by length() but not by wire bytes.
        // "a\"b\"c\"d" is 7 chars but each quote is 2 wire bytes: wireBytes=10, cost=13.
        String escaped = "a\"b\"c\"d";
        assertThat(escaped).hasSize(7);
        assertThat(EnvelopeEchoBounds.wireBytes(escaped)).isEqualTo(10);

        // Budget 12 fits a 7-char plain term (cost 10) but NOT the escaped one (cost 13).
        assertThat(HintQueryTerms.reference(List.of("plain77"), COST, 12))
                .containsExactly(Map.entry("queryTerms", List.of("plain77")));
        assertThat(HintQueryTerms.reference(List.of(escaped), COST, 12))
                .containsExactly(Map.entry("query", PLACEHOLDER), Map.entry("queryTermsOmitted", 1));
    }

    @Test
    void theFragmentHasNoQueryTextParameterAtAll() {
        // FR-010 structurally: the only public entry point takes the issued LIST, a cost function and a
        // budget. There is no overload that accepts the raw query, so no future call site can echo it.
        List<Method> entryPoints = Arrays.stream(HintQueryTerms.class.getDeclaredMethods())
                .filter(m -> java.lang.reflect.Modifier.isPublic(m.getModifiers())).toList();
        assertThat(entryPoints).hasSize(1);
        assertThat(entryPoints.get(0).getParameterTypes())
                .containsExactly(List.class, ToIntFunction.class, int.class);
    }

    @Test
    void theBudgetConstantIsTheDocumentedValue() {
        assertThat(HintQueryTerms.HINT_TERM_BUDGET).isEqualTo(256);
        // Four budgets fire at once at worst (three hints, plus subject_seed's skips list): equal to,
        // never above, 386's aggregate for its two carriers.
        assertThat(HintQueryTerms.HINT_TERM_BUDGET * 4).isLessThanOrEqualTo(EnvelopeEchoBounds.ECHO_BUDGET);
    }
}
