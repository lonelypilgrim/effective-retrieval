package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T003): {@link SourceLocation} record invariants validated by the compact constructor.
 * Exact assertions on line equality conditions; no vague non-null checks.
 */
class SourceLocationTest {

    // --- ARTIFACT_RANGE ---

    @Test
    void artifactRangeRequiresEndLineGreaterThanStartLine() {
        // arrange + act: valid range
        SourceLocation loc = new SourceLocation("src/Foo.java", 10, 50, RangePrecision.ARTIFACT_RANGE,
                CoordinateSource.PRIMARY_EVIDENCE);

        // assert: exact values preserved
        assertThat(loc.path()).isEqualTo("src/Foo.java");
        assertThat(loc.startLine()).isEqualTo(10);
        assertThat(loc.endLine()).isEqualTo(50);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.ARTIFACT_RANGE);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
    }

    @Test
    void artifactRangeRejectsEndLineEqualToStartLine() {
        // ARTIFACT_RANGE with start==end is invalid — that is DECLARATION_LINE territory
        assertThatThrownBy(() ->
                new SourceLocation("src/Foo.java", 10, 10, RangePrecision.ARTIFACT_RANGE,
                        CoordinateSource.PRIMARY_EVIDENCE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ARTIFACT_RANGE");
    }

    @Test
    void artifactRangeRejectsNullLines() {
        // lines must be non-null for ARTIFACT_RANGE
        assertThatThrownBy(() ->
                new SourceLocation("src/Foo.java", null, null, RangePrecision.ARTIFACT_RANGE,
                        CoordinateSource.PRIMARY_EVIDENCE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ARTIFACT_RANGE");
    }

    // --- DECLARATION_LINE ---

    @Test
    void declarationLineRequiresStartEqualsEnd() {
        // arrange + act: valid declaration line (start == end)
        SourceLocation loc = new SourceLocation("src/Bar.java", 42, 42, RangePrecision.DECLARATION_LINE,
                CoordinateSource.PRIMARY_EVIDENCE);

        // assert
        assertThat(loc.startLine()).isEqualTo(42);
        assertThat(loc.endLine()).isEqualTo(42);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DECLARATION_LINE);
    }

    @Test
    void declarationLineRejectsStartNotEqualEnd() {
        // DECLARATION_LINE with start != end is invalid
        assertThatThrownBy(() ->
                new SourceLocation("src/Bar.java", 10, 50, RangePrecision.DECLARATION_LINE,
                        CoordinateSource.PRIMARY_EVIDENCE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DECLARATION_LINE");
    }

    @Test
    void declarationLineRejectsNullLines() {
        // DECLARATION_LINE requires non-null lines
        assertThatThrownBy(() ->
                new SourceLocation("src/Bar.java", null, null, RangePrecision.DECLARATION_LINE,
                        CoordinateSource.PRIMARY_EVIDENCE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DECLARATION_LINE");
    }

    // --- FILE_ONLY ---

    @Test
    void fileOnlyRequiresNullLines() {
        // arrange + act: valid FILE_ONLY
        SourceLocation loc = new SourceLocation("src/Baz.java", null, null, RangePrecision.FILE_ONLY,
                CoordinateSource.PRIMARY_EVIDENCE);

        // assert
        assertThat(loc.path()).isEqualTo("src/Baz.java");
        assertThat(loc.startLine()).isNull();
        assertThat(loc.endLine()).isNull();
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.FILE_ONLY);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
    }

    @Test
    void fileOnlySourceLocationStringVariant() {
        // FILE_ONLY may come from SOURCE_LOCATION_STRING too (tier 5)
        SourceLocation loc = new SourceLocation("src/Config.xml", null, null, RangePrecision.FILE_ONLY,
                CoordinateSource.SOURCE_LOCATION_STRING);

        assertThat(loc.startLine()).isNull();
        assertThat(loc.endLine()).isNull();
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
    }

    @Test
    void fileOnlyRejectsNonNullLines() {
        // FILE_ONLY with any line is invalid
        assertThatThrownBy(() ->
                new SourceLocation("src/Baz.java", 10, null, RangePrecision.FILE_ONLY,
                        CoordinateSource.PRIMARY_EVIDENCE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("FILE_ONLY");
    }

    // --- UNKNOWN ---

    @Test
    void unknownRequiresNullLines() {
        // arrange + act: valid UNKNOWN — no path, no lines
        SourceLocation loc = new SourceLocation(null, null, null, RangePrecision.UNKNOWN,
                CoordinateSource.NONE);

        // assert
        assertThat(loc.path()).isNull();
        assertThat(loc.startLine()).isNull();
        assertThat(loc.endLine()).isNull();
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.UNKNOWN);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.NONE);
    }

    @Test
    void unknownRejectsNonNullLines() {
        assertThatThrownBy(() ->
                new SourceLocation(null, 1, null, RangePrecision.UNKNOWN, CoordinateSource.NONE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("UNKNOWN");
    }

    // --- DERIVED_FROM_SOURCE_LOCATION ---

    @Test
    void derivedFromSourceLocationRange() {
        // arrange + act: parsed range (start < end)
        SourceLocation loc = new SourceLocation("db/schema.sql", 18, 58,
                RangePrecision.DERIVED_FROM_SOURCE_LOCATION, CoordinateSource.SOURCE_LOCATION_STRING);

        // assert
        assertThat(loc.startLine()).isEqualTo(18);
        assertThat(loc.endLine()).isEqualTo(58);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DERIVED_FROM_SOURCE_LOCATION);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
    }

    @Test
    void derivedFromSourceLocationSingleLine() {
        // single-line parsed (start == end allowed for DERIVED_FROM_SOURCE_LOCATION)
        SourceLocation loc = new SourceLocation("db/schema.sql", 42, 42,
                RangePrecision.DERIVED_FROM_SOURCE_LOCATION, CoordinateSource.SOURCE_LOCATION_STRING);

        assertThat(loc.startLine()).isEqualTo(42);
        assertThat(loc.endLine()).isEqualTo(42);
    }

    @Test
    void derivedFromSourceLocationRejectsNullLines() {
        // DERIVED_FROM_SOURCE_LOCATION always has non-null lines (by derivation rule)
        assertThatThrownBy(() ->
                new SourceLocation("path.java", null, null,
                        RangePrecision.DERIVED_FROM_SOURCE_LOCATION, CoordinateSource.SOURCE_LOCATION_STRING))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DERIVED_FROM_SOURCE_LOCATION");
    }

    // --- endLine < startLine guard (reuses Evidence invariant) ---

    @Test
    void rejectsEndLineLessThanStartLine() {
        // This guard applies regardless of precision for any non-null lines
        assertThatThrownBy(() ->
                new SourceLocation("src/X.java", 50, 10, RangePrecision.ARTIFACT_RANGE,
                        CoordinateSource.PRIMARY_EVIDENCE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- rangePrecision and coordinateSource must not be null ---

    @Test
    void rejectsNullRangePrecision() {
        assertThatThrownBy(() ->
                new SourceLocation("src/X.java", null, null, null, CoordinateSource.NONE))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsNullCoordinateSource() {
        assertThatThrownBy(() ->
                new SourceLocation("src/X.java", null, null, RangePrecision.FILE_ONLY, null))
                .isInstanceOf(NullPointerException.class);
    }

    // --- 127 review C1: path invariants per precision ---

    @Test
    void rejectsFileOnlyWithNullPath() {
        assertThatThrownBy(() ->
                new SourceLocation(null, null, null, RangePrecision.FILE_ONLY, CoordinateSource.PRIMARY_EVIDENCE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("FILE_ONLY requires a non-null");
    }

    @Test
    void rejectsFileOnlyWithBlankPath() {
        assertThatThrownBy(() ->
                new SourceLocation("  ", null, null, RangePrecision.FILE_ONLY, CoordinateSource.SOURCE_LOCATION_STRING))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsUnknownWithNonNullPath() {
        assertThatThrownBy(() ->
                new SourceLocation("src/X.java", null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("UNKNOWN requires a null path");
    }

    @Test
    void acceptsUnknownWithNullPath() {
        SourceLocation loc = new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
        assertThat(loc.path()).isNull();
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.UNKNOWN);
    }
}
