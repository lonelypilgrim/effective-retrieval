package io.effective.retrieval.plugin.markdown;

/**
 * Feature 161 (FR-015) — the derived, index-time documentation-trust LABEL. NEVER a ranking signal;
 * NEVER re-derived at query time. The ordering (declaration order) is the normative v1 ordering
 * {@code AUTHORITATIVE > VERIFIED > DECIDED > INFORMATIONAL > PROPOSED > RESEARCH > HISTORICAL >
 * SUPERSEDED > ARCHIVED}.
 *
 * <p>{@link #derive(DocKind, DocStatus)} is TOTAL over the full {@code DocKind × DocStatus} product
 * (including {@link DocKind#UNKNOWN} and any unrecognized status, which {@link DocStatus#fromString}
 * folds into {@link DocStatus#ACTIVE}). It lives INSIDE this plugin and depends on NO javadoc-plugin
 * type; it MUST accept feature 160's forward vocabulary ({@code javadoc}+{@code active} →
 * {@link #AUTHORITATIVE}) as a tested input contract (FR-031).
 */
enum DocTrust {
    AUTHORITATIVE,
    VERIFIED,
    DECIDED,
    INFORMATIONAL,
    PROPOSED,
    RESEARCH,
    HISTORICAL,
    SUPERSEDED,
    ARCHIVED;

    /**
     * The normative derivation table (data-model rows 1-10), priority-ordered: status-precedence rules
     * first (rows 1-3), then kind+status specifics (rows 4-9), then the conservative {@link #INFORMATIONAL}
     * floor (row 10) which makes the function total.
     */
    static DocTrust derive(DocKind kind, DocStatus status) {
        // Rows 1-3: status takes precedence regardless of kind.
        if (status == DocStatus.ARCHIVED) {
            return ARCHIVED;
        }
        if (status == DocStatus.SUPERSEDED) {
            return SUPERSEDED;
        }
        if (status == DocStatus.DEPRECATED) {
            return HISTORICAL;
        }
        // Row 4: the 160 forward-vocabulary constants.
        if (kind == DocKind.JAVADOC && status == DocStatus.ACTIVE) {
            return AUTHORITATIVE;
        }
        // Row 5.
        if (kind == DocKind.GUIDE && status == DocStatus.ACTIVE) {
            return VERIFIED;
        }
        // Row 6.
        if (kind == DocKind.ADR && status == DocStatus.ACCEPTED) {
            return DECIDED;
        }
        // Row 7: proposals (any status not caught above), or draft/proposed ADRs.
        if (kind == DocKind.PROPOSAL
                || (kind == DocKind.ADR && (status == DocStatus.DRAFT || status == DocStatus.PROPOSED))) {
            return PROPOSED;
        }
        // Row 8: research (any status not caught above), or draft specs.
        if (kind == DocKind.RESEARCH || (kind == DocKind.SPEC && status == DocStatus.DRAFT)) {
            return RESEARCH;
        }
        // Row 9.
        if (kind == DocKind.README || kind == DocKind.CHANGELOG) {
            return INFORMATIONAL;
        }
        // Row 10: conservative floor (unknown kind, unrecognized status folded to active, any other cell).
        return INFORMATIONAL;
    }
}
