package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 129 T008: determinism test — repeated identical calls against an unchanged index
 * yield byte-identical serialized error and generation blocks.
 */
class GetArtifactErrorDeterminismTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Artifact ARTIFACT = new Artifact(
            "java.class:com.example.OrderService", "java.class", "orders",
            "OrderService", "com.example.OrderService", "summary", "text",
            "src/OrderService.java:L1-L5",
            Map.of(), "test-plugin", "gen-art-1",
            List.of(new Evidence("test-plugin", "src/OrderService.java", 1, 5, "class", "fixture", Confidence.EXACT)));

    @Test
    void repeatedNotFoundCallsYieldIdenticalSerializedErrorAndGeneration() throws Exception {
        McpRetrievalFacade facade = new McpRetrievalFacade(new IndexedServiceWithNoArtifacts());

        @SuppressWarnings("unchecked")
        String json1 = JSON.writeValueAsString(extractErrorAndGeneration(facade.getArtifact("java.class:X")));
        @SuppressWarnings("unchecked")
        String json2 = JSON.writeValueAsString(extractErrorAndGeneration(facade.getArtifact("java.class:X")));
        @SuppressWarnings("unchecked")
        String json3 = JSON.writeValueAsString(extractErrorAndGeneration(facade.getArtifact("java.class:X")));

        assertThat(json1).isEqualTo(json2);
        assertThat(json2).isEqualTo(json3);
    }

    @Test
    void repeatedNotIndexedCallsYieldIdenticalSerializedErrorAndGeneration() throws Exception {
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());

        @SuppressWarnings("unchecked")
        String json1 = JSON.writeValueAsString(extractErrorAndGeneration(facade.getArtifact("java.class:X")));
        @SuppressWarnings("unchecked")
        String json2 = JSON.writeValueAsString(extractErrorAndGeneration(facade.getArtifact("java.class:X")));

        assertThat(json1).isEqualTo(json2);
    }

    @Test
    void repeatedSuccessCallsYieldIdenticalSerializedGeneration() throws Exception {
        McpRetrievalFacade facade = new McpRetrievalFacade(new IndexedServiceWithArtifact(ARTIFACT));

        @SuppressWarnings("unchecked")
        String gen1 = JSON.writeValueAsString(facade.getArtifact(ARTIFACT.id()).generation());
        @SuppressWarnings("unchecked")
        String gen2 = JSON.writeValueAsString(facade.getArtifact(ARTIFACT.id()).generation());

        assertThat(gen1).isEqualTo(gen2);
    }

    @Test
    void cliFacadeRepeatedNotFoundCallsYieldIdenticalSerializedErrorAndGeneration() throws Exception {
        RetrievalCliFacade facade = new RetrievalCliFacade(new IndexedServiceWithNoArtifacts());

        String json1 = JSON.writeValueAsString(extractErrorAndGeneration(facade.get("java.class:X")));
        String json2 = JSON.writeValueAsString(extractErrorAndGeneration(facade.get("java.class:X")));

        assertThat(json1).isEqualTo(json2);
    }

    private static Map<String, Object> extractErrorAndGeneration(RetrievalEnvelope<?> envelope) {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("error", envelope.error());
        result.put("generation", envelope.generation());
        return result;
    }

    private static final class IndexedServiceWithNoArtifacts extends RetrievalService {
        @Override
        public RetrievalStatus status() {
            return new RetrievalStatus("gen-art-1", "gen-graph-1", "FRESH", List.of());
        }

        @Override
        public Optional<Artifact> getArtifact(String artifactId) {
            return Optional.empty();
        }
    }

    private static final class IndexedServiceWithArtifact extends RetrievalService {
        private final Artifact artifact;

        private IndexedServiceWithArtifact(Artifact artifact) {
            this.artifact = artifact;
        }

        @Override
        public RetrievalStatus status() {
            return new RetrievalStatus("gen-art-1", "gen-graph-1", "FRESH", List.of());
        }

        @Override
        public Optional<Artifact> getArtifact(String artifactId) {
            return artifact.id().equals(artifactId) ? Optional.of(artifact) : Optional.empty();
        }
    }
}
