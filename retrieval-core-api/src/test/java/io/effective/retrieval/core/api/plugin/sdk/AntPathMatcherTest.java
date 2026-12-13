package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Ported verbatim (feature 070) from spring-security's {@code AntUrlPatternMatcherTest}
 * when the matcher was promoted to the SDK. Asserts unchanged glob semantics.
 */
class AntPathMatcherTest {

    @Test
    void literalPathMatchesExact() {
        AntPathMatcher m = new AntPathMatcher("/admin/customers");

        assertThat(m.matches("/admin/customers")).isTrue();
        assertThat(m.matches("/admin/customers/")).isFalse();
        assertThat(m.matches("/admin/customer")).isFalse();
        assertThat(m.matches("/admin")).isFalse();
    }

    @Test
    void singleStarMatchesOneSegmentNoSlash() {
        AntPathMatcher m = new AntPathMatcher("/admin/*");

        assertThat(m.matches("/admin/customers")).isTrue();
        assertThat(m.matches("/admin/orders")).isTrue();
        assertThat(m.matches("/admin/customers/123")).isFalse(); // * doesn't cross /
        assertThat(m.matches("/admin/")).isTrue();               // * allows empty
    }

    @Test
    void doubleStarMatchesAnyDepth() {
        AntPathMatcher m = new AntPathMatcher("/admin/**");

        assertThat(m.matches("/admin/customers")).isTrue();
        assertThat(m.matches("/admin/customers/123")).isTrue();
        assertThat(m.matches("/admin/customers/123/edit")).isTrue();
        assertThat(m.matches("/admin")).isTrue();    // ** matches zero segments
        assertThat(m.matches("/admin/")).isTrue();
        assertThat(m.matches("/notadmin/x")).isFalse();
    }

    @Test
    void questionMarkMatchesSingleNonSlashChar() {
        AntPathMatcher m = new AntPathMatcher("/v?/users");

        assertThat(m.matches("/v1/users")).isTrue();
        assertThat(m.matches("/v2/users")).isTrue();
        assertThat(m.matches("/v12/users")).isFalse(); // ? is single char only
        assertThat(m.matches("/v/users")).isFalse();   // ? requires one char
    }

    @Test
    void regexMetacharactersAreEscaped() {
        AntPathMatcher m = new AntPathMatcher("/foo.bar+baz");

        assertThat(m.matches("/foo.bar+baz")).isTrue();
        assertThat(m.matches("/fooXbarYbaz")).isFalse(); // . and + are LITERAL not regex
    }

    @Test
    void nullPathReturnsFalseWithoutThrowing() {
        AntPathMatcher m = new AntPathMatcher("/anything");

        assertThat(m.matches(null)).isFalse();
    }

    @Test
    void rootPatternMatchesAllPaths() {
        AntPathMatcher m = new AntPathMatcher("/**");

        assertThat(m.matches("/admin")).isTrue();
        assertThat(m.matches("/a/b/c")).isTrue();
        assertThat(m.matches("/")).isTrue();
        assertThat(m.matches("")).isTrue(); // /** matches anything including empty
    }

    @Test
    void midPathDoubleStarMatchesZeroOrMoreSegments() {
        // "/**/" in the middle of a pattern is a distinct toRegex branch (the
        // mid-slash case), separate from a trailing "/**".
        AntPathMatcher m = new AntPathMatcher("/api/**/edit");

        assertThat(m.matches("/api/users/123/edit")).isTrue();
        assertThat(m.matches("/api/edit")).isTrue();        // ** matches zero segments
        assertThat(m.matches("/api/users/edit")).isTrue();
        assertThat(m.matches("/api/users/123/view")).isFalse();
    }

    @Test
    void nullPatternRejected() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new AntPathMatcher(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
