package io.effective.retrieval.core.runtime.review;

/**
 * Feature 232 (RC3.2): a PURE, deterministic char→token estimator used to bound the advisory LLM prompt to a
 * configured context window WITHOUT a heavyweight tokenizer dependency. It deliberately OVER-counts tokens
 * (the safe direction): code and JSON tokenize densely (~2.5–3.5 chars/token in real BPE, lower than English
 * prose), so a SMALL divisor yields a HIGHER, safer estimate. {@code estimateTokens = ceil(len / 2.5)}.
 *
 * <p>No clock, no random, no network — identical input always yields the identical estimate.
 */
public final class PromptTokenEstimator {

    /** REVISED from 3.0 per the pre-impl critique: a small divisor over-counts tokens for dense code/JSON. */
    public static final double CHARS_PER_TOKEN = 2.5;

    /**
     * A generous allowance for the executor's fixed prompt wrapper besides the deterministic-zone JSON and the
     * fragment bodies: system prompt (role + dimensions), user-prompt prefix, truncation + output-contract
     * clauses, and JSON envelope punctuation. Over-estimating here keeps the budget safe without coupling the
     * service to the executor's exact template strings.
     */
    public static final int FIXED_PROMPT_SCAFFOLDING_TOKENS = 1024;

    /**
     * Per-admitted-fragment overhead beyond its body text — the serialized field names/quotes/braces
     * ({@code fragmentId}/{@code mapsTo}/{@code path}/{@code lines}/{@code language}) the executor emits when
     * it JSON-serializes the fragments list.
     */
    public static final int PER_FRAGMENT_OVERHEAD_TOKENS = 24;

    private PromptTokenEstimator() {
    }

    /** Conservative over-estimate of the token count of {@code s}: {@code ceil(s.length() / 2.5)}; null → 0. */
    public static int estimateTokens(String s) {
        return s == null ? 0 : (int) Math.ceil(s.length() / CHARS_PER_TOKEN);
    }

    /**
     * The fixed prompt token estimate: the estimate over the ACTUAL serialized deterministic-zone JSON (which
     * the service already holds) plus {@link #FIXED_PROMPT_SCAFFOLDING_TOKENS}.
     */
    public static int estimateFixedPromptTokens(String deterministicJson) {
        return estimateTokens(deterministicJson) + FIXED_PROMPT_SCAFFOLDING_TOKENS;
    }
}
