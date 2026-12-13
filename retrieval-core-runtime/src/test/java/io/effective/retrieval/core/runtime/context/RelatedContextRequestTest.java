package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (FR-001/FR-003) — request construction, defaults, and bound clamping. Each control's clamp is
 * exercised at its boundary so an out-of-range value is normalized deterministically (never thrown).
 */
class RelatedContextRequestTest {

    @Test
    void blankPromptIsRejected() {
        assertThatThrownBy(() -> RelatedContextRequest.of("  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RelatedContextRequest.of(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultsMatchFr003() {
        RelatedContextRequest r = RelatedContextRequest.of("understand x");
        assertThat(r.maxArtifacts()).isEqualTo(25);
        assertThat(r.maxLinks()).isEqualTo(60);
        assertThat(r.maxEvidencePerArtifact()).isEqualTo(3);
        assertThat(r.maxResponseSize()).isEqualTo(32768);
        assertThat(r.followUpHintLimit()).isEqualTo(8);
        assertThat(r.maxRelationshipPaths()).isEqualTo(15);
        assertThat(r.includeSourceSnippets()).isFalse();
        assertThat(r.includeRankExplanation()).isTrue();
        assertThat(r.detailLevel()).isEqualTo("standard");
        assertThat(r.intent()).isNull();
        assertThat(r.seedArtifactIds()).isEmpty();
    }

    @Test
    void maxArtifactsClampsToRange() {
        assertThat(RelatedContextRequest.builder("x").maxArtifacts(0).build().maxArtifacts()).isEqualTo(25);
        assertThat(RelatedContextRequest.builder("x").maxArtifacts(500).build().maxArtifacts()).isEqualTo(100);
        assertThat(RelatedContextRequest.builder("x").maxArtifacts(50).build().maxArtifacts()).isEqualTo(50);
        assertThat(RelatedContextRequest.builder("x").maxArtifacts(1).build().maxArtifacts()).isEqualTo(1);
        assertThat(RelatedContextRequest.builder("x").maxArtifacts(100).build().maxArtifacts()).isEqualTo(100);
    }

    @Test
    void maxResponseSizeClampsToRange() {
        assertThat(RelatedContextRequest.builder("x").maxResponseSize(1000).build().maxResponseSize())
                .isEqualTo(4096);
        assertThat(RelatedContextRequest.builder("x").maxResponseSize(999999).build().maxResponseSize())
                .isEqualTo(131072);
        assertThat(RelatedContextRequest.builder("x").maxResponseSize(4096).build().maxResponseSize())
                .isEqualTo(4096);
        assertThat(RelatedContextRequest.builder("x").maxResponseSize(131072).build().maxResponseSize())
                .isEqualTo(131072);
    }

    @Test
    void maxRelationshipPathsClampsTo20() {
        assertThat(RelatedContextRequest.builder("x").maxRelationshipPaths(99).build().maxRelationshipPaths())
                .isEqualTo(20);
        // 0 is a legitimate in-range value (no paths) — NOT coerced to the default.
        assertThat(RelatedContextRequest.builder("x").maxRelationshipPaths(0).build().maxRelationshipPaths())
                .isEqualTo(0);
        assertThat(RelatedContextRequest.builder("x").maxRelationshipPaths(10).build().maxRelationshipPaths())
                .isEqualTo(10);
    }

    @Test
    void followUpHintLimitAndEvidencePerArtifactClamp() {
        assertThat(RelatedContextRequest.builder("x").followUpHintLimit(99).build().followUpHintLimit())
                .isEqualTo(20);
        assertThat(RelatedContextRequest.builder("x").maxEvidencePerArtifact(99).build().maxEvidencePerArtifact())
                .isEqualTo(10);
        assertThat(RelatedContextRequest.builder("x").maxLinks(99999).build().maxLinks()).isEqualTo(300);
    }

    @Test
    void collectionsAndIntentRoundTrip() {
        RelatedContextRequest r = RelatedContextRequest.builder("change x")
                .intent(RelatedIntent.MODIFY)
                .seedArtifactIds(List.of("a:b"))
                .allowedKinds(List.of("java.method"))
                .excludedKinds(List.of("doc.markdown"))
                .build();
        assertThat(r.intent()).isEqualTo(RelatedIntent.MODIFY);
        assertThat(r.seedArtifactIds()).containsExactly("a:b");
        assertThat(r.allowedKinds()).containsExactly("java.method");
        assertThat(r.excludedKinds()).containsExactly("doc.markdown");
    }

    @Test
    void collectionsAreDefensivelyCopied() {
        List<String> seeds = new java.util.ArrayList<>(List.of("a:b"));
        RelatedContextRequest r = RelatedContextRequest.builder("x").seedArtifactIds(seeds).build();
        seeds.add("c:d");
        assertThat(r.seedArtifactIds()).containsExactly("a:b");
    }
    /**
     * Feature 372, T009 (FR-015) — {@code 0} is an in-range value for {@code followUpHintLimit}
     * ({@code minimum: 0} in {@code assemble_related_context.schema.json}), so {@code clamp} must
     * return it rather than substituting the default of 8.
     *
     * <p>The sibling control {@code maxRelationshipPaths(0)} is pinned above with a comment saying
     * exactly this. The discipline existed in this file and was not applied here, which is part of
     * how the planner's off-by-one survived: nothing at the request layer asserted that a zero even
     * reached the planner.
     */
    @Test
    void followUpHintLimitZeroIsPreservedAndNotCoercedToTheDefault() {
        assertThat(RelatedContextRequest.builder("x").followUpHintLimit(0).build().followUpHintLimit())
                .as("0 is in range [0,20]; clamp must preserve it, not substitute the default 8")
                .isZero();
    }
}
