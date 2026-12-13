package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.review.ReviewExecutorConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 232 (RC3.2): the {@code pluginSettings.review-llm.contextTokens} profile-key contract (FR-007,
 * SC-007) parsed at the single review-llm load site — absent → default 65536, a positive override applied,
 * a non-positive override coerced to the default (a typo must not zero the fragment budget).
 */
class ReviewLlmConfigParseTest {

    private static Map<String, Object> block(Object contextTokens) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", true);
        m.put("baseUrl", "http://127.0.0.1:8182/");
        m.put("model", "mellum");
        if (contextTokens != null) {
            m.put("contextTokens", contextTokens);
        }
        return m;
    }

    @Test
    void contextTokensDefaultsTo65536WhenAbsent() {
        ReviewExecutorConfig cfg = RetrievalService.parseReviewLlmConfig(block(null));
        assertThat(cfg.contextTokens()).isEqualTo(65536);
        assertThat(cfg.enabled()).isTrue();
        assertThat(cfg.model()).isEqualTo("mellum");
    }

    @Test
    void contextTokensHonorsAPositiveProfileOverride() {
        assertThat(RetrievalService.parseReviewLlmConfig(block(16384)).contextTokens()).isEqualTo(16384);
    }

    @Test
    void nonPositiveProfileOverrideFallsBackToTheDefault() {
        assertThat(RetrievalService.parseReviewLlmConfig(block(0)).contextTokens()).isEqualTo(65536);
        assertThat(RetrievalService.parseReviewLlmConfig(block(-1)).contextTokens()).isEqualTo(65536);
    }

    @Test
    void nonNumericProfileValueFallsBackToTheDefault() {
        assertThat(RetrievalService.parseReviewLlmConfig(block("not-a-number")).contextTokens())
                .isEqualTo(65536);
    }

    // ===== Feature 238: rolePrompts + roleDimensions parse =====

    @Test
    void parsesValidRolePromptsAndRoleDimensions() {
        Map<String, Object> m = block(null);
        m.put("rolePrompts", Map.of("code-reviewer", "BODY {dimensions}"));
        m.put("roleDimensions", Map.of("test-reviewer", java.util.List.of("coverage", "edge-cases")));
        ReviewExecutorConfig cfg = RetrievalService.parseReviewLlmConfig(m);
        assertThat(cfg.rolePromptFor("code-reviewer")).contains("BODY {dimensions}");
        assertThat(cfg.roleDimensionsFor("test-reviewer")).containsExactly("coverage", "edge-cases");
    }

    @Test
    void ignoresMalformedRoleOverridesWithoutThrowing() {
        Map<String, Object> m = block(null);
        m.put("rolePrompts", "not-a-map");                       // wrong type → ignored
        m.put("roleDimensions", Map.of("code-reviewer", "not-a-list")); // value not a list → entry skipped
        ReviewExecutorConfig cfg = RetrievalService.parseReviewLlmConfig(m);
        assertThat(cfg.rolePrompts()).isEmpty();
        assertThat(cfg.roleDimensions()).isEmpty();
    }

    @Test
    void nonStringRolePromptValueIsSkipped() {
        Map<String, Object> m = block(null);
        Map<String, Object> rp = new LinkedHashMap<>();
        rp.put("code-reviewer", 123);                            // non-string → skipped
        rp.put("test-reviewer", "ok");
        m.put("rolePrompts", rp);
        ReviewExecutorConfig cfg = RetrievalService.parseReviewLlmConfig(m);
        assertThat(cfg.rolePromptFor("code-reviewer")).isEmpty();
        assertThat(cfg.rolePromptFor("test-reviewer")).contains("ok");
    }

    @Test
    void absentRoleOverridesYieldEmptyMaps() {
        ReviewExecutorConfig cfg = RetrievalService.parseReviewLlmConfig(block(null));
        assertThat(cfg.rolePrompts()).isEmpty();
        assertThat(cfg.roleDimensions()).isEmpty();
    }

    // ===== Feature 240: constrainedOutput parse =====

    @Test
    void constrainedOutputParsesBooleanDefaultsFalse() {
        assertThat(RetrievalService.parseReviewLlmConfig(block(null)).constrainedOutput()).isFalse();
        Map<String, Object> on = block(null);
        on.put("constrainedOutput", true);
        assertThat(RetrievalService.parseReviewLlmConfig(on).constrainedOutput()).isTrue();
        Map<String, Object> off = block(null);
        off.put("constrainedOutput", false);
        assertThat(RetrievalService.parseReviewLlmConfig(off).constrainedOutput()).isFalse();
        Map<String, Object> bad = block(null);
        bad.put("constrainedOutput", "yes"); // non-boolean → false
        assertThat(RetrievalService.parseReviewLlmConfig(bad).constrainedOutput()).isFalse();
    }
}
