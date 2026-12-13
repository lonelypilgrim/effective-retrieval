package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 (FR-005a) — the closed bound roster, checked against each tool's own MCP INPUT schema.
 *
 * <p>The rule this enforces is the one that survived a refutation. An earlier revision required every
 * emitted bound name to be a declared input of its tool; that is false for search-budget exhaustion on
 * {@code impact}, {@code traverse} and {@code explain_related}, whose real bound is the server-side
 * {@code traceNodeBudget} — in no input schema, raisable by no argument. Reporting a nearby caller control
 * instead would have named something that did not bound the result; omitting the bound would have hidden a
 * genuine cut. So a name may be absent from the input schema <em>only</em> when it is declared
 * {@code relaxable:false}, and this test is what keeps that escape hatch from widening into a free string.
 */
class CompletenessBoundRosterTest {

    /** The roster from {@code specs/339-response-completeness-envelope/evidence.md} §3. */
    private static final Map<String, Set<String>> RELAXABLE_BY_TOOL = Map.of(
            "impact", Set.of("maxResults", "maxResponseSize"),
            "traverse", Set.of("maxPaths"),
            "query_graph", Set.of("budget", "limit", "maxDepth"),
            "explain_related", Set.of("maxPaths"),
            "assemble_related_context", Set.of("maxResponseSize"),
            "assemble_review_context", Set.of("maxContextItems"));

    private static final Set<String> NOT_RELAXABLE = Set.of("traceNodeBudget", "claimCap");

    @Test
    void everyRelaxableBoundNameIsARealInputOfItsOwnTool() throws Exception {
        for (Map.Entry<String, Set<String>> entry : RELAXABLE_BY_TOOL.entrySet()) {
            Set<String> inputs = inputProperties(entry.getKey());
            for (String bound : entry.getValue()) {
                assertThat(inputs)
                        .as("%s declares bound '%s' as relaxable, so an agent will try to change it — "
                                + "it must actually be an argument that tool accepts", entry.getKey(), bound)
                        .contains(bound);
            }
        }
    }

    @Test
    void everyNonRelaxableBoundIsAbsentFromEveryInputSchema() throws Exception {
        for (String tool : RELAXABLE_BY_TOOL.keySet()) {
            Set<String> inputs = inputProperties(tool);
            for (String bound : NOT_RELAXABLE) {
                assertThat(inputs)
                        .as("'%s' is marked relaxable:false precisely because no caller input governs it. "
                                + "If it ever becomes an input of %s, the flag becomes a lie and must be "
                                + "flipped — this cell is what forces that to be noticed", bound, tool)
                        .doesNotContain(bound);
            }
        }
    }

    private static Set<String> inputProperties(String tool) throws Exception {
        try (InputStream in = CompletenessBoundRosterTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/" + tool + ".schema.json")) {
            assertThat(in).as("schema for %s must be on the classpath", tool).isNotNull();
            JsonNode root = new ObjectMapper().readTree(in);
            JsonNode props = root.path("inputSchema").path("properties");
            java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
            props.fieldNames().forEachRemaining(names::add);
            // assemble_review_context nests its bounds under `controls`.
            JsonNode controls = props.path("controls").path("properties");
            controls.fieldNames().forEachRemaining(names::add);
            return names;
        }
    }

    @Test
    void theRosterCoversEverySurfaceTheFeatureTouches() {
        assertThat(RELAXABLE_BY_TOOL.keySet())
                .as("all six FR-001 surfaces, so a new emit site cannot quietly skip the roster check")
                .containsExactlyInAnyOrderElementsOf(List.of("impact", "traverse", "query_graph",
                        "explain_related", "assemble_related_context", "assemble_review_context"));
    }
}
