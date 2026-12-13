package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 130 US2: {@link SourceLocationDeriver#deriveFromSourceLocation(String)} — the Tier 4/5/6
 * string-only path used by composite tools (impact/trace/flow) that carry a flat {@code sourceLocation}
 * string rather than a full {@link Artifact}. Honest precision labels per tier.
 */
class SourceLocationDeriverStringTest {

    @Test
    void rangeSuffix_yieldsDerivedFromSourceLocation() {
        SourceLocation loc = SourceLocationDeriver.deriveFromSourceLocation("api/src/Foo.java:L18-L58");
        assertThat(loc.path()).isEqualTo("api/src/Foo.java");
        assertThat(loc.startLine()).isEqualTo(18);
        assertThat(loc.endLine()).isEqualTo(58);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DERIVED_FROM_SOURCE_LOCATION);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
    }

    @Test
    void singleLineSuffix_collapsesStartEqualsEnd() {
        SourceLocation loc = SourceLocationDeriver.deriveFromSourceLocation("api/src/Foo.java:L42");
        assertThat(loc.startLine()).isEqualTo(42);
        assertThat(loc.endLine()).isEqualTo(42);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DERIVED_FROM_SOURCE_LOCATION);
    }

    @Test
    void barePath_isFileOnlyFromSourceLocationString() {
        SourceLocation loc = SourceLocationDeriver.deriveFromSourceLocation("api/src/Foo.java");
        assertThat(loc.path()).isEqualTo("api/src/Foo.java");
        assertThat(loc.startLine()).isNull();
        assertThat(loc.endLine()).isNull();
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.FILE_ONLY);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
    }

    @Test
    void nullOrBlank_isUnknownNone() {
        for (String input : new String[] {null, "", "   "}) {
            SourceLocation loc = SourceLocationDeriver.deriveFromSourceLocation(input);
            assertThat(loc.path()).as("input=%s", input).isNull();
            assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.UNKNOWN);
            assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.NONE);
        }
    }
}
