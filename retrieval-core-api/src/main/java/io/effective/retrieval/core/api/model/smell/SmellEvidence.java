package io.effective.retrieval.core.api.model.smell;

/**
 * Feature 236 (FR-001, critique Q5): one typed evidence entry for a {@link SmellFinding}.
 *
 * <p>Exactly two shapes (constitution evidence rule — a structural smell over module nodes has no single
 * source line and MUST say so explicitly):
 * <ul>
 *   <li>{@link #source(String, int, int)} — a concrete source location: {@code path} + 1-based
 *       {@code lineStart}/{@code lineEnd} drawn from an underlying artifact/link. {@code structural=false};
 *       {@code detail} is null.</li>
 *   <li>{@link #structural(String)} — a {@code structural=true} marker carrying a human-readable
 *       {@code detail} (e.g. the module-cycle path {@code modA -> modB -> modA}); it carries NO file:line
 *       ({@code path}/{@code lineStart}/{@code lineEnd} are null).</li>
 * </ul>
 *
 * @param structural true for a structural marker (no source line); false for a concrete source location
 * @param path       source path (source evidence only; null for structural)
 * @param lineStart  1-based start line (source evidence only; null for structural)
 * @param lineEnd    1-based end line (source evidence only; null for structural)
 * @param detail     structural detail string (structural evidence only; null for source)
 */
public record SmellEvidence(
        boolean structural,
        String path,
        Integer lineStart,
        Integer lineEnd,
        String detail
) {
    /** A concrete source location (NOT structural): path + 1-based line range. */
    public static SmellEvidence source(String path, int lineStart, int lineEnd) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("source evidence path is required");
        }
        return new SmellEvidence(false, path, lineStart, lineEnd, null);
    }

    /** A structural marker: NO file:line; carries a human-readable detail (e.g. the cycle path). */
    public static SmellEvidence structural(String detail) {
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("structural evidence detail is required");
        }
        return new SmellEvidence(true, null, null, null, detail);
    }
}
