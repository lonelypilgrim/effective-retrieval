package io.effective.retrieval.mcp.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpToolGateway;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ImpactToolTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void descriptorExposesBoundedImpactToolContract() {
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(new CapturingRetrievalService(
                new ImpactResult("java:OrderService", List.of(), GenerationFreshnessState.CURRENT, null, List.of()))));

        var descriptor = tool.descriptor();

        assertThat(tool.name()).isEqualTo("impact");
        assertThat(descriptor.name()).isEqualTo("impact");
        assertThat(descriptor.maxResponseSize()).isEqualTo(65536);
        assertThat(descriptor.timeoutClass()).isEqualTo("FAST");
        assertThat(descriptor.documentationRefs()).containsExactly("impact-analysis", "mcp-bounded-response");
        assertThat(descriptor.cliEquivalentStatus()).isEqualTo("SUPPORTED");
    }

    @Test
    void givenValidArtifactIdToolCallReturnsSerializedImpactedList() throws JsonProcessingException {
        CapturingRetrievalService service = new CapturingRetrievalService(
                new ImpactResult("java:OrderService",
                        List.of(new ImpactHop("java:com.acme.OrderController", "java.class",
                                "com.acme.OrderController", 2, "calls",
                                "src/main/java/com/acme/OrderController.java:L24-L51", Confidence.INFERRED)),
                        GenerationFreshnessState.CURRENT, null, List.of()));
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));

        ImpactResult result = tool.handle(Map.of(
                "artifactId", " java:OrderService ",
                "maxDepth", "3",
                "maxResults", 5,
                "maxResponseSize", "2048",
                "cursor", "cursor-2"));

        assertThat(result.originArtifactId()).isEqualTo("java:OrderService");
        assertThat(service.lastQuery.artifactId()).isEqualTo("java:OrderService");
        assertThat(service.lastQuery.cursor()).isEqualTo("cursor-2");
        assertThat(service.lastQuery.controls().maxDepth()).isEqualTo(3);
        assertThat(service.lastQuery.controls().maxResults()).isEqualTo(5);
        assertThat(service.lastQuery.controls().maxResponseSize()).isEqualTo(2048);

        // 130 US2: assert the actual emitted compact payload (ResponseJson over the toPayload Map),
        // not the raw record. Each hop is the uniform ArtifactRef: id (not artifactId), a structured
        // location parsed from the sourceLocation string, plus the traversal hopDistance/linkType.
        String json = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                ImpactTool.toPayload(result));

        assertThat(json).contains("\"impacted\":[");
        assertThat(json).contains("\"responseConfidence\":{\"highest\":\"INFERRED\",\"lowest\":\"INFERRED\","
                + "\"countsByBand\":{\"INFERRED\":1}}");
        assertThat(json).contains("\"id\":\"java:com.acme.OrderController\"");
        assertThat(json).doesNotContain("\"artifactId\"");
        assertThat(json).doesNotContain("\"sourceLocation\":");
        assertThat(json).contains("\"location\":{\"path\":\"src/main/java/com/acme/OrderController.java\","
                + "\"startLine\":24,\"endLine\":51");
        assertThat(json).contains("\"confidence\":\"INFERRED\"");
        assertThat(json).contains("\"hopDistance\":2");
        assertThat(json).contains("\"linkType\":\"calls\"");
    }

    @Test
    void payloadSerializesKindHistogramAsOrderedKindCountArrayWhenPresent() {
        // Feature 229 (FR-010): the served MCP wire form of impactedKindHistogram is an ordered
        // [{kind,count}] array, count-DESC then kind-ASC, mirroring the histogram builder's order.
        ImpactResult base = new ImpactResult("java:OrderService", List.of(),
                GenerationFreshnessState.CURRENT, null, List.of());
        ImpactResult result = base.withImpactedKindHistogram(List.of(
                new io.effective.retrieval.core.api.model.KindCount("java.method", 3),
                new io.effective.retrieval.core.api.model.KindCount("config.property", 1)));

        String json = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                ImpactTool.toPayload(result));

        assertThat(json).contains("\"impactedKindHistogram\":["
                + "{\"kind\":\"java.method\",\"count\":3},"
                + "{\"kind\":\"config.property\",\"count\":1}]");
    }

    @Test
    void payloadOmitsKindHistogramKeyWhenModelFieldIsNull() {
        // Feature 229 (byte-parity): a result without a histogram (null) must omit the key entirely so
        // empty/honest-zero paths stay byte-identical to the pre-feature output.
        ImpactResult result = new ImpactResult("java:OrderService", List.of(),
                GenerationFreshnessState.CURRENT, null, List.of());

        String json = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                ImpactTool.toPayload(result));

        assertThat(json).doesNotContain("impactedKindHistogram");
    }

    @Test
    void givenUnknownArtifactIdToolCallReturnsDiagnosticResultNotToolError() throws JsonProcessingException {
        CapturingRetrievalService service = new CapturingRetrievalService(
                new ImpactResult("java:missing", List.of(), GenerationFreshnessState.CURRENT, null,
                        List.of(diagnostic("impact.artifact_not_found"))));
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));

        ImpactResult result = tool.handle(Map.of("artifactId", "java:missing"));

        assertThat(result.impacted()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.artifact_not_found");
        assertThat(result.responseConfidence().highest()).isNull();
        assertThat(result.responseConfidence().lowest()).isNull();
        assertThat(result.responseConfidence().countsByBand()).isEmpty();
        assertThat(JSON.writeValueAsString(result)).contains("\"diagnostics\":[");
        assertThat(JSON.writeValueAsString(result))
                .contains("\"responseConfidence\":{\"highest\":null,\"lowest\":null,\"countsByBand\":{}}");
        assertThat(JSON.writeValueAsString(result)).contains("\"code\":\"impact.artifact_not_found\"");
    }

    @Test
    void givenLegacyTableAmbiguityToolCallReturnsJsonCompatibleCandidateDiagnostics() throws JsonProcessingException {
        String sales = "db.table:catalog=@missing;schema=u:SALES;table=u:ORDERS";
        String archive = "db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS";
        CapturingRetrievalService service = new CapturingRetrievalService(
                new ImpactResult("db.table:ORDERS", List.of(), GenerationFreshnessState.CURRENT, null,
                        List.of(new Diagnostic("db.table.legacy_ambiguous", DiagnosticSeverity.WARN,
                                "Legacy database table ID matches multiple qualified table artifacts.",
                                List.of(archive, sales), null, List.of(),
                                "Use the canonical qualified database table artifact ID.",
                                "generation-017", "impact-tool-test",
                                Map.of("requestedId", "db.table:ORDERS", "candidates", List.of(archive, sales))))));
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));

        ImpactResult result = tool.handle(Map.of("artifactId", "db.table:ORDERS"));
        String json = JSON.writeValueAsString(result);

        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("db.table.legacy_ambiguous");
        assertThat(json).contains("\"affectedArtifactIds\":[");
        assertThat(json).contains("\"requestedId\":\"db.table:ORDERS\"");
        assertThat(json).contains("\"candidates\":[");
    }


    @Test
    void givenMissingArtifactIdToolCallReturnsStructuredInvalidArtifactDiagnostic() {
        CapturingRetrievalService service = new CapturingRetrievalService(
                new ImpactResult("<null>", List.of(), GenerationFreshnessState.NOT_INDEXED, null,
                        List.of(diagnostic("impact.invalid_artifact_id"))));
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));

        ImpactResult result = tool.handle(Map.of());

        assertThat(service.lastQuery.artifactId()).isNull();
        assertThat(result.originArtifactId()).isEqualTo("<null>");
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("impact.invalid_artifact_id");
    }

    @Test
    void gatewayRegistersImpactToolUnderStableName() {
        CapturingRetrievalService service = new CapturingRetrievalService(
                new ImpactResult("db.table:orders", List.of(), GenerationFreshnessState.CURRENT, null, List.of()));
        McpToolGateway gateway = new McpToolGateway();

        gateway.registerImpact(new ImpactTool(new McpRetrievalFacade(service)));

        Object response = gateway.invoke("impact", Map.of("artifactId", "db.table:orders", "maxResults", 2));

        assertThat(response).isInstanceOf(ImpactResult.class);
        assertThat(((ImpactResult) response).originArtifactId()).isEqualTo("db.table:orders");
        assertThat(service.lastQuery.controls().maxResults()).isEqualTo(2);
    }

    private static final class CapturingRetrievalService extends RetrievalService {
        private final ImpactResult result;
        private ImpactQuery lastQuery;

        private CapturingRetrievalService(ImpactResult result) {
            this.result = result;
        }

        @Override
        public ImpactResult impact(ImpactQuery query) {
            lastQuery = query;
            return result;
        }
    }

    private static Diagnostic diagnostic(String code) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "Impact diagnostic for " + code,
                List.of(), null, List.of(), "Inspect impact query.", "generation-1", "impact-tool-test");
    }
}
