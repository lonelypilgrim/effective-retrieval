package io.effective.retrieval.mcp.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GetArtifactToolTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void returnsArtifactEnvelopeWithResponseConfidence() throws JsonProcessingException {
        Artifact artifact = new Artifact("java.class:OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService", "summary", "text", "src/OrderService.java:L1-L5",
                Map.of(), "java-plugin", "generation-1",
                List.of(new Evidence("java-plugin", "src/OrderService.java", 1, 5, "class", "fixture",
                        Confidence.EXACT)));
        GetArtifactTool tool = new GetArtifactTool(new McpRetrievalFacade(new CapturingRetrievalService(artifact)));

        RetrievalEnvelope<Artifact> result = tool.handle(Map.of("artifactId", artifact.id()));
        String json = JSON.writeValueAsString(result);

        assertThat(result.result()).isEqualTo(artifact);
        assertThat(result.responseConfidence().highest()).isEqualTo(Confidence.EXACT);
        assertThat(result.responseConfidence().countsByBand()).containsEntry("EXACT", 1);
        assertThat(json).contains("\"responseConfidence\"");
    }

    @Test
    void missingArtifactReturnsArtifactNotFoundError() throws JsonProcessingException {
        // Feature 129: a missing artifact now returns error.code=="artifact.not_found" (not null error).
        // The CapturingRetrievalService reports a live generation so the not-found branch (not the
        // not-indexed branch) fires. Intent preserved: the result is null and the error is populated.
        Artifact artifact = new Artifact("java.class:OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService", "summary", "text", "src/OrderService.java:L1-L5",
                Map.of(), "java-plugin", "generation-1",
                List.of(new Evidence("java-plugin", "src/OrderService.java", 1, 5, "class", "fixture",
                        Confidence.EXACT)));
        GetArtifactTool tool = new GetArtifactTool(new McpRetrievalFacade(new CapturingRetrievalService(artifact)));

        RetrievalEnvelope<Artifact> result = tool.handle(Map.of("artifactId", "java.class:Missing"));
        String json = JSON.writeValueAsString(result);

        assertThat(result.result()).isNull();
        // Feature 129: error is now populated (not null) on not-found
        assertThat(result.error()).isNotNull();
        assertThat(result.error().code()).isEqualTo("artifact.not_found");
        assertThat(result.error().retryable()).isFalse();
        assertThat(result.error().hint()).isNotEmpty();
        // generation reflects the real status from CapturingRetrievalService
        assertThat(result.generation().freshness()).isEqualTo("FRESH");
        assertThat(result.generation().artifactGenerationId()).isEqualTo("gen-art-1");
        assertThat(json).contains("\"code\":\"artifact.not_found\"");
        assertThat(json).contains("\"retryable\":false");
    }

    @Test
    @SuppressWarnings("unchecked")
    void toPayloadKeepsFullEvidenceAsMapsWithNullSnippetAndLinesOmitted() {
        // FR-012: get_artifact is a DETAIL surface — it keeps the FULL evidence list, but as
        // null-stripped Maps (not raw records). Evidence 0 has every field; evidence 1 has no
        // lines/snippet → those null sub-fields must be absent on the second Map.
        Evidence full = new Evidence("java-plugin", "src/OrderService.java", 1, 5, "class OrderService {",
                "class declaration", Confidence.EXACT);
        Evidence sparse = new Evidence("naming-plugin", "src/OrderService.java", null, null, null,
                "name match", Confidence.HEURISTIC);
        Artifact artifact = new Artifact("java.class:OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService", "summary", "text",
                "src/OrderService.java:L1-L5", Map.of(), "java-plugin", "generation-1",
                List.of(full, sparse));
        RetrievalEnvelope<Artifact> envelope = RetrievalEnvelope.success(
                "gen-art-1", "gen-graph-1", "FRESH", artifact);

        Map<String, Object> payload =
                (Map<String, Object>) ResponseJson.compact(GetArtifactTool.toPayload(envelope));
        Map<String, Object> result = (Map<String, Object>) payload.get("result");
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) result.get("evidence");

        assertThat(evidence).hasSize(2);
        // Entry 0: all fields present, exact values, declared order.
        assertThat(evidence.get(0)).containsExactly(
                Map.entry("producer", "java-plugin"),
                Map.entry("sourcePath", "src/OrderService.java"),
                Map.entry("lineStart", 1),
                Map.entry("lineEnd", 5),
                Map.entry("snippet", "class OrderService {"),
                Map.entry("reason", "class declaration"),
                Map.entry("confidence", "EXACT"));
        // Entry 1: null snippet/lines omitted; present fields intact.
        assertThat(evidence.get(1)).containsExactly(
                Map.entry("producer", "naming-plugin"),
                Map.entry("sourcePath", "src/OrderService.java"),
                Map.entry("reason", "name match"),
                Map.entry("confidence", "HEURISTIC"));
        assertThat(evidence.get(1)).doesNotContainKeys("lineStart", "lineEnd", "snippet");
    }

    private static final class CapturingRetrievalService extends RetrievalService {
        private final Artifact artifact;

        private CapturingRetrievalService(Artifact artifact) {
            this.artifact = artifact;
        }

        @Override
        public RetrievalStatus status() {
            // Feature 129: must return a non-null artifactGenerationId so the helper can distinguish
            // "not-found in a built index" from "project not indexed".
            return new RetrievalStatus("gen-art-1", "gen-graph-1", "FRESH", List.of());
        }

        @Override
        public Optional<Artifact> getArtifact(String artifactId) {
            return artifact.id().equals(artifactId) ? Optional.of(artifact) : Optional.empty();
        }
    }
}
