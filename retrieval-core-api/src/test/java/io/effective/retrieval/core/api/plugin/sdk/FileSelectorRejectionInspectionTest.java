package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 317 (FR-004, research D2) — the additive rejection-inspection API.
 *
 * <p>{@link FileSelector#accepts(String)} answers <em>whether</em> a path was rejected;
 * {@link FileSelector#inspectRejection(String)} answers <em>which rule</em> rejected it, which is
 * what a query-time exclusion diagnostic must name. The two must never disagree, and the inspection
 * must be a pure read: it may not change what {@code accepts} returns for any input.
 *
 * <p>The exclude branch reports the <b>first matching pattern in declared list order</b>. The
 * include branch reports {@code INCLUDE_MISS} with <b>no pattern</b>, because an include-miss means
 * no pattern admitted the path — there is no matched pattern to name, and reporting "the first
 * include" would name a pattern that did not decide anything (spec FR-004).
 */
class FileSelectorRejectionInspectionTest {

    @Test
    void accepted_path_reports_no_rejection() {
        FileSelector selector = FileSelector.of(List.of(), List.of("vendor/**"));

        assertThat(selector.accepts("src/main/java/App.java")).isTrue();
        assertThat(selector.inspectRejection("src/main/java/App.java")).isNull();
    }

    @Test
    void excluded_path_names_the_matching_glob() {
        FileSelector selector = FileSelector.of(List.of(), List.of("vendor/**"));

        assertThat(selector.accepts("vendor/Excluded.java")).isFalse();

        FileSelector.Rejection rejection = selector.inspectRejection("vendor/Excluded.java");
        assertThat(rejection).isNotNull();
        assertThat(rejection.reason()).isEqualTo(FileSelector.RejectionReason.EXCLUDE_MATCH);
        assertThat(rejection.pattern()).isEqualTo("vendor/**");
    }

    @Test
    void exclude_reports_the_FIRST_matching_pattern_in_declared_order() {
        // Both globs match; the contract is declared order, not "most specific" and not whichever
        // the underlying loop happens to reach. A reversed list must report the other pattern.
        FileSelector first = FileSelector.of(List.of(), List.of("vendor/**", "**/Excluded.java"));
        FileSelector reversed = FileSelector.of(List.of(), List.of("**/Excluded.java", "vendor/**"));

        assertThat(first.inspectRejection("vendor/Excluded.java").pattern()).isEqualTo("vendor/**");
        assertThat(reversed.inspectRejection("vendor/Excluded.java").pattern())
                .isEqualTo("**/Excluded.java");
    }

    @Test
    void include_miss_carries_no_pattern_even_with_several_includes() {
        // >= 2 include patterns deliberately (spec US1 AC5): a single-pattern fixture would pass
        // whether pattern() is correctly null or wrongly set to "the only include".
        FileSelector selector =
                FileSelector.of(List.of("src/main/**", "src/test/**"), List.of());

        assertThat(selector.accepts("docs/Guide.java")).isFalse();

        FileSelector.Rejection rejection = selector.inspectRejection("docs/Guide.java");
        assertThat(rejection).isNotNull();
        assertThat(rejection.reason()).isEqualTo(FileSelector.RejectionReason.INCLUDE_MISS);
        assertThat(rejection.pattern()).isNull();
    }

    @Test
    void exclude_outranks_include_miss_when_both_would_reject() {
        // accepts() evaluates excludes before includes, so inspection must agree: a path that is
        // both outside the includes AND matched by an exclude reports EXCLUDE_MATCH.
        FileSelector selector =
                FileSelector.of(List.of("src/main/**"), List.of("vendor/**"));

        assertThat(selector.accepts("vendor/Excluded.java")).isFalse();
        assertThat(selector.inspectRejection("vendor/Excluded.java").reason())
                .isEqualTo(FileSelector.RejectionReason.EXCLUDE_MATCH);
    }

    @Test
    void included_path_that_matches_an_include_reports_no_rejection() {
        FileSelector selector =
                FileSelector.of(List.of("src/main/**", "src/test/**"), List.of("vendor/**"));

        assertThat(selector.accepts("src/test/AppTest.java")).isTrue();
        assertThat(selector.inspectRejection("src/test/AppTest.java")).isNull();
    }

    @Test
    void acceptAll_singleton_never_reports_a_rejection() {
        // FileSelector.of(empty, empty) returns the shared ACCEPT_ALL instance; inspection must be
        // well-defined on it rather than throwing or reporting a phantom rule.
        assertThat(FileSelector.acceptAll().inspectRejection("anything/at/all.java")).isNull();
        assertThat(FileSelector.of(List.of(), List.of()).inspectRejection("x.java")).isNull();
    }

    @Test
    void null_path_is_rejected_by_accepts_and_reports_no_nameable_rule() {
        FileSelector selector = FileSelector.of(List.of(), List.of("vendor/**"));

        assertThat(selector.accepts(null)).isFalse();
        // No rule rejected it — it is not a path. Reporting a glob here would be a fabrication.
        assertThat(selector.inspectRejection(null)).isNull();
    }

    @Test
    void blank_patterns_are_ignored_by_inspection_exactly_as_they_are_by_accepts() {
        // compile() filters null/blank patterns. Inspection reads the same compiled list, so the
        // reported index can never point at a pattern accepts() does not evaluate.
        FileSelector selector =
                FileSelector.of(List.of(), java.util.Arrays.asList("  ", null, "vendor/**"));

        assertThat(selector.accepts("vendor/Excluded.java")).isFalse();
        assertThat(selector.inspectRejection("vendor/Excluded.java").pattern())
                .isEqualTo("vendor/**");
    }

    @Test
    void inspection_agrees_with_accepts_across_a_matrix_of_paths() {
        FileSelector selector =
                FileSelector.of(List.of("src/**"), List.of("**/generated/**"));

        List<String> paths = List.of(
                "src/main/java/App.java",
                "src/main/generated/Gen.java",
                "docs/readme.java",
                "src/test/java/AppTest.java");

        for (String path : paths) {
            boolean accepted = selector.accepts(path);
            FileSelector.Rejection rejection = selector.inspectRejection(path);
            assertThat(accepted)
                    .as("accepts(%s) must be true exactly when inspectRejection is null", path)
                    .isEqualTo(rejection == null);
        }
    }

    // --- the one-directional guarantee -------------------------------------------------------
    // A non-null Rejection implies accepts()==false. The converse does NOT hold: the predicate-
    // based factories override accepts() with a rule no glob can name, and inventing a rule name
    // for those is exactly the false-claim FR-004's proof rule forbids.

    @Test
    void a_reported_rejection_always_implies_the_path_was_actually_rejected() {
        // The safe direction, made airtight by the accepts()-first guard: whatever a subclass does,
        // a path the selector ACCEPTS can never be reported as excluded.
        FileSelector refined = FileSelector.of(List.of(), List.of("vendor/**"))
                .refinedBy(FileSelector.matchingExactly(java.util.Set.of("vendor/Excluded.java")));

        for (String path : List.of("vendor/Excluded.java", "src/App.java", "vendor/Other.java")) {
            if (refined.inspectRejection(path) != null) {
                assertThat(refined.accepts(path))
                        .as("a reported rejection for %s must mean accepts() is false", path)
                        .isFalse();
            }
        }
    }

    @Test
    void predicate_only_rejection_reports_no_nameable_rule_rather_than_inventing_one() {
        // matching() rejects via a predicate; no include/exclude glob explains it. The honest
        // answer is null ("no exclusion claim can be made"), NOT a fabricated pattern.
        FileSelector predicate = FileSelector.matching(path -> path.startsWith("src/"));

        assertThat(predicate.accepts("docs/Guide.java")).isFalse();
        assertThat(predicate.inspectRejection("docs/Guide.java")).isNull();
    }

    @Test
    void exactly_matching_selector_rejection_reports_no_nameable_rule() {
        FileSelector exact = FileSelector.matchingExactly(java.util.Set.of("src/App.java"));

        assertThat(exact.accepts("src/Other.java")).isFalse();
        assertThat(exact.inspectRejection("src/Other.java")).isNull();
    }
}
