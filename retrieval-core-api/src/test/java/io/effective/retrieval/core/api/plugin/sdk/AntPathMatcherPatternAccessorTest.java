package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Feature 317 (research D2) — {@link AntPathMatcher} must retain the glob it was built from.
 *
 * <p>Before this feature the source string was discarded at construction (only the compiled
 * {@link java.util.regex.Pattern} survived), so a {@code FileSelector} could report <em>that</em> a
 * path was excluded but never <em>which glob</em> excluded it. The accessor is the minimal fix and
 * lives here, on the object that owns the pattern, rather than as a parallel list on
 * {@code FileSelector} — {@code FileSelector.compile} filters blank patterns, so a parallel list
 * would have to reproduce that filter to stay index-aligned and could silently desync.
 */
class AntPathMatcherPatternAccessorTest {

    @Test
    void pattern_returns_the_exact_glob_the_matcher_was_built_from() {
        assertThat(new AntPathMatcher("vendor/**").pattern()).isEqualTo("vendor/**");
        assertThat(new AntPathMatcher("**/generated/**").pattern()).isEqualTo("**/generated/**");
        assertThat(new AntPathMatcher("src/main/java/App.java").pattern())
                .isEqualTo("src/main/java/App.java");
    }

    @Test
    void pattern_is_returned_verbatim_and_not_the_compiled_regex() {
        // The regex translation of "vendor/**" is "^vendor(?:/.*)?$"; leaking that to an operator
        // diagnostic would be actively misleading, so pin that the raw glob comes back.
        String glob = "vendor/**";
        AntPathMatcher matcher = new AntPathMatcher(glob);

        assertThat(matcher.pattern()).isEqualTo(glob);
        assertThat(matcher.pattern()).doesNotContain("^", "(?:", "$");
    }

    @Test
    void adding_the_accessor_does_not_change_matching_behaviour() {
        AntPathMatcher matcher = new AntPathMatcher("vendor/**");

        assertThat(matcher.matches("vendor")).isTrue();
        assertThat(matcher.matches("vendor/Excluded.java")).isTrue();
        assertThat(matcher.matches("vendor/deep/Nested.java")).isTrue();
        assertThat(matcher.matches("src/App.java")).isFalse();
        assertThat(matcher.matches(null)).isFalse();
    }

    @Test
    void null_pattern_still_rejected_at_construction() {
        assertThatThrownBy(() -> new AntPathMatcher(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("antPattern");
    }
}
