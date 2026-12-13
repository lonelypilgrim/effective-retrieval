package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Feature 091a (C3): {@link TestScope#parse} ANY-fallback mapping and {@link TestScope#isInvalid} boundary signal. */
class TestScopeTest {

    @Test
    void parseMapsKnownValuesCaseInsensitively() {
        assertThat(TestScope.parse("PROD")).isEqualTo(TestScope.PROD);
        assertThat(TestScope.parse("prod")).isEqualTo(TestScope.PROD);
        assertThat(TestScope.parse("  Test  ")).isEqualTo(TestScope.TEST);
        assertThat(TestScope.parse("ANY")).isEqualTo(TestScope.ANY);
    }

    @Test
    void parseFallsBackToAnyForUnknownNullBlank() {
        assertThat(TestScope.parse("garbage")).isEqualTo(TestScope.ANY);
        assertThat(TestScope.parse(null)).isEqualTo(TestScope.ANY);
        assertThat(TestScope.parse("   ")).isEqualTo(TestScope.ANY);
    }

    @Test
    void isInvalidIsTrueOnlyForNonBlankUnknownValues() {
        assertThat(TestScope.isInvalid("garbage")).isTrue();
        assertThat(TestScope.isInvalid("PROD")).isFalse();
        assertThat(TestScope.isInvalid("test")).isFalse();
        assertThat(TestScope.isInvalid("ANY")).isFalse();
        assertThat(TestScope.isInvalid(null)).isFalse();
        assertThat(TestScope.isInvalid("  ")).isFalse();
    }
}
