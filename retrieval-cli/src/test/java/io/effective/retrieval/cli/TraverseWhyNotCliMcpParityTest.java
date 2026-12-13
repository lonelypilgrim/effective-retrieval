package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.explain.TraverseWhyNot;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 254 (T023/T024) — MCP/CLI parity. The classified {@code whyNot} (traverse) and the enriched
 * {@code MISSING_ENDPOINT} message (explain_related) are computed ONCE in the service and projected
 * identically to MCP and CLI: a renderer field-parity check (T023) AND an end-to-end CLI command-path
 * check that the CLI command output equals the MCP projection for the same fixture/query (T024).
 */
class TraverseWhyNotCliMcpParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final TraverseWhyNot WHY_NOT = new TraverseWhyNot(
            "overloaded_method_id",
            "from id 'java.method:a.b.C#create' is a method id without a parameter signature; "
                    + "node ids are signature-qualified.",
            "Retry with one of these candidate ids: java.method:a.b.C#create(Map), "
                    + "java.method:a.b.C#create(String,Map)");

    private static final RetrievalService.TraverseResult EMPTY_WITH_WHYNOT =
            new RetrievalService.TraverseResult("FRESH", List.of(), false, List.of(), WHY_NOT);

    /** A facade that projects the SAME service results both surfaces would. */
    private static final class ParityFacade extends CliTestFixture.StubFacade {
        @Override
        public RetrievalService.TraverseResult traverse(RetrievalService.TraverseQuery query) {
            return EMPTY_WITH_WHYNOT;
        }

        @Override
        public ProofTrace explainRelated(ExplainRelatedRequest request) {
            WhyNot enriched = new WhyNot(WhyNot.MISSING_ENDPOINT,
                    "from artifact 'java.method:a.b.C#create' does not exist in the index; fix the id or "
                            + "re-index. Candidate ids: java.method:a.b.C#create(Map), "
                            + "java.method:a.b.C#create(String,Map)",
                    request.from(), request.to(), request.maxDepth(), null);
            return new ProofTrace(request.from(), request.to(), "gen", "FRESH", request.style(),
                    List.of(), enriched, List.of(), false, List.of());
        }
    }

    @Test
    void traverseWhyNotIsFieldEqualAcrossMcpRendererAndCliCommand() throws Exception {
        // MCP projection (the shared renderer) of the same service result.
        @SuppressWarnings("unchecked")
        var mcpWhyNot = (java.util.Map<String, Object>) io.effective.retrieval.mcp.render.TraverseRenderer
                .toPayload(EMPTY_WITH_WHYNOT).get("whyNot");
        assertThat(mcpWhyNot).isNotNull();

        // E2E CLI command-path projection (T024): run the actual `traverse` command.
        CliTestFixture.Invocation inv = CliTestFixture.run(new ParityFacade(),
                "traverse", "java.method:a.b.C#create", "--format", "json");
        assertThat(inv.exitCode()).isZero();
        JsonNode cliWhyNot = JSON.readTree(inv.stdout().strip()).get("whyNot");

        assertThat(cliWhyNot).as("CLI traverse must emit whyNot").isNotNull();
        // EXACTLY equal to the MCP projection (TQ-006e / FR-010 / RC-003 E2E).
        assertThat(cliWhyNot.get("code").asText()).isEqualTo(mcpWhyNot.get("code"));
        assertThat(cliWhyNot.get("message").asText()).isEqualTo(mcpWhyNot.get("message"));
        assertThat(cliWhyNot.get("recovery").asText()).isEqualTo(mcpWhyNot.get("recovery"));
        // And the candidate list is the exact ordered FR-004 list.
        assertThat(cliWhyNot.get("recovery").asText()).isEqualTo(
                "Retry with one of these candidate ids: java.method:a.b.C#create(Map), "
                        + "java.method:a.b.C#create(String,Map)");
    }

    @Test
    void explainRelatedEnrichedMessageIsEqualAcrossMcpProjectionAndCliCommand() throws Exception {
        ParityFacade facade = new ParityFacade();
        ProofTrace trace = facade.explainRelated(
                ExplainRelatedRequest.of("java.method:a.b.C#create", "java.method:a.b.D#to(Map)"));
        // The MCP projection of the same trace.
        @SuppressWarnings("unchecked")
        var mcpPayload = (java.util.Map<String, Object>)
                io.effective.retrieval.mcp.tools.ExplainRelatedTool.toPayload(trace);
        @SuppressWarnings("unchecked")
        var mcpWhyNot = (java.util.Map<String, Object>) mcpPayload.get("whyNot");
        assertThat(mcpWhyNot.get("message").toString()).contains("Candidate ids:");

        // E2E CLI command-path: run the actual `explain` command.
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "explain", "java.method:a.b.C#create", "java.method:a.b.D#to(Map)", "--format", "json");
        assertThat(inv.exitCode()).isZero();
        JsonNode cliWhyNot = JSON.readTree(inv.stdout().strip()).get("whyNot");

        assertThat(cliWhyNot.get("message").asText()).isEqualTo(mcpWhyNot.get("message"));
    }
}
