package io.effective.retrieval.core.runtime.smells;

/** Shared existing smell cursor grammar for the producer and transport continuation. */
public final class SmellCursor {
    private SmellCursor() { }

    /** Deterministic plain-offset cursor: "offset:<n>". A malformed/blank cursor decodes to offset 0. */
    public static String encode(int offset) {
        return "offset:" + offset;
    }

    public static int decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        String c = cursor.trim();
        if (c.startsWith("offset:")) {
            try {
                int v = Integer.parseInt(c.substring("offset:".length()).trim());
                return Math.max(v, 0);
            } catch (NumberFormatException ex) {
                return 0;
            }
        }
        return 0;
    }
}
