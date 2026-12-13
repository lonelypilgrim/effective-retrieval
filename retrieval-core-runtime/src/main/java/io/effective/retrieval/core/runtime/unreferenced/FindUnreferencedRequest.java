package io.effective.retrieval.core.runtime.unreferenced;

/**
 * Feature 191 — the request shape shared by the MCP {@code find_unreferenced} tool and the CLI
 * {@code find-unreferenced} command (FR-001/FR-023: one service path, two thin surfaces).
 *
 * <p>{@code limit} is carried RAW (the surface's string) so validation lives in EXACTLY ONE place —
 * {@link FindUnreferencedReadModel}'s fixed-order validation: null/blank → default 50; non-numeric or
 * ≤ 0 → the stable {@code find_unreferenced.invalid_limit} diagnostic; above the hard cap 200 →
 * clamped with the effective limit echoed (FR-008 + the spec's limit edge cases).
 *
 * @param mode       required: {@code no_test} | {@code no_incoming} | {@code orphan} (FR-002)
 * @param linkType   optional; only valid with {@code mode=no_incoming}; validated against the 178
 *                   edge-type registry (declared types + the {@code manual.} prefix) (FR-006)
 * @param kind       optional exact artifact-kind filter (FR-007)
 * @param moduleGlob optional Ant-style glob over the canonical {@code Artifact.module} (blank module
 *                   canonicalizes to {@code root} at construction — D8)
 * @param pathGlob   optional Ant-style glob over the project-root-relative source location; artifacts
 *                   without a source location never match (FR-007)
 * @param limit      raw page-limit string (see above)
 * @param cursor     opaque resume cursor minted by a previous page (FR-011)
 * @param productionOnly feature 207 (I-2): when {@code true} or {@code null} (the default), {@code mode=no_test}
 *                   EXCLUDES artifacts whose project-root-relative source path is under {@code src/test/}
 *                   (forward-slash-normalized); {@code false} re-includes them (pre-feature behavior).
 *                   A {@code null} resolves to {@code true}. Applies only to {@code mode=no_test}.
 */
public record FindUnreferencedRequest(
        String mode,
        String linkType,
        String kind,
        String moduleGlob,
        String pathGlob,
        String limit,
        String cursor,
        Boolean productionOnly
) {
}
