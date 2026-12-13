package io.effective.retrieval.core.runtime.recommendtests;

import java.util.Comparator;
import java.util.List;

/**
 * Feature 152 — one recommended, runnable test in a {@link RecommendTestsResult}. Carries the evidence-kind
 * BANNER {@code tier} (the strongest tier this test holds across the change-set, FR-008), the ACTUAL graph
 * {@code confidence} it was reached by ({@code INFERRED}/{@code HEURISTIC} — NEVER a synthetic {@code EXACT};
 * the 149/151 tier-honesty lesson), the change-set artifacts it covers (each {@link CoversEntry} carrying its
 * own per-entry tier, gate-2 I2), and best-effort run hints.
 *
 * <p>The {@code module} is the relative module PATH derived by splitting {@code sourceLocation} on
 * {@code /src/} (e.g. {@code api}, {@code test-suite/module/api}); it is {@code null} when there is no
 * {@code /src/} segment. The artifact {@code module} field (uniformly {@code "root"}) is NEVER trusted. The
 * {@code command} ({@code ./mvnw -pl <module> test -Dtest=<selector>}) is present ONLY when {@code module}
 * was derived; a null-module test OMITS {@code command} (never a garbage {@code -pl}).
 *
 * @param testId           the covering {@code test.junit.method} id
 * @param testClass        the test class FQN
 * @param method           the test method (simple) name
 * @param selector         {@code <SimpleClass>#<method>} surefire selector
 * @param tier             the BANNER evidence-kind tier (strongest across the change-set)
 * @param confidence       the ACTUAL underlying link confidence ({@code INFERRED}/{@code HEURISTIC})
 * @param coversArtifacts  the change-set artifacts this test covers, each with its own per-entry tier —
 *                         read by {@link #callEvidenceCoversCount()}, the primary ranking key since 334
 * @param sourcePath       the test source path (from the test artifact evidence/sourceLocation)
 * @param module           the relative module PATH (or {@code null})
 * @param command          {@code ./mvnw -pl <module> test -Dtest=<selector>} (or {@code null} when no module)
 * @param itHint           an OPTIONAL advisory {@code IT}-suffix name hint (string heuristic; may be null)
 */
public record RecommendedTest(
        String testId,
        String testClass,
        String method,
        String selector,
        Tier tier,
        String confidence,
        List<CoversEntry> coversArtifacts,
        String sourcePath,
        String module,
        String command,
        String itHint
) {
    public RecommendedTest {
        coversArtifacts = coversArtifacts == null ? List.of() : List.copyOf(coversArtifacts);
    }

    /** Number of change-set artifacts this test covers, at any tier (the breadth key, FR-009). */
    public int coversCount() {
        return coversArtifacts.size();
    }

    /**
     * Feature 334 (FR-016): number of change-set artifacts this test covers <strong>by call evidence</strong>
     * — the ones it demonstrably reaches, as opposed to merely sharing a name with.
     */
    public int callEvidenceCoversCount() {
        int n = 0;
        for (CoversEntry entry : coversArtifacts) {
            if (entry.tier() == Tier.CALL_EVIDENCE) {
                n++;
            }
        }
        return n;
    }

    /**
     * Deterministic ranking within a tier band: {@code callEvidenceCoversCount} DESC → {@code coversCount}
     * DESC → confidence rank → {@code testId} ASC (deterministic tiebreak). The fat-integration-test
     * pathology (a giant test ranking first) is acknowledged and accepted for v1.
     *
     * <p><b>Feature 334 (FR-016/FR-017)</b> inserted the leading key. Banding by banner tier happens BEFORE
     * this comparator, so the defect it fixes was strictly intra-band: ranking on the raw
     * {@code coversArtifacts.size()} counted a {@code class-naming} cover exactly like a
     * {@code call-evidence} one, and a test that reached ONE changed artifact while sharing a name with nine
     * outranked one that reached five. Each {@link CoversEntry} has carried its own {@link Tier} since
     * feature 152 (gate-2 I2) precisely so this distinction would not be flattened; the ranking was the one
     * place that flattened it anyway. Every prior key is retained in its original order, so the comparator
     * stays total and deterministic and a band with no call evidence orders exactly as before.
     */
    public static final Comparator<RecommendedTest> RANK_ORDER =
            Comparator.comparingInt((RecommendedTest t) -> t.callEvidenceCoversCount()).reversed()
                    .thenComparing(Comparator.comparingInt(RecommendedTest::coversCount).reversed())
                    .thenComparingInt(t -> confidenceRank(t.confidence()))
                    .thenComparing(RecommendedTest::testId);

    static int confidenceRank(String confidence) {
        return switch (confidence == null ? "" : confidence) {
            case "MANUAL", "EXACT" -> 0; // strongest band (MANUAL == certain, 086 precedent); ordinal-consistent
            case "INFERRED" -> 1;
            default -> 2; // HEURISTIC / unknown
        };
    }
}
