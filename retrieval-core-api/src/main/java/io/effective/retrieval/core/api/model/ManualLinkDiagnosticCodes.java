package io.effective.retrieval.core.api.model;

/**
 * Feature 101: closed shared diagnostic-code namespace for core-owned manual-link
 * ({@code manualLinks} in {@code retrieval-profile.yml}) failures and aggregates. Emitted at the
 * indexing emit point onto the run's {@code globalDiagnostics} → the {@code IndexingManifest} (the
 * asserted observable survival surface, SC-008). Each code carries a {@code recommendedAction}
 * (see {@link #recommendedAction(String)}). Mirrors {@link ProfileDiagnosticCodes}.
 *
 * <p>No {@code manual_link.malformed_id}: artifact-id SHAPE is not policed (ids are free-form;
 * {@code Artifact} validates {@code kind} only). The authoritative typo guard is exact membership
 * in the post-dedup artifact-id set ({@link #UNRESOLVED}).
 */
public final class ManualLinkDiagnosticCodes {
    /** WARN: a blank {@code from}/{@code to} OR an id not in the post-dedup artifact-id set; no link. */
    public static final String UNRESOLVED = "manual_link.unresolved";
    /** WARN: missing/blank {@code rationale} (the auditable evidence); no link. */
    public static final String MISSING_RATIONALE = "manual_link.missing_rationale";
    /** WARN: the type AND-gate {@code (known OR manual.-prefixed) AND syntactically valid} failed; no link. */
    public static final String INVALID_TYPE = "manual_link.invalid_type";
    /** WARN: {@code from == to} (a self-edge is meaningless for traversal); no link. */
    public static final String SELF_LINK = "manual_link.self_link";
    /** INFO: a second spec with the same {@code (from,type,to)} triple this run; one link kept. */
    public static final String DUPLICATE = "manual_link.duplicate";
    /** INFO: SINGLE aggregate per run carrying the count of appended manual links (not budget-sampled). */
    public static final String EMITTED = "manual_link.emitted";

    private ManualLinkDiagnosticCodes() {
    }

    /** The fixed {@code recommendedAction} for each {@code manual_link.*} code (FR-015). */
    public static String recommendedAction(String code) {
        return switch (code) {
            case UNRESOLVED -> "Check that from/to are non-blank and exactly match an indexed artifact id; "
                    + "re-index after correcting the manualLinks entry.";
            case MISSING_RATIONALE -> "Add a non-empty rationale; it is the manual link's auditable evidence.";
            case INVALID_TYPE -> "Use a known engine link type or a 'manual.'-prefixed lower-case namespaced "
                    + "type (no hyphens, no uppercase).";
            case SELF_LINK -> "A self-edge (from == to) is meaningless; fix the from/to ids.";
            case DUPLICATE -> "Remove the duplicate manualLinks entry; only one link was emitted for the triple.";
            case EMITTED -> "Informational: the count of manual links emitted from the profile this run.";
            default -> "Inspect indexing diagnostics and retry.";
        };
    }
}
