package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Feature 179 (T042 / US5 / FR-038): the {@link DetailLevel} enum and its parse path.
 * {@code STANDARD} is the single default; {@code summary}/{@code standard}/{@code full} parse
 * case-insensitively; an unknown non-blank value is rejected (it MUST NOT silently fall back);
 * a null/blank value defaults to STANDARD (a missing control, not an error). Also documents/asserts
 * the legacy migration mapping {@code Projection.FULL→FULL}, {@code Projection.CONCISE→STANDARD}.
 */
class DetailLevelTest {

    @Test
    void enumHasExactlySummaryStandardFull() {
        assertThat(DetailLevel.values())
                .containsExactly(DetailLevel.SUMMARY, DetailLevel.STANDARD, DetailLevel.FULL);
    }

    @Test
    void parseIsCaseInsensitiveForKnownValues() {
        assertThat(DetailLevel.parse("summary")).isEqualTo(DetailLevel.SUMMARY);
        assertThat(DetailLevel.parse("SUMMARY")).isEqualTo(DetailLevel.SUMMARY);
        assertThat(DetailLevel.parse("standard")).isEqualTo(DetailLevel.STANDARD);
        assertThat(DetailLevel.parse("STANDARD")).isEqualTo(DetailLevel.STANDARD);
        assertThat(DetailLevel.parse("Full")).isEqualTo(DetailLevel.FULL);
        assertThat(DetailLevel.parse("FULL")).isEqualTo(DetailLevel.FULL);
        assertThat(DetailLevel.parse("  full  ")).isEqualTo(DetailLevel.FULL);
    }

    @Test
    void nullOrBlankParsesToTheStandardDefault() {
        assertThat(DetailLevel.parse(null)).isEqualTo(DetailLevel.STANDARD);
        assertThat(DetailLevel.parse("")).isEqualTo(DetailLevel.STANDARD);
        assertThat(DetailLevel.parse("   ")).isEqualTo(DetailLevel.STANDARD);
    }

    @Test
    void unknownValueIsRejectedAndDoesNotFallBackToADefault() {
        assertThatThrownBy(() -> DetailLevel.parse("brief"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detailLevel");
        assertThatThrownBy(() -> DetailLevel.parse("concise"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detailLevel");
    }

    /**
     * The legacy {@code Projection} migration map (FR-038): {@code FULL→FULL}, {@code CONCISE→STANDARD}.
     * STANDARD is the new single default replacing CONCISE-as-effective-default. This documents the
     * intent so the byte-preservation reasoning in the tool migration is explicit.
     */
    @Test
    void migrationMappingDocumented() {
        // CONCISE (legacy compact default) maps to STANDARD (new compact default).
        assertThat(DetailLevel.parse(null)).isEqualTo(DetailLevel.STANDARD);
        // FULL maps to FULL.
        assertThat(DetailLevel.parse("full")).isEqualTo(DetailLevel.FULL);
        // SUMMARY is the additive strip-detail level (no legacy equivalent).
        assertThat(DetailLevel.parse("summary")).isEqualTo(DetailLevel.SUMMARY);
    }
}
