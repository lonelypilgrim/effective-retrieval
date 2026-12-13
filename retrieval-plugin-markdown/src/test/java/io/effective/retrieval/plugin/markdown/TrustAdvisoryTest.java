package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T034 (FR-020) — {@code trustAdvisory} is derived deterministically for {PROPOSED, RESEARCH,
 * SUPERSEDED, ARCHIVED}; the other 5 trust levels carry NO advisory.
 */
class TrustAdvisoryTest {

    @Test
    void onlyTheFourApplicableLevelsCarryAnAdvisory() {
        assertThat(TrustAdvisory.forTrust(DocTrust.PROPOSED)).isEqualTo(TrustAdvisory.PROPOSED);
        assertThat(TrustAdvisory.forTrust(DocTrust.RESEARCH)).isEqualTo(TrustAdvisory.RESEARCH);
        assertThat(TrustAdvisory.forTrust(DocTrust.SUPERSEDED)).isEqualTo(TrustAdvisory.SUPERSEDED);
        assertThat(TrustAdvisory.forTrust(DocTrust.ARCHIVED)).isEqualTo(TrustAdvisory.ARCHIVED);

        assertThat(TrustAdvisory.forTrust(DocTrust.AUTHORITATIVE)).isNull();
        assertThat(TrustAdvisory.forTrust(DocTrust.VERIFIED)).isNull();
        assertThat(TrustAdvisory.forTrust(DocTrust.DECIDED)).isNull();
        assertThat(TrustAdvisory.forTrust(DocTrust.INFORMATIONAL)).isNull();
        assertThat(TrustAdvisory.forTrust(DocTrust.HISTORICAL)).isNull();
    }

    @Test
    void supersededAdvisoryIncludesTheSupersededByIdWhenKnown() {
        String text = TrustAdvisory.SUPERSEDED.render("doc.file:docs/adr/0042.md");
        assertThat(text).contains("doc.file:docs/adr/0042.md");
        // Without a known id, the advisory still renders (no "null").
        assertThat(TrustAdvisory.SUPERSEDED.render(null)).doesNotContain("null");
    }

    @Test
    void nonSupersededAdvisoriesIgnoreTheSupersededById() {
        assertThat(TrustAdvisory.PROPOSED.render("doc.file:x")).doesNotContain("doc.file:x");
        assertThat(TrustAdvisory.RESEARCH.render("doc.file:x")).doesNotContain("doc.file:x");
        assertThat(TrustAdvisory.ARCHIVED.render("doc.file:x")).doesNotContain("doc.file:x");
    }

    @Test
    void everyApplicableAdvisoryRendersANonBlankDeterministicString() {
        for (TrustAdvisory advisory : TrustAdvisory.values()) {
            String text = advisory.render(null);
            assertThat(text).as(advisory.name()).isNotBlank();
            // Deterministic: re-rendering yields the same string.
            assertThat(advisory.render(null)).isEqualTo(text);
        }
    }

    @Test
    void supersededRenderIsStableForAGivenId() {
        String a = TrustAdvisory.SUPERSEDED.render("doc.file:docs/adr/0042.md");
        String b = TrustAdvisory.SUPERSEDED.render("doc.file:docs/adr/0042.md");
        assertThat(a).isEqualTo(b);
        // A different id produces a different rendered string.
        assertThat(TrustAdvisory.SUPERSEDED.render("doc.file:other.md")).isNotEqualTo(a);
    }

    @Test
    void proposedAndResearchAdvisoriesAreDistinct() {
        assertThat(TrustAdvisory.PROPOSED.render(null))
                .isNotEqualTo(TrustAdvisory.RESEARCH.render(null));
    }

    @Test
    void forTrustCoversEveryTrustLevelExactlyOnce() {
        // The four applicable levels map to a code; the five others map to null.
        long withAdvisory = java.util.Arrays.stream(DocTrust.values())
                .filter(t -> TrustAdvisory.forTrust(t) != null).count();
        long withoutAdvisory = java.util.Arrays.stream(DocTrust.values())
                .filter(t -> TrustAdvisory.forTrust(t) == null).count();
        assertThat(withAdvisory).isEqualTo(4);
        assertThat(withoutAdvisory).isEqualTo(5);
    }

    @Test
    void supersededAdvisoryWithoutIdEndsCleanly() {
        assertThat(TrustAdvisory.SUPERSEDED.render(null)).endsWith(".");
        assertThat(TrustAdvisory.SUPERSEDED.render("")).endsWith(".");
    }
}
