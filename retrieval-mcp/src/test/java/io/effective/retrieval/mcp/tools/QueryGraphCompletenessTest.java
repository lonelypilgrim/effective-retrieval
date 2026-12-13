package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 — completeness on {@code query_graph} (SC-008 a/c/f/g + silence).
 *
 * <p>{@code query_graph} is one of only two surfaces where the CLOSED posture is reachable at all
 * (FR-018): its type scope is a REQUESTED FILTER, so a query can be scoped to a test-only CLOSED type
 * without re-declaring any production edge type. On the other four surfaces the scope is either all
 * registered types or a hardcoded production set, so OPEN-wins merge can never yield CLOSED there.
 */
class QueryGraphCompletenessTest {

    @Test
    void aNonEmptyUncutResultCarriesNoCompletenessKey() {
        Map<String, Object> payload = QueryGraphTool.toPayload(
                result(List.of(node()), List.of(), false, List.of()), false, Set.of("calls"), openRegistry());

        assertThat(payload).doesNotContainKey("completeness");
    }

    @Test
    void anEmptyNodeSetSaysEmptyAndPrecedesTheNodesKey() {
        Map<String, Object> payload = QueryGraphTool.toPayload(
                result(List.of(), List.of(), false, List.of()), false, Set.of("calls"), openRegistry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block).containsEntry("state", "empty").containsEntry("posture", "open");

        List<String> keys = new ArrayList<>(payload.keySet());
        assertThat(keys.indexOf("completeness")).isEqualTo(keys.indexOf("nodes") - 1);
    }

    @Test
    void inBucketModeTheBlockPrecedesBucketsInsteadOfNodes() {
        Map<String, Object> payload = QueryGraphTool.toPayload(
                result(List.of(), List.of(), false, List.of()), true, Set.of("calls"), openRegistry());

        List<String> keys = new ArrayList<>(payload.keySet());
        assertThat(keys)
                .as("the two row-list keys are mode-exclusive, so adjacency must follow whichever is "
                        + "actually emitted — a rule pinned to 'nodes' would silently not hold under groupBy")
                .contains("buckets")
                .doesNotContain("nodes");
        assertThat(keys.indexOf("completeness")).isEqualTo(keys.indexOf("buckets") - 1);
    }

    @Test
    void anEmptyNodeSetCutByTheBudgetIsBudgetPartialNotEmpty() {
        Map<String, Object> payload = QueryGraphTool.toPayload(
                result(List.of(), List.of(), true, List.of(truncatedBy("budget"))), false,
                Set.of("calls"), openRegistry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block)
                .as("with budget:1 the walk breaks before examining a single neighbour, so zero nodes "
                        + "means 'never looked', not 'nothing reachable'")
                .containsEntry("state", "budget-partial");
        assertThat(boundNames(block)).containsExactly("budget");
    }

    @Test
    void aTruncatedNonEmptyResultNamesTheBoundThatFired() {
        Map<String, Object> payload = QueryGraphTool.toPayload(
                result(List.of(node()), List.of(), true, List.of(truncatedBy("depth"))), false,
                Set.of("calls"), openRegistry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block).containsEntry("state", "truncated");
        assertThat(boundNames(block))
                .as("the diagnostic's internal bound token is 'depth'; the agent's control is maxDepth, "
                        + "and the wire must name the argument it can actually change")
                .containsExactly("maxDepth");
    }

    @Test
    void aScopeOfOnlyClosedTypesReportsClosed() {
        Map<String, Object> payload = QueryGraphTool.toPayload(
                result(List.of(), List.of(), false, List.of()), false, Set.of("declares"), closedRegistry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block)
                .as("FR-009: this is the cell that fails if posture is ever a hardcoded literal. At this "
                        + "HEAD every production edge type is OPEN, so an assertion of 'open' would pass "
                        + "against a constant string and prove nothing")
                .containsEntry("posture", "closed");
    }

    @Test
    void oneOpenTypeInTheScopeKeepsTheWholeScopeOpen() {
        Map<String, Object> payload = QueryGraphTool.toPayload(
                result(List.of(), List.of(), false, List.of()), false, Set.of("declares", "calls"),
                closedRegistry());

        @SuppressWarnings("unchecked")
        Map<String, Object> block = (Map<String, Object>) payload.get("completeness");
        assertThat(block)
                .as("OPEN-wins: mixing a CLOSED relation with an OPEN one must not let the CLOSED one "
                        + "speak for both")
                .containsEntry("posture", "open");
    }

    private static List<String> boundNames(Map<String, Object> block) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bounds = (List<Map<String, Object>>) block.get("bounds");
        return bounds.stream().map(b -> (String) b.get("name")).toList();
    }

    private static Diagnostic truncatedBy(String bound) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("bound", bound);
        details.put("omittedCount", 3);
        return new Diagnostic("graph_query.truncated", DiagnosticSeverity.WARN, "truncated by " + bound,
                List.of(), null, List.of(), null, "g", "query_graph", details);
    }

    private static RetrievalService.GraphNodeRef node() {
        return new RetrievalService.GraphNodeRef("java.class:A", "java.class", "m", 1, "src/A.java:1-2");
    }

    private static RetrievalService.GraphQueryResult result(List<RetrievalService.GraphNodeRef> nodes,
            List<RetrievalService.AggregationBucket> buckets, boolean truncated,
            List<Diagnostic> diagnostics) {
        return new RetrievalService.GraphQueryResult("FRESH", nodes, buckets, 0, truncated, diagnostics);
    }

    private static EdgeTypeRegistry openRegistry() {
        return registry(new EdgeTypeDeclaration("calls", "calls", "EXACT", 1, false,
                NegativeClaimPosture.OPEN));
    }

    private static EdgeTypeRegistry closedRegistry() {
        return registry(
                new EdgeTypeDeclaration("declares", "declares", "EXACT", 1, false,
                        NegativeClaimPosture.CLOSED),
                new EdgeTypeDeclaration("calls", "calls", "EXACT", 1, false, NegativeClaimPosture.OPEN));
    }

    private static EdgeTypeRegistry registry(EdgeTypeDeclaration... declarations) {
        List<EdgeTypeDeclaration> list = List.of(declarations);
        List<String> linkTypes = list.stream().map(EdgeTypeDeclaration::name).toList();
        return EdgeTypeRegistry.build(List.of(new PluginDescriptor("fixture", "1", List.of(), List.of(),
                List.of(), linkTypes, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), list)), null);
    }
}
