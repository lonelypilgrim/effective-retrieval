package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ProofResponseBounderTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class ProofDeliveryTest {
    private static final String TOOL = "explain_related";
    private FlowExplanationQuery observedFlow;

    // Use the real advanced registration for projection, with a smaller descriptor at the delivery seam.
    private final McpToolGateway registered = McpServerMain.gatewayForTier(true,
            new McpRetrievalFacade(new RetrievalService()) {
                @Override public ProofTrace explainRelated(ExplainRelatedRequest request) {
                    return request.to().equals("missing") ? negative() : trace(request.style());
                }

                @Override public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
                    observedFlow = query;
                    return new FlowExplanationResult(query.entryArtifactId(), "g",
                            GenerationFreshnessState.CURRENT, "forward only", List.of(), null, List.of());
                }
            }, null);

    private McpToolGateway gateway(int limit) {
        var gateway = new McpToolGateway();
        gateway.register(limit(limit), args -> registered.invoke(TOOL, args));
        return gateway;
    }

    private static Map<String, Object> request(String format, String style) {
        return Map.of("from", "source", "to", "sink", "style", style,
                "allowedLinkTypes", List.of("calls", "invokes"), "responseFormat", format);
    }

    private String wire(Map<String, Object> args, int limit) throws Exception {
        String input = JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/call",
                "params", Map.of("name", TOOL, "arguments", args))) + "\n";
        var out = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();
        int rc = McpServerMain.serve(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                out, new PrintStream(error, true, StandardCharsets.UTF_8), gateway(limit));
        assertThat(rc).as(error.toString(StandardCharsets.UTF_8)).isZero();
        JsonNode frame = JSON.readTree(out.toByteArray());
        assertThat(frame.path("id").asInt()).isOne();
        assertThat(frame.has("error")).isFalse();
        String content = frame.at("/result/content/0/text").asText();
        assertThat(content).isNotEmpty();
        assertThat(bytes(content)).isLessThanOrEqualTo(limit);
        String direct = ResponseJson.toJson(gateway(limit).invokeBounded(TOOL, args));
        assertThat(content).isEqualTo(direct);
        return content;
    }

    @Test
    void actualServingUsesTheActiveLimitAndKeepsSharedEvidence() throws Exception {
        assertThat(MaddDeliveryDecision.isSupported(TOOL)).isFalse();
        var args = request("json", "proof");
        String full = ResponseJson.toJson(registered.invoke(TOOL, args));
        assertThat(wire(args, bytes(full))).isEqualTo(full);
        JsonNode near = JSON.readTree(wire(args, bytes(full) - 1));
        assertThat(near.path("returnedPaths").asInt()).isEqualTo(19);
        assertPacket(near);
        String smaller = wire(args, 4800);
        assertPacket(JSON.readTree(smaller));
        assertThat(wire(args, 4800)).isEqualTo(smaller);
        assertThat(wire(args, bytes(full))).isEqualTo(full);
        JsonNode omitted = JSON.readTree(wire(args, 650));
        assertThat(omitted.path("omittedPaths").asInt()).isEqualTo(20);
        assertThat(omitted.path("reason").asText()).isEqualTo("first_path_too_large");
        assertThat(omitted.has("whyNot")).isFalse();
        assertThat(omitted.at("/completeness/bounds/0/name").asText()).isEqualTo("traceNodeBudget");
        assertThat(omitted.at("/completeness/bounds/1/name").asText()).isEqualTo("maxResponseSize");
        assertThat(omitted.at("/diagnostics/0").asText()).isEqualTo("trace.search_budget_exhausted");
    }

    @Test
    void renderedPathsAreIndivisibleAndEachRetainsItsOwnEvidence() throws Exception {
        for (String format : List.of("plain", "markdown")) {
            var args = request(format, "proof");
            String full = ResponseJson.toJson(registered.invoke(TOOL, args));
            int fullSize = bytes(full);
            assertThat(wire(args, fullSize)).isEqualTo(full);
            assertThat(fullSize).isGreaterThan(full.length());
            for (int budget : List.of(fullSize - 1, fullSize / 4)) {
                JsonNode envelope = JSON.readTree(wire(args, budget));
                assertThat(envelope.size()).isEqualTo(2);
                assertThat(envelope.path("responseFormat").asText()).isEqualTo(format);
                String rendered = envelope.path("rendered").asText();
                assertThat(rendered).contains(CODE, "summary", "trace.search_budget_exhausted",
                        "[ev-77]", "- ev-77: shared.java:1");
                int keep = count(rendered, "## Path ");
                assertThat(keep).isBetween(1, 19);
                if (budget == fullSize - 1) assertThat(keep).isEqualTo(19);
                assertThat(rendered).contains("returnedPaths=" + keep, "omittedPaths=" + (20 - keep),
                        "## Evidence (" + (keep + 1) + ")");
                assertThat(count(rendered, "- ev-77:")).isOne();
                assertThat(count(rendered, "[ev-77]")).isEqualTo(keep);
                for (int i = 0; i < keep; ++i) {
                    String id = "ev-" + (70 - i);
                    assertThat(rendered).contains("[" + id + "]", "- " + id + ": fixture/",
                            i + ".java:" + (200 + i) + "-" + (201 + i));
                }
                assertThat(rendered).doesNotContain("ev-" + (70 - keep), "via-" + keep + "-");
            }
        }
    }

    private static int count(String text, String marker) {
        return text.split(Pattern.quote(marker), -1).length - 1;
    }

    @Test
    void summaryNeverGrowsEvidenceWhenCut() throws Exception {
        for (String format : List.of("plain", "markdown", "json")) {
            var args = request(format, "summary");
            int size = size(registered.invoke(TOOL, args));
            String cut = wire(args, size / 2);
            assertThat(cut).contains(CODE, "returnedPaths", "maxDepth")
                    .doesNotContain("ev-77", "evidencePacket", "evidenceRefs", "## Evidence");
            if (format.equals("json")) assertThat(JSON.readTree(cut).path("returnedPaths").asInt()).isPositive();
            else assertThat(cut).contains("## Path 1:");
        }
    }

    @Test
    void oversizedNegativeAndMissingFirstPathHaveDifferentReasons() throws Exception {
        for (String format : List.of("plain", "markdown")) {
            var args = request(format, "proof");
            String zero = wire(args, 500);
            assertThat(zero).contains(CODE, "first_path_too_large", "returnedPaths=0", "omittedPaths=20")
                    .doesNotContain("## Path", "## Evidence", "why-not");
            Map<String, Object> negative = Map.of("from", "source", "to", "missing", "responseFormat", format);
            assertThat(wire(negative, 500)).contains(CODE, "explanation_too_large", "omittedPaths=0")
                    .doesNotContain("why-not");
            assertThat(JSON.readTree(wire(args, 64)).path("code").asText()).isEqualTo(CODE);
            assertThat(wire(args, 2)).isEqualTo("{}");
            assertThatThrownBy(() -> gateway(1).invokeBounded(TOOL, args))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void servedJsonCasesMatchOneDeclaredSchemaBranchAfterRestoringDefaults() throws Exception {
        var schema = io.effective.retrieval.mcp.schema.ServedSchemas.served().outputSchema(TOOL);
        var branches = ServedReplyConformanceTest.branches(schema);
        assertThat(branches.getFirst().path("properties").has("allowedLinkTypes")).isTrue();
        assertThat(branches.getFirst().path("properties").has("returnedPaths")).isTrue();
        for (String style : List.of("proof", "summary")) {
            for (int budget : List.of(65536, 6100, 510)) {
                JsonNode answer = OutputClosureReplyTest.restore(JSON.readTree(wire(request("json", style), budget)));
                int matches = 0;
                for (JsonNode branch : branches) {
                    if (io.effective.retrieval.mcp.golden.SchemaValidator.validate(branch, answer).isEmpty()) {
                        matches++;
                    }
                }
                assertThat(matches).as("%s at %d bytes", style, budget).isOne();
            }
        }
    }

    @Test
    void noTargetStillForwardsTheOriginalFlowScope() throws Exception {
        String scoped = wire(Map.of("from", "source", "allowedLinkTypes", List.of(" calls ", "calls", "invokes"),
                "maxDepth", 3), 65536);
        assertThat(observedFlow.entryArtifactId()).isEqualTo("source");
        assertThat(observedFlow.controls().allowedLinkTypes()).containsExactlyInAnyOrder("calls", "invokes");
        assertThat(observedFlow.controls().maxDepth()).isEqualTo(3);
        assertThat(scoped).contains("forward only").doesNotContain("returnedPaths", CODE);
        wire(Map.of("from", "source"), 65536);
        assertThat(observedFlow.controls().allowedLinkTypes()).isEmpty();
    }

    @Test
    void fittingFlowNeverTakesTheTargetPackingPath() throws Exception {
        for (String format : List.of("json", "markdown", "plain")) {
            Map<String, Object> args = Map.of("from", "source", "responseFormat", format);
            String before = ResponseJson.toJson(registered.invoke(TOOL, args));
            assertThat(wire(args, 65536)).isEqualTo(before)
                    .doesNotContain("returnedPaths", "omittedPaths", CODE);
        }
    }
}
