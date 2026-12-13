package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 520 (FR-002): the two overlap counts behind a dotted name's near-miss order. Segments are the root-locale
 * lowercase of the string split on {@code .}; a null or blank stored name shares nothing.
 */
class QualifiedNameOverlapTest {

    @Test
    void equalNamesShareEverySegmentFromBothEnds() {
        assertThat(QualifiedNameOverlap.sharedSuffix("com.acme.Outer.Builder", "com.acme.Outer.Builder")).isEqualTo(4);
        assertThat(QualifiedNameOverlap.sharedPrefix("com.acme.Outer.Builder", "com.acme.Outer.Builder")).isEqualTo(4);
    }

    @Test
    void aWrongPackageSegmentSplitsTheNameIntoASharedHeadAndASharedTail() {
        String stored = "com.acme.ledger.Outer.Builder";
        String written = "com.acme.zz514.Outer.Builder";

        assertThat(QualifiedNameOverlap.sharedSuffix(stored, written)).isEqualTo(2);
        assertThat(QualifiedNameOverlap.sharedPrefix(stored, written)).isEqualTo(2);
    }

    @Test
    void disjointNamesShareNothing() {
        assertThat(QualifiedNameOverlap.sharedSuffix("org.other.Thing", "com.acme.Builder")).isZero();
        assertThat(QualifiedNameOverlap.sharedPrefix("org.other.Thing", "com.acme.Builder")).isZero();
    }

    @Test
    void segmentsCompareCaseInsensitively() {
        assertThat(QualifiedNameOverlap.sharedSuffix("COM.Acme.OUTER.builder", "com.acme.zz.Outer.Builder"))
                .isEqualTo(2);
        assertThat(QualifiedNameOverlap.sharedPrefix("COM.Acme.OUTER.builder", "com.acme.zz.Outer.Builder"))
                .isEqualTo(2);
    }

    @Test
    void aSegmentMatchesWholeNeverByItsEnd() {
        // "subledger" ends with "ledger" but is a different segment.
        assertThat(QualifiedNameOverlap.sharedSuffix("a.subledger.Invoice", "b.ledger.Invoice")).isEqualTo(1);
        assertThat(QualifiedNameOverlap.sharedPrefix("acme.x.Invoice", "acmecorp.x.Invoice")).isZero();
    }

    @Test
    void aMembersLastSegmentNeverEqualsTheWrittenTypesLastSegment() {
        String written = "com.acme.zz.Invoice";

        assertThat(QualifiedNameOverlap.sharedSuffix("com.acme.ledger.Invoice#<init>()", written)).isZero();
        assertThat(QualifiedNameOverlap.sharedSuffix("com.acme.ledger.X#invoice(com.acme.Invoice)", written))
                .as("a dotted parameter type is not the member's own last segment")
                .isZero();
        assertThat(QualifiedNameOverlap.sharedPrefix("com.acme.ledger.Invoice#<init>()", written)).isEqualTo(2);
    }

    @Test
    void aWrittenNameLongerThanTheStoredOneCountsOnlyWhatOverlaps() {
        assertThat(QualifiedNameOverlap.sharedSuffix("Outer.Builder", "com.acme.zz.Outer.Builder")).isEqualTo(2);
        assertThat(QualifiedNameOverlap.sharedPrefix("com.acme", "com.acme.zz.Outer.Builder")).isEqualTo(2);
        assertThat(QualifiedNameOverlap.sharedSuffix("com.acme.zz.Outer.Builder", "Builder")).isEqualTo(1);
    }

    @Test
    void aNullOrBlankNameOnEitherSideSharesNothing() {
        for (String blank : new String[] {null, "", "   "}) {
            assertThat(QualifiedNameOverlap.sharedSuffix(blank, "com.acme.Builder")).as("stored=%s", blank).isZero();
            assertThat(QualifiedNameOverlap.sharedPrefix(blank, "com.acme.Builder")).as("stored=%s", blank).isZero();
            assertThat(QualifiedNameOverlap.sharedSuffix("com.acme.Builder", blank)).as("written=%s", blank).isZero();
            assertThat(QualifiedNameOverlap.sharedPrefix("com.acme.Builder", blank)).as("written=%s", blank).isZero();
        }
    }

    @Test
    void emptySegmentsAreSegmentsSoAStrayDotDoesNotShiftTheCount() {
        // split(-1) keeps trailing empties: "a.b." has segments [a, b, ""], which shares no suffix with "a.b".
        assertThat(QualifiedNameOverlap.sharedSuffix("a.b.", "a.b")).isZero();
        assertThat(QualifiedNameOverlap.sharedPrefix("a.b.", "a.b")).isEqualTo(2);
    }

    // --- feature 521: a stored qualified name's owner ---------------------------------------------------------------

    @Test
    void aMembersOwnerIsEverythingBeforeTheHash() {
        assertThat(QualifiedNameOverlap.owner("com.acme.Outer#build()")).isEqualTo("com.acme.Outer");
        assertThat(QualifiedNameOverlap.owner("com.acme.Outer#total")).isEqualTo("com.acme.Outer");
        assertThat(QualifiedNameOverlap.owner("com.acme.Outer.Builder#<init>()")).isEqualTo("com.acme.Outer.Builder");
    }

    @Test
    void theHashWinsOverADotInTheParameterList() {
        // The last dot of "a.B#c(d.E)" is inside the parameters; cutting there would give "a.B#c(d".
        assertThat(QualifiedNameOverlap.owner("a.B#c(d.E)")).isEqualTo("a.B");
        assertThat(QualifiedNameOverlap.owner("a.X#build(com.acme.ledger.Outer.Inner)")).isEqualTo("a.X");
    }

    @Test
    void aTypesOwnerIsEverythingBeforeTheLastDot() {
        assertThat(QualifiedNameOverlap.owner("com.acme.Outer.Builder")).isEqualTo("com.acme.Outer");
        assertThat(QualifiedNameOverlap.owner("a.B")).isEqualTo("a");
    }

    @Test
    void aNameWithNoSeparatorOrNoTextHasAnEmptyOwner() {
        assertThat(QualifiedNameOverlap.owner("Builder")).isEmpty();
        assertThat(QualifiedNameOverlap.owner("")).isEmpty();
        assertThat(QualifiedNameOverlap.owner("   ")).isEmpty();
        assertThat(QualifiedNameOverlap.owner(null)).isEmpty();
    }

    @Test
    void aDocSectionsOwnerIsItsPath() {
        assertThat(QualifiedNameOverlap.owner("docs/guide.md#build")).isEqualTo("docs/guide.md");
    }

    @Test
    void anEmptyOwnerSharesNothingWithAWrittenOwner() {
        assertThat(QualifiedNameOverlap.sharedSuffix(QualifiedNameOverlap.owner("Builder"), "com.acme.Outer")).isZero();
        assertThat(QualifiedNameOverlap.sharedPrefix(QualifiedNameOverlap.owner("Builder"), "com.acme.Outer")).isZero();
    }
}
