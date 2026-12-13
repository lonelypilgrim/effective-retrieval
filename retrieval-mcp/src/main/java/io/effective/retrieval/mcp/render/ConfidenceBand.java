package io.effective.retrieval.mcp.render;

/**
 * Per D7: 4-band confidence indicator for markdown and plain renderers.
 * markdown uses emoji; plain uses ASCII labels.
 */
public enum ConfidenceBand {
    HIGH("🟢", "[HIGH]"),
    MEDIUM("🟡", "[MEDIUM]"),
    LOW("🟠", "[LOW]"),
    NONE("🔴", "[NONE]");

    private final String emoji;
    private final String ascii;

    ConfidenceBand(String emoji, String ascii) {
        this.emoji = emoji;
        this.ascii = ascii;
    }

    public String emoji() { return emoji; }
    public String ascii() { return ascii; }

    /** Map [0..1] totalConfidence (or BM25 score) to a band. */
    public static ConfidenceBand fromScore(double score) {
        if (score >= 0.85) return HIGH;
        if (score >= 0.65) return MEDIUM;
        if (score >= 0.35) return LOW;
        return NONE;
    }

    /**
     * Map the {@link io.effective.retrieval.core.api.model.Confidence}
     * enum to a band. EXACT and MANUAL → HIGH (treated as authoritative
     * evidence); INFERRED → MEDIUM; HEURISTIC → LOW; {@code null} → NONE.
     */
    public static ConfidenceBand fromConfidence(io.effective.retrieval.core.api.model.Confidence confidence) {
        if (confidence == null) return NONE;
        return switch (confidence) {
            case EXACT, MANUAL -> HIGH;
            case INFERRED -> MEDIUM;
            case HEURISTIC -> LOW;
        };
    }
}
