package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 217 (F3): the additive {@code withDimensions} derivation on the off-by-default executor config. */
class ReviewExecutorConfigTest {

    private static ReviewExecutorConfig base() {
        return new ReviewExecutorConfig(true, "http://127.0.0.1:8182/", "mellum", 0.0, 90, List.of("orig"));
    }

    @Test
    void withDimensionsReplacesOnlyDimensionsAndPreservesEveryOtherField() {
        ReviewExecutorConfig out = base().withDimensions(List.of("a", "b"));
        assertThat(out.dimensions()).containsExactly("a", "b");
        assertThat(out.enabled()).isTrue();
        assertThat(out.baseUrl()).isEqualTo("http://127.0.0.1:8182/");
        assertThat(out.model()).isEqualTo("mellum");
        assertThat(out.temperature()).isEqualTo(0.0);
        assertThat(out.timeoutSeconds()).isEqualTo(90);
    }

    @Test
    void withDimensionsDoesNotMutateTheOriginal() {
        ReviewExecutorConfig original = base();
        original.withDimensions(List.of("a", "b"));
        assertThat(original.dimensions()).containsExactly("orig");
    }

    @Test
    void withDimensionsDefensivelyCopiesTheReplacementList() {
        List<String> mutable = new ArrayList<>(List.of("a"));
        ReviewExecutorConfig out = base().withDimensions(mutable);
        mutable.add("b"); // must not leak into the config
        assertThat(out.dimensions()).containsExactly("a");
        assertThatThrownBy(() -> out.dimensions().add("c"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void withDimensionsNullCoalescesToEmpty() {
        assertThat(base().withDimensions(null).dimensions()).isEmpty();
    }

    // ===== Feature 232: contextTokens =====

    @Test
    void contextTokensDefaultsTo65536OnTheBackCompatSixArgConstructorAndDisabled() {
        assertThat(base().contextTokens()).isEqualTo(65536);
        assertThat(ReviewExecutorConfig.disabled().contextTokens()).isEqualTo(65536);
        assertThat(ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS).isEqualTo(65536);
        assertThat(ReviewExecutorConfig.RESERVED_OUTPUT_TOKENS).isEqualTo(2048);
    }

    @Test
    void contextTokensHonorsAPositiveOverride() {
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "u", "m", 0.0, 60, List.of(), 16384);
        assertThat(cfg.contextTokens()).isEqualTo(16384);
    }

    @Test
    void nonPositiveContextTokensCoercesToTheDefault() {
        assertThat(new ReviewExecutorConfig(true, "u", "m", 0.0, 60, List.of(), 0).contextTokens())
                .isEqualTo(65536);
        assertThat(new ReviewExecutorConfig(true, "u", "m", 0.0, 60, List.of(), -1).contextTokens())
                .isEqualTo(65536);
    }

    @Test
    void withContextTokensReplacesOnlyContextTokensAndPreservesEveryOtherField() {
        ReviewExecutorConfig out = base().withContextTokens(8192);
        assertThat(out.contextTokens()).isEqualTo(8192);
        assertThat(out.dimensions()).containsExactly("orig");
        assertThat(out.enabled()).isTrue();
        assertThat(out.timeoutSeconds()).isEqualTo(90);
    }

    @Test
    void withContextTokensNonPositiveCoercesToDefault() {
        assertThat(base().withContextTokens(-5).contextTokens()).isEqualTo(65536);
    }

    // ===== Feature 238: rolePrompts + roleDimensions =====

    @Test
    void backCompatConstructorsDefaultRoleMapsToEmpty() {
        assertThat(base().rolePrompts()).isEmpty();
        assertThat(base().roleDimensions()).isEmpty();
        assertThat(ReviewExecutorConfig.disabled().rolePrompts()).isEmpty();
        ReviewExecutorConfig seven = new ReviewExecutorConfig(true, "u", "m", 0.0, 90, List.of("d"), 4096);
        assertThat(seven.rolePrompts()).isEmpty();
        assertThat(seven.roleDimensions()).isEmpty();
    }

    @Test
    void roleDimensionsAreDeeplyImmutable() {
        java.util.List<String> innerSrc = new ArrayList<>(List.of("coupling"));
        java.util.Map<String, java.util.List<String>> rd = new java.util.LinkedHashMap<>();
        rd.put("architecture-reviewer", innerSrc);
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "u", "m", 0.0, 90, List.of(), 4096,
                java.util.Map.of(), rd);
        innerSrc.add("MUTATED");                                   // mutate the source inner list after build
        assertThat(cfg.roleDimensionsFor("architecture-reviewer")).containsExactly("coupling");
        assertThatThrownBy(() -> cfg.roleDimensions().get("architecture-reviewer").add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rolePromptForReturnsOverrideOrEmptyTreatingBlankAsAbsent() {
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "u", "m", 0.0, 90, List.of(), 4096,
                java.util.Map.of("code-reviewer", "BODY", "test-reviewer", "  "), java.util.Map.of());
        assertThat(cfg.rolePromptFor("code-reviewer")).contains("BODY");
        assertThat(cfg.rolePromptFor("test-reviewer")).isEmpty();   // blank → absent
        assertThat(cfg.rolePromptFor("architecture-reviewer")).isEmpty();
        assertThat(cfg.rolePromptFor(null)).isEmpty();
    }

    @Test
    void withDimensionsAndWithContextTokensPreserveRoleMaps() {
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "u", "m", 0.0, 90, List.of("d"), 4096,
                java.util.Map.of("code-reviewer", "B"), java.util.Map.of("test-reviewer", List.of("coverage")));
        assertThat(cfg.withDimensions(List.of("x")).rolePrompts()).containsEntry("code-reviewer", "B");
        assertThat(cfg.withContextTokens(2048).roleDimensions())
                .containsEntry("test-reviewer", List.of("coverage"));
    }

    // ===== Feature 240: constrainedOutput =====

    @Test
    void constrainedOutputDefaultsFalseAcrossBackCompatCtorsAndDisabled() {
        assertThat(base().constrainedOutput()).isFalse();                       // 6-arg
        assertThat(new ReviewExecutorConfig(true, "u", "m", 0.0, 90, List.of("d"), 4096).constrainedOutput())
                .isFalse();                                                      // 7-arg
        assertThat(new ReviewExecutorConfig(true, "u", "m", 0.0, 90, List.of("d"), 4096,
                java.util.Map.of(), java.util.Map.of()).constrainedOutput()).isFalse(); // 9-arg
        assertThat(ReviewExecutorConfig.disabled().constrainedOutput()).isFalse();
    }

    @Test
    void constrainedOutputIsCarriedAndPreservedByWithX() {
        ReviewExecutorConfig cfg = new ReviewExecutorConfig(true, "u", "m", 0.0, 90, List.of("d"), 4096,
                java.util.Map.of(), java.util.Map.of(), true);
        assertThat(cfg.constrainedOutput()).isTrue();
        assertThat(cfg.withDimensions(List.of("x")).constrainedOutput()).isTrue();
        assertThat(cfg.withContextTokens(2048).constrainedOutput()).isTrue();
    }
}
