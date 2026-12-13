package io.effective.retrieval.plugin.markdown;

/**
 * Feature 161 (FR-023) — deterministic character-cap content bounding (the 160 pattern). Collapses
 * runs of whitespace to a single space (so bounding is over normalized text the engine actually
 * serves), then hard-cuts at the cap. {@link Bounded#truncated()} drives the {@code contentTruncated}
 * field + a {@code markdown.content_truncated} diagnostic.
 */
final class MarkdownContentBounds {

    private MarkdownContentBounds() {
    }

    record Bounded(String text, boolean truncated) {
    }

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
