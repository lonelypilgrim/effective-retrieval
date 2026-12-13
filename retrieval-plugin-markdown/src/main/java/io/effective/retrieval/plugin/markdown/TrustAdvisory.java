package io.effective.retrieval.plugin.markdown;

/**
 * Feature 161 (FR-020) — the stable advisory code/text per applicable {@link DocTrust}. Only
 * {@code PROPOSED}/{@code RESEARCH}/{@code SUPERSEDED}/{@code ARCHIVED} carry an advisory; the other
 * five trust levels carry none. Tests assert the stable code + (for SUPERSEDED) a contains-check on the
 * {@code supersededBy} id — not brittle full-string equality.
 */
enum TrustAdvisory {
    PROPOSED("This is an exploratory proposal, not current behavior; verify before acting."),
    RESEARCH("This is background research, not authoritative fact; verify before acting."),
    SUPERSEDED("This document is superseded; consult the replacement"),
    ARCHIVED("This document is archived and kept for historical reference only.");

    private final String text;

    TrustAdvisory(String text) {
        this.text = text;
    }

    /** The advisory for a trust level, or null when the level carries no advisory. */
    static TrustAdvisory forTrust(DocTrust trust) {
        return switch (trust) {
            case PROPOSED -> PROPOSED;
            case RESEARCH -> RESEARCH;
            case SUPERSEDED -> SUPERSEDED;
            case ARCHIVED -> ARCHIVED;
            default -> null;
        };
    }

    /**
     * The served advisory string. For SUPERSEDED, the {@code supersededBy} id (when known) is appended
     * so an agent can follow it in one hop.
     */
    String render(String supersededById) {
        if (this == SUPERSEDED) {
            if (supersededById != null && !supersededById.isBlank()) {
                return text + " " + supersededById + ".";
            }
            return text + ".";
        }
        return text;
    }
}
