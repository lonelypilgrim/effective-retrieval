package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.GroupBy;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 407 (FR-007, T014): the per-call render controls. Replaces
 * {@code SearchArtifactsToolRankExplanationStashTest}, whose subject — the shared "last parsed" fields —
 * no longer exists; the registered-handler and interleaving cases live in
 * {@code io.effective.retrieval.mcp.SearchArtifactsRegistrationTest}.
 */
class RenderControlsTest {

    @Test
    void anEmptyOrNullInputResolvesTheDefaults() {
        assertThat(RenderControls.of(Map.of())).isEqualTo(RenderControls.DEFAULTS);
        assertThat(RenderControls.of(null)).isEqualTo(RenderControls.DEFAULTS);
        assertThat(RenderControls.DEFAULTS)
                .isEqualTo(new RenderControls(DetailLevel.STANDARD, false, GroupBy.NONE));
    }

    @Test
    void parsesEachKey() {
        RenderControls parsed = RenderControls.of(Map.of(
                "detailLevel", "full", "includeRankExplanation", true, "groupBy", "FILE"));
        assertThat(parsed).isEqualTo(new RenderControls(DetailLevel.FULL, true, GroupBy.FILE));
        assertThat(RenderControls.of(Map.of("includeRankExplanation", "true")).includeRankExplanation())
                .as("a string flag parses the way handle's bool(...) always did").isTrue();
        assertThat(RenderControls.of(Map.of("includeRankExplanation", "")).includeRankExplanation()).isFalse();
        assertThat(RenderControls.of(Map.of("detailLevel", "summary")).detailLevel()).isEqualTo(DetailLevel.SUMMARY);
    }

    @Test
    void theSnakeCaseRankExplanationAliasIsNotHonoured() {
        // Carried over from the stash test (feature 176, FR-014).
        assertThat(RenderControls.of(Map.of("include_rank_explanation", true)).includeRankExplanation()).isFalse();
    }

    @Test
    void anUnknownDetailLevelOrGroupByIsRejected() {
        assertThatThrownBy(() -> RenderControls.of(Map.of("detailLevel", "verbose")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("detailLevel");
        assertThatThrownBy(() -> RenderControls.of(Map.of("groupBy", "files")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("groupBy must be 'none' or 'file' (was: 'files')");
    }

    @Test
    void aNullValueIsTheAbsentValue() {
        Map<String, Object> input = new HashMap<>();
        input.put("detailLevel", null);
        input.put("groupBy", null);
        input.put("includeRankExplanation", null);
        assertThat(RenderControls.of(input)).isEqualTo(RenderControls.DEFAULTS);
    }
}
