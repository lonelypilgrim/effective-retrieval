package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 232 (RC3.2): exact-assertion tests for the PURE {@link PromptTokenEstimator} — the
 * {@code ceil(len / 2.5)} char→token ratio, the deliberately CONSERVATIVE over-count on dense Java/JSON
 * samples, {@code estimateFixedPromptTokens}, and determinism (FR-005, SC-006, INV-6/INV-10).
 */
class PromptTokenEstimatorTest {

    @Test
    void estimateTokensIsCeilOfLengthOverTwoPointFive() {
        assertThat(PromptTokenEstimator.estimateTokens("")).isZero();
        assertThat(PromptTokenEstimator.estimateTokens(null)).isZero();
        // ceil(5 / 2.5) = 2
        assertThat(PromptTokenEstimator.estimateTokens("abcde")).isEqualTo(2);
        // ceil(6 / 2.5) = ceil(2.4) = 3
        assertThat(PromptTokenEstimator.estimateTokens("abcdef")).isEqualTo(3);
        // ceil(1 / 2.5) = 1
        assertThat(PromptTokenEstimator.estimateTokens("x")).isEqualTo(1);
        // ceil(10 / 2.5) = 4 (exact division, no rounding up)
        assertThat(PromptTokenEstimator.estimateTokens("0123456789")).isEqualTo(4);
    }

    @Test
    void usesLengthNotByteCountSoTheRatioIsStableForMultibyte() {
        // A 3-codepoint string; String.length() is the char count the estimator divides by 2.5.
        String s = "あいう"; // length() == 3 → ceil(3/2.5) == 2
        assertThat(PromptTokenEstimator.estimateTokens(s)).isEqualTo(2);
    }

    @Test
    void overCountsTokensForDenseJavaSampleVersusARealisticTokenCount() {
        // Dense Java tokenizes at ~3.5–4 chars/token in real BPE; ceil(len/2.5) MUST over-count (safe).
        String java = "public void persist(Order order) { repository.save(order); audit.log(order.getId()); }";
        int estimate = PromptTokenEstimator.estimateTokens(java);
        // A generous realistic token count for this snippet (whitespace-split words ~12); the estimate must
        // be comfortably ABOVE it so the budget never under-counts.
        int realisticTokens = java.split("\\s+").length;
        assertThat(estimate).isGreaterThan(realisticTokens);
        assertThat(estimate).isEqualTo((int) Math.ceil(java.length() / 2.5));
    }

    @Test
    void overCountsTokensForDenseJsonSampleVersusARealisticTokenCount() {
        String json = "{\"fragmentId\":\"frag:M1:10-12\",\"mapsTo\":\"M1\",\"path\":\"api/Foo.java\","
                + "\"lines\":\"10-12\",\"language\":\"java\",\"byteCount\":420}";
        int estimate = PromptTokenEstimator.estimateTokens(json);
        int realisticTokens = json.split("[\\s,:{}\\[\\]\"]+").length;
        assertThat(estimate).isGreaterThan(realisticTokens);
    }

    @Test
    void estimateFixedPromptTokensIsDeterministicZoneEstimatePlusScaffolding() {
        String det = "{\"provenance\":\"deterministic\",\"targets\":[]}";
        int expected = PromptTokenEstimator.estimateTokens(det)
                + PromptTokenEstimator.FIXED_PROMPT_SCAFFOLDING_TOKENS;
        assertThat(PromptTokenEstimator.estimateFixedPromptTokens(det)).isEqualTo(expected);
        assertThat(PromptTokenEstimator.FIXED_PROMPT_SCAFFOLDING_TOKENS).isEqualTo(1024);
    }

    @Test
    void estimateFixedPromptTokensOnNullJsonIsJustScaffolding() {
        assertThat(PromptTokenEstimator.estimateFixedPromptTokens(null))
                .isEqualTo(PromptTokenEstimator.FIXED_PROMPT_SCAFFOLDING_TOKENS);
    }

    @Test
    void isDeterministicAcrossRepeatedCalls() {
        String s = "some review packet content with braces { } and quotes \" \"";
        int first = PromptTokenEstimator.estimateTokens(s);
        for (int i = 0; i < 5; i++) {
            assertThat(PromptTokenEstimator.estimateTokens(s)).isEqualTo(first);
        }
        assertThat(PromptTokenEstimator.CHARS_PER_TOKEN).isEqualTo(2.5);
        assertThat(PromptTokenEstimator.PER_FRAGMENT_OVERHEAD_TOKENS).isEqualTo(24);
    }
}
