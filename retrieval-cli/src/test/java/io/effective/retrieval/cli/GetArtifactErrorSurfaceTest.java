package io.effective.retrieval.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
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
 * Feature 129 T007: dual-surface test verifying that BOTH the MCP {@code get_artifact} path
 * (via {@link McpRetrievalFacade}) and the CLI {@code get} path (via {@link RetrievalCliFacade})
 * emit identical, correct error contracts.
 *
 * <p>Uses REAL facades backed by controlled {@link RetrievalService} subclasses — not stubs
 * that bypass the shared helper. Asserts exact error codes, exact retryable booleans,
 * non-empty hints, and the REAL generation freshness (not "FAILED").</p>
 */
class GetArtifactErrorSurfaceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Artifact INDEXED_ARTIFACT = new Artifact(
            "java.class:com.example.OrderService", "java.class", "orders",
            "OrderService", "com.example.OrderService", "summary", "text",
            "src/OrderService.java:L1-L5",
            Map.of(), "test-plugin", "gen-art-fixture",
            List.of(new Evidence("test-plugin", "src/OrderService.java", 1, 5, "class", "fixture", Confidence.EXACT)));

    // ---- not-indexed surface (both facades, no indexing job running) ----

    @Test
    void mcpFacadeNotIndexedReturnsNotIndexedErrorWithRealFreshness() {
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());
        @SuppressWarnings("unchecked")
        RetrievalEnvelope<Artifact> envelope = facade.getArtifact("java.class:X");

        assertThat(envelope.error()).isNotNull();
        assertThat(envelope.error().code()).isEqualTo("generation.not_indexed");
        assertThat(envelope.error().retryable()).isFalse();
        assertThat(envelope.error().hint()).isNotEmpty();
        assertThat(envelope.result()).isNull();
        // Real freshness from the service — NOT "FAILED"
        assertThat(envelope.generation().freshness()).isEqualTo("NOT_INDEXED");
        assertThat(envelope.generation().artifactGenerationId()).isNull();
    }

    @Test
    void cliFacadeNotIndexedReturnsNotIndexedErrorWithRealFreshness() {
        RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService());
        RetrievalEnvelope<Artifact> envelope = facade.get("java.class:X");

        assertThat(envelope.error()).isNotNull();
        assertThat(envelope.error().code()).isEqualTo("generation.not_indexed");
        assertThat(envelope.error().retryable()).isFalse();
        assertThat(envelope.error().hint()).isNotEmpty();
        assertThat(envelope.result()).isNull();
        // Real freshness — NOT "FAILED"
        assertThat(envelope.generation().freshness()).isEqualTo("NOT_INDEXED");
    }

    // ---- not-found surface (generation present, artifact absent) ----

    @Test
    void mcpFacadeNotFoundReturnsArtifactNotFoundError() {
        // Service has a generation but no artifact matching the requested ID
        McpRetrievalFacade facade = new McpRetrievalFacade(new IndexedServiceWithNoArtifacts());
        @SuppressWarnings("unchecked")
        RetrievalEnvelope<Artifact> envelope = facade.getArtifact("java.class:Unknown");

        assertThat(envelope.error()).isNotNull();
        assertThat(envelope.error().code()).isEqualTo("artifact.not_found");
        assertThat(envelope.error().retryable()).isFalse();
        assertThat(envelope.error().hint()).isNotEmpty();
        assertThat(envelope.result()).isNull();
        // REAL freshness from the service — NOT "FAILED"
        assertThat(envelope.generation().freshness()).isEqualTo("FRESH");
        assertThat(envelope.generation().artifactGenerationId()).isEqualTo("gen-art-1");
    }

    @Test
    void cliFacadeNotFoundReturnsArtifactNotFoundError() {
        RetrievalCliFacade facade = new RetrievalCliFacade(new IndexedServiceWithNoArtifacts());
        RetrievalEnvelope<Artifact> envelope = facade.get("java.class:Unknown");

        assertThat(envelope.error()).isNotNull();
        assertThat(envelope.error().code()).isEqualTo("artifact.not_found");
        assertThat(envelope.error().retryable()).isFalse();
        assertThat(envelope.error().hint()).isNotEmpty();
        assertThat(envelope.result()).isNull();
        // REAL freshness
        assertThat(envelope.generation().freshness()).isEqualTo("FRESH");
        assertThat(envelope.generation().artifactGenerationId()).isEqualTo("gen-art-1");
    }

    // ---- success surface ----

    @Test
    void mcpFacadeKnownArtifactReturnsNullError() {
        McpRetrievalFacade facade = new McpRetrievalFacade(new IndexedServiceWithArtifact(INDEXED_ARTIFACT));
        @SuppressWarnings("unchecked")
        RetrievalEnvelope<Artifact> envelope = facade.getArtifact(INDEXED_ARTIFACT.id());

        assertThat(envelope.error()).isNull();
        assertThat(envelope.result()).isEqualTo(INDEXED_ARTIFACT);
        assertThat(envelope.generation().freshness()).isEqualTo("FRESH");
    }

    @Test
    void cliFacadeKnownArtifactReturnsNullError() {
        RetrievalCliFacade facade = new RetrievalCliFacade(new IndexedServiceWithArtifact(INDEXED_ARTIFACT));
        RetrievalEnvelope<Artifact> envelope = facade.get(INDEXED_ARTIFACT.id());

        assertThat(envelope.error()).isNull();
        assertThat(envelope.result()).isEqualTo(INDEXED_ARTIFACT);
        assertThat(envelope.generation().freshness()).isEqualTo("FRESH");
    }

    // ---- blank id on both surfaces ----

    @Test
    void mcpFacadeBlankIdReturnsInvalidParameterError() {
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());
        @SuppressWarnings("unchecked")
        RetrievalEnvelope<Artifact> envelope = facade.getArtifact("");

        assertThat(envelope.error().code()).isEqualTo("request.invalid_parameter");
        assertThat(envelope.error().retryable()).isFalse();
        assertThat(envelope.result()).isNull();
    }

    @Test
    void cliFacadeBlankIdReturnsInvalidParameterError() {
        RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService());
        RetrievalEnvelope<Artifact> envelope = facade.get("");

        assertThat(envelope.error().code()).isEqualTo("request.invalid_parameter");
        assertThat(envelope.error().retryable()).isFalse();
        assertThat(envelope.result()).isNull();
    }

    // ---- surface contract parity: same error code + retryable + hint on both surfaces ----

    @Test
    void mcpAndCliEmitIdenticalErrorCodeAndRetryableForNotFound() {
        IndexedServiceWithNoArtifacts service = new IndexedServiceWithNoArtifacts();
        McpRetrievalFacade mcpFacade = new McpRetrievalFacade(service);
        RetrievalCliFacade cliFacade = new RetrievalCliFacade(service);

        @SuppressWarnings("unchecked")
        RetrievalEnvelope<Artifact> mcpEnvelope = mcpFacade.getArtifact("java.class:Missing");
        RetrievalEnvelope<Artifact> cliEnvelope = cliFacade.get("java.class:Missing");

        assertThat(mcpEnvelope.error().code()).isEqualTo(cliEnvelope.error().code());
        assertThat(mcpEnvelope.error().retryable()).isEqualTo(cliEnvelope.error().retryable());
        assertThat(mcpEnvelope.error().hint()).isEqualTo(cliEnvelope.error().hint());
        assertThat(mcpEnvelope.generation().freshness()).isEqualTo(cliEnvelope.generation().freshness());
    }

    @Test
    void mcpAndCliEmitIdenticalErrorCodeAndRetryableForNotIndexed() {
        RetrievalService service = new RetrievalService();
        McpRetrievalFacade mcpFacade = new McpRetrievalFacade(service);
        RetrievalCliFacade cliFacade = new RetrievalCliFacade(service);

        @SuppressWarnings("unchecked")
        RetrievalEnvelope<Artifact> mcpEnvelope = mcpFacade.getArtifact("java.class:X");
        RetrievalEnvelope<Artifact> cliEnvelope = cliFacade.get("java.class:X");

        assertThat(mcpEnvelope.error().code()).isEqualTo(cliEnvelope.error().code());
        assertThat(mcpEnvelope.error().retryable()).isEqualTo(cliEnvelope.error().retryable());
        assertThat(mcpEnvelope.error().hint()).isEqualTo(cliEnvelope.error().hint());
        assertThat(mcpEnvelope.generation().freshness()).isEqualTo(cliEnvelope.generation().freshness());
    }

    // ---- JSON serialization surfaces the error block ----

    @Test
    void notFoundSerializesErrorBlock() throws JsonProcessingException {
        McpRetrievalFacade facade = new McpRetrievalFacade(new IndexedServiceWithNoArtifacts());
        @SuppressWarnings("unchecked")
        RetrievalEnvelope<Artifact> envelope = facade.getArtifact("java.class:Missing");
        String json = JSON.writeValueAsString(envelope);

        assertThat(json).contains("\"code\":\"artifact.not_found\"");
        assertThat(json).contains("\"retryable\":false");
        // 129 review: assert the hint VALUE (a bare "\"hint\":" would pass for "hint":null).
        assertThat(json).contains("\"hint\":\"Run search_artifacts");
        assertThat(json).doesNotContain("\"hint\":null");
        assertThat(json).doesNotContain("\"FAILED\"");
    }

    // ---- service fixtures ----

    /** A {@link RetrievalService} that claims to have an index (generation) but no artifacts. */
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

    /** A {@link RetrievalService} that has a generation and returns one specific artifact. */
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
