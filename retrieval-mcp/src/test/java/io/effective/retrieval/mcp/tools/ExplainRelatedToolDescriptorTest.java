package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 182 (T031) — the {@code explain_related} MCP descriptor + Advanced-tier registration; the old
 * {@code explain_flow} tool is ABSENT from the served surface.
 */
class ExplainRelatedToolDescriptorTest {

    @Test
    void descriptorNamesExplainRelatedAndPointsAtItsSchema() {
        ExplainRelatedTool tool = new ExplainRelatedTool(new io.effective.retrieval.mcp.McpRetrievalFacade(
                new io.effective.retrieval.core.runtime.service.RetrievalService()));
        PluginToolDescriptor descriptor = tool.descriptor();

        assertThat(tool.name()).isEqualTo("explain_related");
        assertThat(descriptor.name()).isEqualTo("explain_related");
        assertThat(descriptor.inputSchemaRef()).isEqualTo("mcp/tools/explain_related.schema.json");
        assertThat(descriptor.outputSchemaRef()).isEqualTo("mcp/tools/explain_related.schema.json");
        assertThat(descriptor.maxResponseSize()).isGreaterThan(0);
    }

    @Test
    void explainRelatedIsRegisteredAdvancedTierAndExplainFlowIsAbsent() {
        McpToolGateway advanced = McpServerMain.gatewayForTier(true);
        var names = advanced.descriptors().stream().map(PluginToolDescriptor::name).toList();
        assertThat(names).contains("explain_related");
        assertThat(names).doesNotContain("explain_flow");
    }

    @Test
    void explainRelatedIsNotInTheCoreTier() {
        // Advanced-tier inheritance from explain_flow (A3): not promoted to Core.
        McpToolGateway core = McpServerMain.gatewayForTier(false);
        var names = core.descriptors().stream().map(PluginToolDescriptor::name).toList();
        assertThat(names).doesNotContain("explain_related", "explain_flow");
    }

    @Test
    void blankFromYieldsInvalidParameters() {
        ExplainRelatedTool tool = new ExplainRelatedTool(new io.effective.retrieval.mcp.McpRetrievalFacade(
                new io.effective.retrieval.core.runtime.service.RetrievalService()));
        Object result = tool.handle(Map.of("to", "a:2"));
        assertThat(result).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) result;
        assertThat(error).containsEntry("error", "invalid_parameters").containsEntry("tool", "explain_related");
    }

    @Test
    void unknownStyleYieldsInvalidParameters() {
        // data-model.md: a `style` outside the {proof, summary} enum is an invalid-parameters ERROR
        // (NOT a fall-through to proof-like behavior echoing the bad value).
        ExplainRelatedTool tool = new ExplainRelatedTool(new io.effective.retrieval.mcp.McpRetrievalFacade(
                new io.effective.retrieval.core.runtime.service.RetrievalService()));
        Object result = tool.handle(Map.of("from", "a:1", "to", "a:2", "style", "foo"));
        assertThat(result).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) result;
        assertThat(error).containsEntry("error", "invalid_parameters").containsEntry("tool", "explain_related");
        assertThat(String.valueOf(error.get("message"))).contains("style");
    }

    @Test
    void noToRoutesToForwardFlowAndCarriesPriorExplainFlowPayloadShape() {
        // FR-004 / SC-007: with no `to`, handle returns the FlowExplanationResult forward narration; the
        // served payload is byte-identical to the prior explain_flow ExplainFlowTool.toPayload shape.
        var flow = new io.effective.retrieval.core.api.model.FlowExplanationResult("java.class:Entry", "gen-1",
                io.effective.retrieval.core.api.model.GenerationFreshnessState.CURRENT, "1 flow step(s)",
                java.util.List.of(), null, java.util.List.of());
        ExplainRelatedTool tool = new ExplainRelatedTool(new io.effective.retrieval.mcp.McpRetrievalFacade(
                new io.effective.retrieval.core.runtime.service.RetrievalService()) {
            @Override
            public io.effective.retrieval.core.api.model.FlowExplanationResult explainFlow(
                    io.effective.retrieval.core.api.model.FlowExplanationQuery query) {
                return flow;
            }
        });
        Object result = tool.handle(Map.of("from", "java.class:Entry"));
        assertThat(result).isInstanceOf(io.effective.retrieval.core.api.model.FlowExplanationResult.class);
        Map<String, Object> payload = ExplainFlowTool.toPayload(
                (io.effective.retrieval.core.api.model.FlowExplanationResult) result);
        assertThat(payload).containsEntry("entryArtifactId", "java.class:Entry").containsKey("steps")
                .containsKey("responseConfidence");
    }

    @Test
    void toPayloadSummaryOmitsEvidencePacketAndPerHopRefs() {
        var hop = new io.effective.retrieval.core.runtime.explain.ProofHop(
                "a", "calls", "b", "EXACT", "desc", "EXACT", false, java.util.List.of("ev-1"));
        var mix = new java.util.LinkedHashMap<String, Integer>();
        mix.put("EXACT", 1);
        var path = new io.effective.retrieval.core.runtime.explain.ProofPath(
                java.util.List.of(hop), 1, "EXACT", mix, 1.0);
        var ev = new io.effective.retrieval.core.runtime.context.EvidenceRecord("ev-1", "a", "src/A.java",
                1, 2, "calls", "EXACT", "java-source", null, null);
        var summaryTrace = new io.effective.retrieval.core.runtime.explain.ProofTrace("a", "b", "gen", "FRESH",
                "summary", java.util.List.of(path), null, java.util.List.of(ev), false, java.util.List.of());

        Map<String, Object> payload = ExplainRelatedTool.toPayload(summaryTrace);
        assertThat(payload).doesNotContainKey("evidencePacket");
        @SuppressWarnings("unchecked")
        var pathMap = ((java.util.List<Map<String, Object>>) payload.get("paths")).get(0);
        assertThat(pathMap).containsEntry("aggregateBand", "EXACT");
        @SuppressWarnings("unchecked")
        var hops = (java.util.List<Map<String, Object>>) pathMap.get("hops");
        assertThat(hops.get(0)).doesNotContainKey("evidenceRefs");
        assertThat(hops.get(0)).containsKeys("sourceId", "linkType", "confidence");
    }
}
