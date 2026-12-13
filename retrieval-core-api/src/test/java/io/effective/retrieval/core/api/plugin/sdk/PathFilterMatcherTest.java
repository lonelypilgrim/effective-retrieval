package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 091b (F-3): unit tests for {@link PathFilterMatcher}.
 *
 * <p>Covers: null/blank sourceLocation semantics (unknown sentinel), :L-suffix stripping, OR-over-globs,
 * empty pathFilter no-op, and parity with the old legacyPathFilterMatches (null→false) vs old
 * pathFilterMatches (null→AntPathMatcher on "" → true for bare **) — both are now consistent
 * via PathFilterMatcher which treats null/blank as "" (matched only by bare **).
 */
class PathFilterMatcherTest {

    // ---- stripLSuffix ----

    @Test
    void stripLSuffixReturnsEmptyForNull() {
        assertThat(PathFilterMatcher.stripLSuffix(null)).isEqualTo("");
    }

    @Test
    void stripLSuffixStripsColonLSuffix() {
        assertThat(PathFilterMatcher.stripLSuffix("src/Foo.java:L10-L20")).isEqualTo("src/Foo.java");
        assertThat(PathFilterMatcher.stripLSuffix("src/Foo.java:L1")).isEqualTo("src/Foo.java");
    }

    @Test
    void stripLSuffixReturnsOriginalWhenNoSuffix() {
        assertThat(PathFilterMatcher.stripLSuffix("src/Foo.java")).isEqualTo("src/Foo.java");
    }

    // ---- null/blank sourceLocation: unknown sentinel semantics ----

    @Test
    void nullSourceLocationMatchesBareDoubleStar() {
        // Old legacyPathFilterMatches returned false for null; old pathFilterMatches(** , null)
        // returned true (AntPathMatcher("**").matches("") = true). PathFilterMatcher aligns both:
        // null/blank ≡ "" → matched by ** but not by more-specific globs.
        assertThat(PathFilterMatcher.matches(Set.of("**"), null)).isTrue();
    }

    @Test
    void emptyStringSourceLocationMatchesBareDoubleStar() {
        // "" → stripLSuffix("") = "" → AntPathMatcher("**").matches("") = true
        assertThat(PathFilterMatcher.matches(Set.of("**"), "")).isTrue();
    }

    @Test
    void nullSourceLocationDoesNotMatchSpecificGlob() {
        // null (unknown sentinel) does NOT match **/*.java — it has no extension
        assertThat(PathFilterMatcher.matches(Set.of("**/*.java"), null)).isFalse();
        assertThat(PathFilterMatcher.matches(Set.of("**/service/**"), null)).isFalse();
        assertThat(PathFilterMatcher.matches(Set.of("src/**"), null)).isFalse();
    }

    @Test
    void emptyStringSourceLocationDoesNotMatchSpecificGlob() {
        assertThat(PathFilterMatcher.matches(Set.of("**/*.java"), "")).isFalse();
        assertThat(PathFilterMatcher.matches(Set.of("src/**"), "")).isFalse();
    }

    // ---- empty pathFilter = no-op ----

    @Test
    void emptyPathFilterReturnsTrueAlways() {
        assertThat(PathFilterMatcher.matches(Set.of(), null)).isTrue();
        assertThat(PathFilterMatcher.matches(Set.of(), "src/Foo.java")).isTrue();
        assertThat(PathFilterMatcher.matches(null, "src/Foo.java")).isTrue();
    }

    // ---- :L suffix stripping ----

    @Test
    void locationWithLSuffixIsMatchedAfterStrip() {
        assertThat(PathFilterMatcher.matches(Set.of("**/*.java"), "src/Foo.java:L10-L20")).isTrue();
        assertThat(PathFilterMatcher.matches(Set.of("**/*.java"), "src/Foo.java:L1")).isTrue();
    }

    // ---- OR-over-globs ----

    @Test
    void orOverGlobsMatchesWhenAnyGlobMatches() {
        Set<String> filter = Set.of("**/service/**", "**/*.ftl");
        assertThat(PathFilterMatcher.matches(filter, "src/main/java/com/example/service/Foo.java")).isTrue();
        assertThat(PathFilterMatcher.matches(filter, "src/main/templates/view.ftl")).isTrue();
        assertThat(PathFilterMatcher.matches(filter, "src/main/java/com/example/repo/Repo.java")).isFalse();
    }

    // ---- normal matching ----

    @Test
    void normalPathMatchesGlob() {
        assertThat(PathFilterMatcher.matches(Set.of("**/*.java"), "src/main/Foo.java")).isTrue();
        assertThat(PathFilterMatcher.matches(Set.of("**/*.java"), "src/main/Foo.xml")).isFalse();
    }

    @Test
    void pathWithoutMatchingGlobReturnsFalse() {
        assertThat(PathFilterMatcher.matches(Set.of("**/service/**"), "src/main/repo/Repo.java")).isFalse();
    }
}
