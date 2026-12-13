package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a, M1): the shared {@link SourceLocations} parser, formerly duplicated (and drifted)
 * between {@link ReviewContextAssembler} and {@link LuceneReviewTargetSearch}. These assertions pin EACH
 * documented form so the two callers can never drift again.
 */
class SourceLocationsTest {

    // ===== sourcePath =====

    @Test
    void sourcePathOfBarePathReturnsPathVerbatim() {
        assertThat(SourceLocations.sourcePath("src/Main.java")).isEqualTo("src/Main.java");
    }

    @Test
    void sourcePathStripsStartEndLineSuffix() {
        assertThat(SourceLocations.sourcePath("src/Main.java:12:20")).isEqualTo("src/Main.java");
    }

    @Test
    void sourcePathStripsLPrefixedLineSuffix() {
        assertThat(SourceLocations.sourcePath("src/Main.java:L12")).isEqualTo("src/Main.java");
    }

    @Test
    void sourcePathOfNullOrBlankIsEmpty() {
        assertThat(SourceLocations.sourcePath(null)).isEmpty();
        assertThat(SourceLocations.sourcePath("   ")).isEmpty();
    }

    // ===== startLine =====

    @Test
    void startLineOfBarePathIsNull() {
        assertThat(SourceLocations.startLine("src/Main.java")).isNull();
    }

    @Test
    void startLineFromPathStartEndForm() {
        assertThat(SourceLocations.startLine("src/Main.java:12:20")).isEqualTo(12);
    }

    @Test
    void startLineStripsLeadingLPrefix() {
        assertThat(SourceLocations.startLine("src/Main.java:L42")).isEqualTo(42);
    }

    @Test
    void startLineTakesRangeStartFromStartDashEndForm() {
        assertThat(SourceLocations.startLine("src/Main.java:30-45")).isEqualTo(30);
    }

    @Test
    void startLineStripsLPrefixAndRangeTogether() {
        assertThat(SourceLocations.startLine("src/Main.java:L30-45")).isEqualTo(30);
    }

    @Test
    void startLineOfNonNumericLineTokenIsNull() {
        assertThat(SourceLocations.startLine("src/Main.java:abc")).isNull();
    }

    @Test
    void startLineOfNullIsNull() {
        assertThat(SourceLocations.startLine(null)).isNull();
    }
}
