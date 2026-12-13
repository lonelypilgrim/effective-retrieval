package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 177 (FR-020/FR-021, SC-005): the deterministic, in-process, LLM-free description-quality gate. It
 * consumes the REAL served {@code tools/list} descriptions (the 149/172 lesson — gate on served bytes, not an
 * in-memory idealization) and asserts:
 * <ol>
 *   <li>per-tool required discriminating-keyword coverage (a fixed enumerated table);</li>
 *   <li>no confusable description pair — pairwise token-Jaccard &lt; 0.40, with the 4 known collision pairs
 *       asserted explicitly AND in the all-pairs sweep;</li>
 *   <li>each description is non-blank, not the legacy stub, ≤ 220 chars, and a single sentence.</li>
 * </ol>
 */
class DescriptionQualityGateTest {
    private static final double JACCARD_THRESHOLD = 0.40;
    private static final int MAX_DESCRIPTION_CHARS = 220;
    private static final Set<String> STOP_WORDS =
            Set.of("the", "a", "an", "of", "to", "for", "and", "or", "with");

    /** FR-020.1: each tool's served description must contain ≥1 of its discriminating keywords (data-model §4). */
    private static final Map<String, List<String>> REQUIRED_KEYWORDS = requiredKeywords();

    @Test
    void everyServedDescriptionContainsItsRequiredDiscriminatingKeyword() {
        Map<String, String> descriptions = servedDescriptions();

        assertThat(descriptions.keySet())
                .as("the gate must cover all 30 served Advanced-tier tools")
                .hasSize(30); // Feature 191: + find_unreferenced. Feature 193: + explain_stack_trace.
                              // Feature 204: + query_graph. Feature 212: + assemble_review_context.
                              // Feature 236: + detect_smells. Feature 267: one tool retired.
                              // Feature 272: + structural_search. Feature 292: + resolve_symbol.
                              // Feature 321: + check_facts.
        List<String> failures = new ArrayList<>();
        descriptions.forEach((tool, description) -> {
            List<String> required = REQUIRED_KEYWORDS.get(tool);
            assertThat(required).as("missing keyword table entry for %s", tool).isNotNull();
            String lower = description.toLowerCase(java.util.Locale.ROOT);
            boolean ok = required.stream().anyMatch(k -> lower.contains(k.toLowerCase(java.util.Locale.ROOT)));
            if (!ok) {
                failures.add(tool + " (none of " + required + ") in: \"" + description + "\"");
            }
        });
        assertThat(failures).as("tools missing their discriminating keyword").isEmpty();
    }

    @Test
    void noServedDescriptionIsBlankStubbedOverlongOrMultiSentence() {
        Map<String, String> descriptions = servedDescriptions();

        List<String> failures = new ArrayList<>();
        descriptions.forEach((tool, description) -> {
            if (description == null || description.isBlank()) {
                failures.add(tool + ": blank");
            } else {
                if (description.contains("Core MCP entrypoint tool")) {
                    failures.add(tool + ": legacy stub");
                }
                if (description.length() > MAX_DESCRIPTION_CHARS) {
                    failures.add(tool + ": " + description.length() + " chars > " + MAX_DESCRIPTION_CHARS);
                }
                if (isMultiSentence(description)) {
                    failures.add(tool + ": multi-sentence");
                }
            }
        });
        assertThat(failures).as("description hygiene violations").isEmpty();
    }

    @Test
    void noServedDescriptionPairIsConfusable() {
        Map<String, String> descriptions = servedDescriptions();
        Map<String, Set<String>> tokens = new LinkedHashMap<>();
        descriptions.forEach((tool, description) -> tokens.put(tool, tokenize(description)));

        List<String> tools = new ArrayList<>(descriptions.keySet());
        List<String> failures = new ArrayList<>();
        for (int i = 0; i < tools.size(); i++) {
            for (int j = i + 1; j < tools.size(); j++) {
                double jaccard = jaccard(tokens.get(tools.get(i)), tokens.get(tools.get(j)));
                if (jaccard >= JACCARD_THRESHOLD) {
                    failures.add(String.format("%s/%s = %.3f", tools.get(i), tools.get(j), jaccard));
                }
            }
        }
        assertThat(failures).as("confusable description pairs (token-Jaccard ≥ %.2f)", JACCARD_THRESHOLD).isEmpty();
    }

    @Test
    void theFourKnownCollisionPairsAreBelowThreshold() {
        Map<String, String> descriptions = servedDescriptions();

        assertGuardedPairBelowThreshold(descriptions, "search_artifacts", "search_source");
        assertGuardedPairBelowThreshold(descriptions, "impact", "recommend_tests");
        assertGuardedPairBelowThreshold(descriptions, "traverse", "trace_boundary_flow");
        assertGuardedPairBelowThreshold(descriptions, "get_artifact", "get_code_fragment");
        // Feature 180 (FR-045): the Core tier gate — assemble_related_context vs its three closest
        // semantic neighbors. Measured 0.029 / 0.097 / 0.029 ≪ 0.40 → TIER = CORE.
        assertGuardedPairBelowThreshold(descriptions, "assemble_related_context", "search_artifacts");
        assertGuardedPairBelowThreshold(descriptions, "assemble_related_context", "assemble_fix_context");
        assertGuardedPairBelowThreshold(descriptions, "assemble_related_context", "search_source");
    }

    private static void assertGuardedPairBelowThreshold(Map<String, String> descriptions, String a, String b) {
        double jaccard = jaccard(tokenize(descriptions.get(a)), tokenize(descriptions.get(b)));
        assertThat(jaccard)
                .as("guarded pair %s/%s token-Jaccard must be < %.2f (was %.3f)", a, b, JACCARD_THRESHOLD, jaccard)
                .isLessThan(JACCARD_THRESHOLD);
    }

    private static Map<String, String> servedDescriptions() {
        // FR-021: parse back the SAME structured definitions the client receives (built from the real served map).
        McpToolGateway advanced = McpServerMain.gatewayForTier(true);
        Map<String, String> out = new LinkedHashMap<>();
        for (Map<String, Object> tool : McpServerMain.servedToolDefinitions(advanced)) {
            out.put(String.valueOf(tool.get("name")), String.valueOf(tool.get("description")));
        }
        return out;
    }

    private static boolean isMultiSentence(String description) {
        // A single sentence ends once; an interior ". " followed by an uppercase letter is a second sentence.
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("[.!?]\\s+[A-Z]").matcher(description);
        return matcher.find();
    }

    private static Set<String> tokenize(String description) {
        Set<String> tokens = new java.util.LinkedHashSet<>();
        for (String token : description.toLowerCase(java.util.Locale.ROOT).split("[^a-z0-9]+")) {
            if (!token.isBlank() && !STOP_WORDS.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() && b.isEmpty()) {
            return 0.0;
        }
        Set<String> intersection = new java.util.HashSet<>(a);
        intersection.retainAll(b);
        Set<String> union = new java.util.HashSet<>(a);
        union.addAll(b);
        return (double) intersection.size() / union.size();
    }

    private static Map<String, List<String>> requiredKeywords() {
        Map<String, List<String>> keywords = new LinkedHashMap<>();
        keywords.put("search_artifacts", List.of("artifact", "find", "search"));
        keywords.put("search_source", List.of("source", "lexical", "text"));
        keywords.put("get_code_fragment", List.of("fragment", "snippet", "source-code"));
        keywords.put("assemble_fix_context", List.of("change-context", "packet", "method"));
        keywords.put("impact", List.of("break", "impact", "affected", "reverse-dependency"));
        keywords.put("recommend_tests", List.of("test", "cover"));
        keywords.put("get_architecture", List.of("architecture", "overview"));
        keywords.put("traverse", List.of("graph", "traverse", "path"));
        keywords.put("get_tool_docs", List.of("documentation", "docs", "tool"));
        keywords.put("trace_boundary_flow", List.of("boundary", "entrypoint", "table"));
        keywords.put("explain_related", List.of("explain", "relate"));
        keywords.put("get_test_coverage", List.of("coverage", "test"));
        keywords.put("validate_refactoring", List.of("contract", "refactor", "rename", "breakage"));
        keywords.put("describe_artifact_structure", List.of("structure"));
        keywords.put("get_cluster_info", List.of("cluster"));
        keywords.put("get_plugin_info", List.of("plugin"));
        keywords.put("get_artifact", List.of("artifact", "record", "id"));
        keywords.put("quality_report", List.of("quality", "report"));
        keywords.put("manage_project_index", List.of("index", "reindex", "inspect"));
        keywords.put("manage_snapshot", List.of("snapshot", "export", "import"));
        keywords.put("read_cached_result", List.of("cache", "deferred", "handle", "result")); // Feature 179.
        keywords.put("assemble_related_context", List.of("working", "related", "packet")); // Feature 180.
        keywords.put("assemble_review_context", List.of("review", "reviewer")); // Feature 212.
        keywords.put("find_unreferenced", List.of("no extracted", "no incoming", "negative search",
                "absence")); // Feature 191.
        keywords.put("explain_stack_trace", List.of("stack trace", "frame")); // Feature 193.
        keywords.put("query_graph", List.of("reachable", "buckets", "aggregation")); // Feature 204.
        keywords.put("detect_smells", List.of("smell", "structural")); // Feature 236.
        keywords.put("structural_search", List.of("predicate", "attribute", "glob")); // Feature 272.
        keywords.put("resolve_symbol", List.of("symbol", "resolve", "artifact id", "collides")); // Feature 292.
        // Feature 321: "posture" is the discriminator -- it is the one thing no other tool says,
        // and the thing an agent must have read before it acts on a negative.
        keywords.put("check_facts", List.of("fact-check", "claim", "verdict", "posture"));
        return keywords;
    }
}
