package io.effective.retrieval.plugin.jpa;

/**
 * Feature 122 (D8): the persistence-API version diagnostic codes the plugin owns. All three route
 * through the {@code DiagnosticBudget} → {@code DiagnosticSummary} sampler at {@link #SAMPLE_LIMIT}
 * (mirrors the core {@code DUPLICATE_ARTIFACT_SAMPLE_LIMIT}).
 *
 * <ul>
 *   <li>{@link #FRAMEWORK_VERSION_AMBIGUOUS} (WARN) — same-scope evidence disagreement (FR-003a),
 *       emitted by the extractors via the conflict-aware store write (US2);</li>
 *   <li>{@link #FRAMEWORK_VERSION_UNKNOWN} (INFO) — no decisive evidence for an entity (FR-010);</li>
 *   <li>{@link #FRAMEWORK_VERSION_CONFLICT} (WARN) — cross-id dedup band collision (FR-012),
 *       emitted by the core dedup hook from the plugin-supplied {@code VersionConflictPlan}.</li>
 * </ul>
 */
public final class JpaVersionDiagnosticCodes {
    public static final String FRAMEWORK_VERSION_AMBIGUOUS = "jpa-hibernate.framework_version_ambiguous";
    public static final String FRAMEWORK_VERSION_UNKNOWN = "jpa-hibernate.framework_version_unknown";
    public static final String FRAMEWORK_VERSION_CONFLICT = "jpa-hibernate.framework_version_conflict";

    /** Sample limit mirroring the core {@code FRAMEWORK_VERSION_SAMPLE_LIMIT}/duplicate-merge sampler. */
    public static final int SAMPLE_LIMIT = 25;

    private JpaVersionDiagnosticCodes() {
    }
}
