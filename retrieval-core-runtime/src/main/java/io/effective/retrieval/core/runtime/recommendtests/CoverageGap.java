package io.effective.retrieval.core.runtime.recommendtests;

/**
 * Feature 152 — a FIRST-CLASS coverage gap (FR-011): a change-set member for which NO test was recommended.
 * 70.5% of OpenMRS {@code java.method}s are gaps, so this is the common, expected output, never an edge case.
 * A gap is per-artifact and NEVER causes a wholesale reject (C-2).
 *
 * @param artifactId the change-set member with no recommended test
 * @param reason     {@link #REASON_NOT_INDEXED} (unknown id) / {@link #REASON_KIND_NOT_COVERABLE} (resolvable
 *                   id of an unsupported v1 kind) / {@link #REASON_NO_TEST_LINK} (a coverable kind with zero
 *                   test path)
 * @param hint       a human-actionable hint
 */
public record CoverageGap(String artifactId, String reason, String hint) {

    /** The id does not resolve in the snapshot (unknown / not indexed). */
    public static final String REASON_NOT_INDEXED = "not-indexed";

    /** The id resolves but its kind is not a v1 coverable kind ({@code java.method}/{@code java.class}). */
    public static final String REASON_KIND_NOT_COVERABLE = "kind-not-coverable";

    /** The id resolves to a coverable kind but the graph holds zero test path for it. */
    public static final String REASON_NO_TEST_LINK = "no-test-link";

    public static CoverageGap notIndexed(String artifactId) {
        return new CoverageGap(artifactId, REASON_NOT_INDEXED,
                "id is not in the index; check the id or re-index. Absence is NOT a coverage claim.");
    }

    public static CoverageGap kindNotCoverable(String artifactId) {
        return new CoverageGap(artifactId, REASON_KIND_NOT_COVERABLE,
                "recommend_tests v1 covers java.method and java.class only; this kind has no coverage model.");
    }

    public static CoverageGap noTestLink(String artifactId) {
        return new CoverageGap(artifactId, REASON_NO_TEST_LINK,
                "no test→code link found in the graph — write a test BEFORE changing this code. "
                        + "Absence means no link was found, NEVER that no test exists.");
    }
}
