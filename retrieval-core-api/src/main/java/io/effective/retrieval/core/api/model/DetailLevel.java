package io.effective.retrieval.core.api.model;

/**
 * Feature 179 (US5 / FR-038) — the unified response detail-level control threaded through the one
 * shared service path. Replaces the legacy {@code Projection {FULL, CONCISE}} input (and the
 * removed {@code projection}/{@code projection_mode} keys) with a single three-valued vocabulary and
 * a SINGLE default ({@link #STANDARD}) shared by code AND schema (resolving the {@code search_artifacts}
 * code-vs-schema default mismatch).
 *
 * <ul>
 *   <li>{@link #SUMMARY} — strip detail/source-heavy/presentation fields where they exist (the most
 *       compact level; used by deferred reads and tools that can drop presentation/source fields).</li>
 *   <li>{@link #STANDARD} (default) — the compact default. In v1 this is a real trim for
 *       {@code search_artifacts} only (it omits {@code explanation}/{@code matchedFields}/
 *       {@code matchedTokens}); it is a documented NO-OP for {@code impact}/{@code get_test_coverage}/
 *       {@code search_source}/{@code assemble_fix_context}, whose fields are all load-bearing. This is
 *       byte-identical to the legacy {@code Projection.CONCISE} behavior, which was the effective
 *       default everywhere.</li>
 *   <li>{@link #FULL} — every field serializes (legacy {@code Projection.FULL}).</li>
 * </ul>
 *
 * <p>Migration map (pre-public waiver, no shim): {@code Projection.FULL → DetailLevel.FULL};
 * {@code Projection.CONCISE → DetailLevel.STANDARD}. The new {@link #SUMMARY} level is additive.
 *
 * <p>{@link #parse(String)} is the single tolerant parser used by the v1 surfaces: {@code null}/blank
 * defaults to {@link #STANDARD}; {@code summary}/{@code standard}/{@code full} parse case-insensitively;
 * any other non-blank value is rejected (FR-038 — it MUST NOT silently fall back to a default).
 *
 * @since 179
 */
public enum DetailLevel {
    SUMMARY,
    STANDARD,
    FULL;

    public static DetailLevel parse(String value) {
        if (value == null || value.isBlank()) {
            return STANDARD;
        }
        String normalized = value.trim().toUpperCase(java.util.Locale.ROOT);
        try {
            return DetailLevel.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "detailLevel must be 'summary', 'standard', or 'full' (was: '" + value.trim() + "')");
        }
    }
}
