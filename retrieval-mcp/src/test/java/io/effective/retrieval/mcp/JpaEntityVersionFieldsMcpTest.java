package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.GetArtifactTool;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 122 T044 [US1] (RC-003): a {@code jpa.entity} exposes the three compact version fields
 * ({@code versionBand}/{@code versionConfidence}/{@code frameworkDecisionId}) through the SHARED
 * MCP service path ({@code get_artifact} via {@link McpRetrievalFacade} + {@link GetArtifactTool}).
 * No new tool.
 */
class JpaEntityVersionFieldsMcpTest {

    private static final Artifact ENTITY = jpaEntity();

    @Test
    @SuppressWarnings("unchecked")
    void getArtifactPayloadCarriesTheThreeVersionFields() {
        McpRetrievalFacade facade = new McpRetrievalFacade(new IndexedServiceWithArtifact(ENTITY));
        RetrievalEnvelope<Artifact> envelope = facade.getArtifact(ENTITY.id());

        Map<String, Object> payload = GetArtifactTool.toPayload(envelope);
        Map<String, Object> result = (Map<String, Object>) payload.get("result");
        Map<String, Object> fields = (Map<String, Object>) result.get("fields");

        assertThat(fields).containsEntry("versionBand", "jpa-jakarta");
        assertThat(fields).containsEntry("versionConfidence", "INFERRED");
        assertThat(fields).containsEntry("frameworkDecisionId",
                "jpa-hibernate:jakarta-persistence:persistence-api:file:src/main/java/com/acme/Patient.java");
    }

    private static Artifact jpaEntity() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("entityName", "Patient");
        fields.put("versionBand", "jpa-jakarta");
        fields.put("versionConfidence", "INFERRED");
        fields.put("frameworkDecisionId",
                "jpa-hibernate:jakarta-persistence:persistence-api:file:src/main/java/com/acme/Patient.java");
        return new Artifact("jpa.entity:com.acme.Patient", "jpa.entity", "root", "Patient",
                "com.acme.Patient", "JPA entity com.acme.Patient", "Patient com.acme.Patient",
                "src/main/java/com/acme/Patient.java", fields, "jpa-hibernate", "gen-art-1",
                List.of(new Evidence("jpa-hibernate", "src/main/java/com/acme/Patient.java", 5, 5,
                        "@Entity", "entity", Confidence.EXACT)));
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
