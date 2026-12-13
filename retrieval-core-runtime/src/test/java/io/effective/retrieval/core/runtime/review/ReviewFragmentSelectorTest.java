package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.FragmentsSection;
import io.effective.retrieval.core.api.model.review.ReviewDiagnostic;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 218 (RC3.1): exact-assertion tests for the PURE fragment selector — anchor order + dedup, the
 * byte-budget skip-and-continue, oversized/reader-truncated handling, caller precedence, resolve-skip vs
 * budget-omit, and fragment wrapping. Driven by a stub resolver (no disk, no projectRoot).
 */
class ReviewFragmentSelectorTest {

    private static final int GENEROUS = 1_000_000;
    private static final int GENEROUS_TOKENS = 1_000_000;

    @Test
    void selectsOwnMembersThenUncoveredThenSmellInOrderAndWrapsFieldsExactly() {
        Map<String, FragmentResult> bodies = Map.of(
                "M1", body("api/Foo.java", 10, 12, "m1body"),
                "M2", body("api/Foo.java", 20, 21, "m2body"),
                "C1", body("api/Dep.java", 5, 9, "c1body"));

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1", "M2", "C1"), List.of(), GENEROUS, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M1", "M2", "C1");
        ReviewFragment m1 = section.fragments().get(0);
        assertThat(m1.fragmentId()).isEqualTo("frag:M1:10-12");
        assertThat(m1.type()).isEqualTo("source");
        assertThat(m1.path()).isEqualTo("api/Foo.java");
        assertThat(m1.lines()).isEqualTo("10-12");
        assertThat(m1.language()).isEqualTo("java");
        assertThat(m1.text()).isEqualTo("m1body");
        assertThat(section.truncated()).isFalse();
        assertThat(section.omittedCount()).isEqualTo(0);
        assertThat(section.followupHandle()).isEmpty();
    }

    @Test
    void deduplicatesRepeatedAnchorIdsKeepingFirstOccurrence() {
        Map<String, FragmentResult> bodies = Map.of(
                "M1", body("api/Foo.java", 1, 2, "a"),
                "M2", body("api/Foo.java", 3, 4, "b"));

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1", "M2", "M1"), List.of(), GENEROUS, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M1", "M2");
    }

    @Test
    void byteBudgetSkipsOversizedButContinuesToLaterFittingAnchors() {
        Map<String, FragmentResult> bodies = Map.of(
                "M1", body("a/F.java", 1, 1, "aaa"),       // 3 bytes
                "M2", body("a/F.java", 2, 2, "bbbbbbbb"),  // 8 bytes (won't fit remaining 7)
                "M3", body("a/F.java", 3, 3, "cc"));       // 2 bytes (fits remaining 7)

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1", "M2", "M3"), List.of(), 10, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M1", "M3");
        assertThat(section.truncated()).isTrue();
        assertThat(section.omittedCount()).isEqualTo(1);
        assertThat(section.followupHandle()).isEqualTo("get_code_fragment@artifactId=M2");
    }

    @Test
    void lineElidedBodyIsStillIncludedWhenItFitsTheBudget() {
        // The reader sets truncated=true when it elides a >200-char line to "…"; that is NOT a skip reason —
        // the body is still the method's code and is included if it fits the budget (critique C2).
        Map<String, FragmentResult> bodies = Map.of(
                "M1", new FragmentResult("M1", "g", "a/F.java", 2, 9, 0, "elided body", true, "n", List.of()));

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1"), List.of(), GENEROUS, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M1");
        assertThat(section.fragments().get(0).text()).isEqualTo("elided body");
        assertThat(section.omittedCount()).isEqualTo(0);
        assertThat(section.truncated()).isFalse();
    }

    @Test
    void contentNullFragmentResultIsAResolveFailureNotABudgetOmission() {
        // The real reader returns a FragmentResult with content==null on errors (no location / missing file);
        // it must be reported as a diagnostic, NOT counted against the budget (critique C1 / FR-007).
        Map<String, FragmentResult> bodies = Map.of(
                "OK", body("a/F.java", 1, 1, "ok"),
                "ERR", new FragmentResult("ERR", "g", null, null, null, null, null, false, "no_location",
                        List.of()));
        List<ReviewDiagnostic> diagnostics = new ArrayList<>();

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("OK", "ERR"), List.of(), GENEROUS, GENEROUS_TOKENS, resolver(bodies), diagnostics::add);

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("OK");
        assertThat(section.omittedCount()).isEqualTo(0);
        assertThat(section.truncated()).isFalse();
        assertThat(diagnostics).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("fragments.unresolved");
            assertThat(d.message()).contains("ERR");
        });
    }

    @Test
    void unresolvedAnchorIsSkippedWithDiagnosticAndNotCountedAsBudgetOmission() {
        Map<String, FragmentResult> bodies = Map.of("M2", body("a/F.java", 5, 6, "body"));
        List<ReviewDiagnostic> diagnostics = new ArrayList<>();

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1", "M2"), List.of(), GENEROUS, GENEROUS_TOKENS, resolver(bodies), diagnostics::add);

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M2");
        assertThat(section.omittedCount()).isEqualTo(0); // resolve-failure is NOT a budget omission
        assertThat(section.truncated()).isFalse();
        assertThat(diagnostics).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("fragments.unresolved");
            assertThat(d.message()).contains("M1");
        });
    }

    @Test
    void callerFragmentsComeFirstAndDedupAnchorsByMapsTo() {
        Map<String, FragmentResult> bodies = Map.of(
                "M1", body("a/F.java", 1, 1, "auto-m1"),
                "M2", body("a/F.java", 2, 2, "auto-m2"));
        ReviewFragment callerM1 = new ReviewFragment("caller-1", "source", "M1", "a/F.java", "1-1",
                "java", "CALLER BODY");

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1", "M2"), List.of(callerM1), GENEROUS, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M1", "M2");
        assertThat(section.fragments().get(0).fragmentId()).isEqualTo("caller-1"); // the caller's, not auto
        assertThat(section.fragments().get(0).text()).isEqualTo("CALLER BODY");
        assertThat(section.fragments().get(1).text()).isEqualTo("auto-m2");
    }

    @Test
    void callerFragmentWithBlankMapsToIsKeptButDeduplicatesNothing() {
        Map<String, FragmentResult> bodies = Map.of("M1", body("a/F.java", 1, 1, "auto-m1"));
        ReviewFragment blank = new ReviewFragment("c", "source", "", "", "", "", "free text");

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1"), List.of(blank), GENEROUS, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("", "M1");
    }

    @Test
    void callerFragmentThatFitsConsumesBudgetAndLaterOverBudgetAnchorsAreOmitted() {
        Map<String, FragmentResult> bodies = Map.of(
                "M1", body("a/F.java", 1, 1, "auto"),  // 4 bytes (won't fit remaining 2)
                "M2", body("a/F.java", 2, 2, "auto")); // 4 bytes (won't fit remaining 2)
        // Caller body is 8 bytes, byte budget is 10 → caller fits, leaving 2 bytes; both anchors omitted.
        ReviewFragment caller = new ReviewFragment("c", "source", "other", "a/F.java", "1-1", "java",
                "12345678");

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1", "M2"), List.of(caller), 10, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("other");
        assertThat(section.omittedCount()).isEqualTo(2);
        assertThat(section.truncated()).isTrue();
        assertThat(section.followupHandle()).isEqualTo("get_code_fragment@artifactId=M1");
    }

    // ===== Feature 232: token budget + caller-fragment behavior change =====

    @Test
    void callerFragmentOverByteBudgetIsOmittedNotForceIncluded() {
        // Feature 232 deliberate behavior change: a caller fragment over the BYTE budget is now OMITTED by the
        // same rule as an auto anchor (pre-feature it was force-included past the budget — the overflow bug).
        Map<String, FragmentResult> bodies = Map.of("M1", body("a/F.java", 1, 1, "fits"));
        ReviewFragment caller = new ReviewFragment("c", "source", "other", "a/F.java", "1-1", "java",
                "123456789012"); // 12 bytes > budget 10

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1"), List.of(caller), 10, GENEROUS_TOKENS, resolver(bodies), sink());

        // The over-budget caller is NOT present; the fitting auto anchor IS (skip-and-continue past the caller).
        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M1");
        assertThat(section.omittedCount()).isEqualTo(1);
        assertThat(section.truncated()).isTrue();
        // firstOmitted for a caller fragment uses its mapsTo when present.
        assertThat(section.followupHandle()).isEqualTo("get_code_fragment@artifactId=other");
    }

    @Test
    void selectionIsBoundedByTheTokenBudgetWhenItIsTheTighterBound() {
        // Byte budget loose (1MB); token budget tight. Each body is "aaaaa" (5 chars) → estimateTokens=ceil(5/2.5)=2
        // plus PER_FRAGMENT_OVERHEAD_TOKENS(24) = 26 tokens per fragment. tokenBudget 60 admits 2 (52), rejects 3rd.
        Map<String, FragmentResult> bodies = Map.of(
                "M1", body("a/F.java", 1, 1, "aaaaa"),
                "M2", body("a/F.java", 2, 2, "aaaaa"),
                "M3", body("a/F.java", 3, 3, "aaaaa"));

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1", "M2", "M3"), List.of(), GENEROUS, 60, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M1", "M2");
        assertThat(section.omittedCount()).isEqualTo(1);
        assertThat(section.truncated()).isTrue();
        assertThat(section.followupHandle()).isEqualTo("get_code_fragment@artifactId=M3");
    }

    @Test
    void selectionStopsAtTheTighterOfByteAndTokenBudgets() {
        // Token budget loose; byte budget tight (binds first) — proves min(byte, token).
        Map<String, FragmentResult> bodies = Map.of(
                "M1", body("a/F.java", 1, 1, "aaa"),       // 3 bytes
                "M2", body("a/F.java", 2, 2, "bbbbbbbb"),  // 8 bytes (won't fit remaining 7)
                "M3", body("a/F.java", 3, 3, "cc"));       // 2 bytes (fits remaining 7)

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1", "M2", "M3"), List.of(), 10, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M1", "M3");
        assertThat(section.omittedCount()).isEqualTo(1);
    }

    @Test
    void zeroTokenBudgetAdmitsNoFragmentsAndCountsAllAsOmitted() {
        Map<String, FragmentResult> bodies = Map.of(
                "M1", body("a/F.java", 1, 1, "x"),
                "M2", body("a/F.java", 2, 2, "y"));

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1", "M2"), List.of(), GENEROUS, 0, resolver(bodies), sink());

        assertThat(section.fragments()).isEmpty();
        assertThat(section.omittedCount()).isEqualTo(2);
        assertThat(section.truncated()).isTrue();
        assertThat(section.followupHandle()).isEqualTo("get_code_fragment@artifactId=M1");
    }

    @Test
    void tokenBudgetedSelectionIsDeterministic() {
        Map<String, FragmentResult> bodies = Map.of(
                "M1", body("a/F.java", 1, 1, "aaaaa"),
                "M2", body("a/F.java", 2, 2, "aaaaa"),
                "M3", body("a/F.java", 3, 3, "aaaaa"));
        FragmentsSection a = ReviewFragmentSelector.select(
                List.of("M1", "M2", "M3"), List.of(), GENEROUS, 60, resolver(bodies), sink());
        FragmentsSection b = ReviewFragmentSelector.select(
                List.of("M1", "M2", "M3"), List.of(), GENEROUS, 60, resolver(bodies), sink());
        assertThat(a.fragments()).extracting(ReviewFragment::mapsTo)
                .isEqualTo(b.fragments().stream().map(ReviewFragment::mapsTo).toList());
        assertThat(a.omittedCount()).isEqualTo(b.omittedCount());
        assertThat(a.followupHandle()).isEqualTo(b.followupHandle());
    }

    @Test
    void anchorWhoseBodyExactlyFillsTheRemainingBudgetIsIncluded() {
        Map<String, FragmentResult> bodies = Map.of("M1", body("a/F.java", 1, 1, "abcde")); // 5 bytes

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("M1"), List.of(), 5, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments()).extracting(ReviewFragment::mapsTo).containsExactly("M1");
        assertThat(section.truncated()).isFalse();
        assertThat(section.omittedCount()).isEqualTo(0);
    }

    @Test
    void emptyAnchorsAndNoCallerFragmentsYieldPresentEmptySection() {
        FragmentsSection section = ReviewFragmentSelector.select(
                List.of(), List.of(), GENEROUS, GENEROUS_TOKENS, resolver(Map.of()), sink());

        assertThat(section.fragments()).isEmpty();
        assertThat(section.truncated()).isFalse();
        assertThat(section.omittedCount()).isEqualTo(0);
        assertThat(section.followupHandle()).isEmpty();
    }

    @Test
    void languageIsDerivedFromExtensionElseEmpty() {
        Map<String, FragmentResult> bodies = Map.of(
                "X", body("a/F.xml", 1, 1, "<x/>"),
                "N", body("a/NOEXT", 2, 2, "n"));

        FragmentsSection section = ReviewFragmentSelector.select(
                List.of("X", "N"), List.of(), GENEROUS, GENEROUS_TOKENS, resolver(bodies), sink());

        assertThat(section.fragments().get(0).language()).isEqualTo("xml");
        assertThat(section.fragments().get(1).language()).isEmpty();
    }

    // ===== helpers =====

    private static Function<String, Optional<FragmentResult>> resolver(Map<String, FragmentResult> bodies) {
        return id -> Optional.ofNullable(bodies.get(id));
    }

    private static java.util.function.Consumer<ReviewDiagnostic> sink() {
        return d -> { };
    }

    private static FragmentResult body(String path, int lineStart, int lineEnd, String content) {
        return new FragmentResult("id", "gen", path, lineStart, lineEnd, 0, content, false, "note", List.of());
    }
}
