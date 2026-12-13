package io.effective.retrieval.core.api.model.review;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 216 (RC3): configuration for a {@link ReviewExecutor}, sourced from
 * {@code pluginSettings.review-llm}. {@code temperature} is pinned (default 0) for reproducibility-key honesty.
 *
 * <p>Feature 232 (RC3.2): adds {@code contextTokens} (default {@value #DEFAULT_CONTEXT_TOKENS}) — the model's
 * configured context window used to bound the advisory prompt — plus the {@link #RESERVED_OUTPUT_TOKENS}
 * allowance for the model's own review output. A non-positive {@code contextTokens} is coerced to the default
 * (a typo must not silently zero the fragment budget).
 *
 * <p>Feature 238 (advisory-quality): adds {@code rolePrompts} (per-role system-prompt BODY overrides) and
 * {@code roleDimensions} (per-role dimension overrides). Both are profile-level, optional, and empty by
 * default. The executor uses {@code rolePrompts} to override the built-in strict per-role prompt body (the
 * fixed TRUNCATION + OUTPUT-CONTRACT clauses are always machine-appended, never overridable). The RUNTIME
 * dimension resolver ({@code AssembleReviewContextService}) uses {@code roleDimensions} as a precedence rung
 * (per-call &gt; profile global {@code dimensions} &gt; profile {@code roleDimensions} &gt; built-in role default).
 *
 * @param enabled        whether the executor may run (default false)
 * @param baseUrl        the local OpenAI-compatible endpoint (e.g. {@code http://127.0.0.1:8182/})
 * @param model          the model id
 * @param temperature    sampling temperature (default 0)
 * @param timeoutSeconds request timeout
 * @param dimensions     the review dimensions to request
 * @param contextTokens  the model's context window in tokens (default 65536; non-positive → default)
 * @param rolePrompts    per-role prompt-body overrides (role label → instruction body); empty = built-in defaults
 * @param roleDimensions per-role dimension overrides (role label → dimension list); empty = built-in role defaults
 */
public record ReviewExecutorConfig(
        boolean enabled,
        String baseUrl,
        String model,
        double temperature,
        int timeoutSeconds,
        List<String> dimensions,
        int contextTokens,
        Map<String, String> rolePrompts,
        Map<String, List<String>> roleDimensions,
        boolean constrainedOutput) {

    /** Feature 232: the default context window when none is configured (or a non-positive override). */
    public static final int DEFAULT_CONTEXT_TOKENS = 65536;

    /** Feature 232: tokens reserved for the model's own review output when deriving the fragment budget. */
    public static final int RESERVED_OUTPUT_TOKENS = 2048;

    public ReviewExecutorConfig {
        baseUrl = baseUrl == null ? "" : baseUrl;
        model = model == null ? "" : model;
        dimensions = List.copyOf(dimensions == null ? List.of() : dimensions);
        contextTokens = contextTokens <= 0 ? DEFAULT_CONTEXT_TOKENS : contextTokens;
        // Feature 238: deep-immutable copies — copy each inner dimension list too (a shallow Map.copyOf would
        // leave the inner lists mutable-by-reference). Non-string/blank-key entries are kept as-is (the parse
        // layer is responsible for type coercion); null maps coalesce to empty.
        rolePrompts = rolePrompts == null ? Map.of() : Map.copyOf(rolePrompts);
        if (roleDimensions == null || roleDimensions.isEmpty()) {
            roleDimensions = Map.of();
        } else {
            var copy = new java.util.LinkedHashMap<String, List<String>>();
            for (var e : roleDimensions.entrySet()) {
                copy.put(e.getKey(), List.copyOf(e.getValue() == null ? List.of() : e.getValue()));
            }
            roleDimensions = Map.copyOf(copy);
        }
    }

    /**
     * Feature 232 back-compat 6-arg constructor (pre-232 call sites with no {@code contextTokens}) — defaults
     * {@code contextTokens} to {@value #DEFAULT_CONTEXT_TOKENS} and the feature-238 maps to empty.
     */
    public ReviewExecutorConfig(boolean enabled, String baseUrl, String model, double temperature,
                                int timeoutSeconds, List<String> dimensions) {
        this(enabled, baseUrl, model, temperature, timeoutSeconds, dimensions, DEFAULT_CONTEXT_TOKENS,
                Map.of(), Map.of(), false);
    }

    /**
     * Feature 238 back-compat 7-arg constructor (pre-238 call sites with {@code contextTokens} but no role maps)
     * — defaults {@code rolePrompts}/{@code roleDimensions} to empty and {@code constrainedOutput} to false.
     */
    public ReviewExecutorConfig(boolean enabled, String baseUrl, String model, double temperature,
                                int timeoutSeconds, List<String> dimensions, int contextTokens) {
        this(enabled, baseUrl, model, temperature, timeoutSeconds, dimensions, contextTokens,
                Map.of(), Map.of(), false);
    }

    /**
     * Feature 240 back-compat 9-arg constructor (pre-240 call sites with role maps but no
     * {@code constrainedOutput}) — defaults {@code constrainedOutput} to false.
     */
    public ReviewExecutorConfig(boolean enabled, String baseUrl, String model, double temperature,
                                int timeoutSeconds, List<String> dimensions, int contextTokens,
                                Map<String, String> rolePrompts, Map<String, List<String>> roleDimensions) {
        this(enabled, baseUrl, model, temperature, timeoutSeconds, dimensions, contextTokens,
                rolePrompts, roleDimensions, false);
    }

    /** The disabled default (no executor runs). */
    public static ReviewExecutorConfig disabled() {
        return new ReviewExecutorConfig(false, "", "", 0.0, 60, List.of(), DEFAULT_CONTEXT_TOKENS,
                Map.of(), Map.of(), false);
    }

    /**
     * Feature 217 (additive): a copy of this config with {@code dimensions} replaced. Forwards a per-call
     * {@code execution.dimensions} override into the executor without mutating the cached config. Reuses the
     * canonical constructor, so the replacement list is defensively copied; role maps are preserved.
     */
    public ReviewExecutorConfig withDimensions(List<String> replacement) {
        return new ReviewExecutorConfig(enabled, baseUrl, model, temperature, timeoutSeconds, replacement,
                contextTokens, rolePrompts, roleDimensions, constrainedOutput);
    }

    /** Feature 232 (additive): a copy of this config with {@code contextTokens} replaced (role maps preserved). */
    public ReviewExecutorConfig withContextTokens(int replacement) {
        return new ReviewExecutorConfig(enabled, baseUrl, model, temperature, timeoutSeconds, dimensions,
                replacement, rolePrompts, roleDimensions, constrainedOutput);
    }

    /**
     * Feature 238: the project-supplied prompt-body override for {@code role}, if present and non-blank.
     * A blank/whitespace override is treated as absent so the built-in default body is used.
     */
    public Optional<String> rolePromptFor(String role) {
        if (role == null) {
            return Optional.empty();
        }
        String body = rolePrompts.get(role);
        return body == null || body.isBlank() ? Optional.empty() : Optional.of(body);
    }

    /**
     * Feature 238: the project-supplied dimension override for {@code role} (empty if none). Consumed by the
     * runtime dimension resolver as a precedence rung; never resolved inside the executor.
     */
    public List<String> roleDimensionsFor(String role) {
        if (role == null) {
            return List.of();
        }
        List<String> dims = roleDimensions.get(role);
        return dims == null ? List.of() : dims;
    }
}
