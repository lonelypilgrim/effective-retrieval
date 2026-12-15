package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.recommendtests.CoverageGap;
import io.effective.retrieval.core.runtime.recommendtests.CoversEntry;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 152: the {@code recommend_tests} MCP tool — a deterministic, no-LLM, evidence-backed CHANGE-SET test
 * recommender that closes the change→verify loop. Delegates to the SHARED recommend-tests service (the same
 * path the CLI {@code recommend-tests} command uses) and maps the bounded {@link RecommendTestsResult} to the
 * JSON payload declared by {@code recommend_tests.schema.json}.
 *
 * <p>The description NAMES the tier-honesty caveat (no synthetic EXACT; {@code same_method_as} is the JOIN not
 * a tier; absence means no link, never no test) so an agent does not over-trust a small/empty test set (the
 * 133/149 over-trust lesson).
 */
public class RecommendTestsTool {
    public static final int MAX_RESPONSE_SIZE = 262_144;

    // Feature 177 (FR-001): slim one-sentence served description (feeds tools/list). The lossless rich prose
    // is preserved in MANUAL below and served by get_tool_docs (FR-010).
    private static final String DESCRIPTION =
            "Recommend which existing tests cover a planned change-set of artifact ids, ranked by evidence tier.";

    // Feature 177 (FR-010, FIX 1): the lossless rich manual, recoverable via get_tool_docs. (Was DESCRIPTION.)
    public static final String MANUAL =
            "Experimental testReferences on explicit production classes identify test types only. Each item carries "
            + "a source witness and a local test owner, never a run hint or proof of a call. Merge itemsDefaults into "
            + "each item before reading it. A partial or absent section is inconclusive. "
            + "Deterministic, no-LLM, evidence-backed CHANGE-SET test recommender that closes the change->verify "
            + "loop. Given artifactIds (a list of java.method/java.class ids you plan to or have changed) it "
            + "returns the existing tests that exercise the changed code, deduped + ranked + bounded, "
            + "partitioned into directEvidenceTests (call-evidence + class-naming tiers) and extendedTests "
            + "(adds the impact-radius tier: tests over the 1-hop reverse-dependency callers). Each test carries "
            + "its evidence-kind tier, the ACTUAL graph confidence (INFERRED/HEURISTIC), the change-set "
            + "artifacts it coversArtifacts (each with its own per-entry tier), and run hints (module, "
            + "Class#method selector, and a ./mvnw -pl <module> test -Dtest=<selector> command when the module "
            + "is derivable). Artifacts with no test path are returned as first-class coverageGaps. Mints NO "
            + "facts, runs NO resolver, calls NO LLM, emits NO score (feature 153 owns scoring). "
            + "TIER HONESTY (do NOT over-trust a small or empty test set): tiers are EVIDENCE-KIND labels, "
            + "never a synthetic EXACT; same_method_as is the JOIN mechanism, NEVER a tier or a coverage "
            + "confidence; the absence of a test in any tier means NO link was found in the graph, NEVER that "
            + "no test exists (70.5% of methods are coverage gaps). Bounded: input radius cap + per-tier output "
            + "cap + 262144-byte ceiling, with radiusTruncated/radiusOmittedCount (input) DISTINCT from "
            + "truncated/omittedCount (output). The shared MCP/CLI ceiling measures compact UTF8 content after "
            + "recall diagnostics. Oversized success keeps the largest whole direct-then-extended prefix with "
            + "all change-set, gap and recall context; delivery separates materialized, returned, byte-omitted "
            + "and count-cap-omitted tests. If required context or the first whole test cannot fit, "
            + "recommend_tests.delivery_refused reports known counts and omitted fields instead of an empty success. "
            + "followupHandle is only a diagnostic locator for count/radius caps, naming the last delivered test; "
            + "it is absent for byte-only loss. The accepted legacy cursor is ignored and does not resume. "
            + "Cached standard/full reads return canonical delivery whole when it fits. "
            + "If needed they drop only testReferences, then return a read_bound_too_small refusal if still oversized. "
            + "Read the same handle without the override to recover canonical delivery, which may itself be "
            + "partial or refused. A larger cached bound or CLI does not bypass the shared ceiling. Smaller "
            + "original change sets or targeted get_test_coverage/get_artifact calls allow inspection, not "
            + "guaranteed lossless continuation; their generation and count limits still apply. Error statuses (never ok): "
            + "recommend_tests.not_indexed (nothing bound/indexed), validation.empty_artifact_ids (empty "
            + "change-set), validation.too_many_artifacts (over 50 ids).";

    private final McpRetrievalFacade facade;

    public RecommendTestsTool() {
        this.facade = null;
    }

    public RecommendTestsTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "recommend_tests";
    }

    /** The documentation refs pinned by the descriptor-fields contract test (gate-3 I1). */
    public static List<String> documentationRefs() {
        return List.of("recommend-tests", "mcp-bounded-response");
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("recommend_tests", DESCRIPTION,
                "mcp/tools/recommend_tests.schema.json", "mcp/tools/recommend_tests.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(), documentationRefs(), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("RecommendTestsTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        List<String> artifactIds = stringList(values, "artifactIds");
        boolean includeExtended = bool(values, "includeExtended", true);
        int maxTestsPerTier = intValue(values, "maxTestsPerTier", 0);
        String projectRoot = string(values, "projectRoot", "");
        RecommendTestsResult result = projectRoot.isBlank()
                ? facade.recommendTests(artifactIds, includeExtended, maxTestsPerTier)
                : facade.recommendTests(artifactIds, includeExtended, maxTestsPerTier, Path.of(projectRoot));
        return toPayload(result);
    }

    /** Maps the bounded read-model value to the JSON output payload (recommend_tests.schema.json). */
    public static Map<String, Object> toPayload(RecommendTestsResult result) {
        return io.effective.retrieval.core.runtime.recommendtests.RecommendationPayload.toPayload(result);
    }

    /** Feature 168: shared with {@link AssembleFixContextTool}'s reconciled testView mapping (no duplication). */
    static List<Map<String, Object>> testsPayload(List<RecommendedTest> tests) {
        return io.effective.retrieval.core.runtime.recommendtests.RecommendationPayload.testsPayload(tests);
    }



    static List<Map<String, Object>> gapsPayload(List<CoverageGap> gaps) {
        return io.effective.retrieval.core.runtime.recommendtests.RecommendationPayload.gapsPayload(gaps);
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Map<String, Object> values, String key) {
        Object value = values.get(key);
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object o : list) {
                if (o != null) {
                    out.add(String.valueOf(o));
                }
            }
        } else if (value instanceof String s && !s.isBlank()) {
            out.add(s);
        }
        return out;
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object value = values.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }

    private static boolean bool(Map<String, Object> values, String key, boolean fallback) {
        Object value = values.get(key);
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

    private static int intValue(Map<String, Object> values, String key, int fallback) {
        Object value = values.get(key);
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
