package io.effective.retrieval.plugin.javadoc;

/**
 * Feature 160 (research R6, FR-020) — deterministic character-cap content bounding. Collapses
 * runs of whitespace to a single space (so bounding is over normalized text the engine actually
 * serves), then hard-cuts at the cap. The {@link Bounded#truncated()} flag drives the observable
 * {@code contentTruncated} artifact field + a {@code javadoc.content_truncated} diagnostic.
 */
final class JavadocContentBounds {

    private JavadocContentBounds() {
    }

    record Bounded(String text, boolean truncated) {
    }

    /**
     * Whitespace-collapse {@code raw}, then hard-cut to {@code cap} characters. A null/blank input
     * yields an empty, non-truncated result. {@code cap <= 0} disables capping (returns the collapsed
     * text untruncated) — defensive; real caps are positive.
     */
    static Bounded bound(String raw, int cap) {
        if (raw == null) {
            return new Bounded("", false);
        }
        String collapsed = raw.replaceAll("\\s+", " ").trim();
        if (cap <= 0 || collapsed.length() <= cap) {
            return new Bounded(collapsed, false);
        }
        return new Bounded(collapsed.substring(0, cap), true);
    }
}
