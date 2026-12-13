package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoleAssignmentPreservationTest {
    @Test
    void preservesArtifactIdentityEvidenceAndPluginSpecificFields() {
        Artifact original = RoleAssignmentServiceTest.artifact("java.class:com.example.OrderService", "java.class",
                "java-source");

        Artifact enriched = new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(), "gen-1",
                List.of(RoleAssignmentServiceTest.plugin("java-source",
                        RoleAssignmentServiceTest.classifier("java-entry", List.of(),
                                context -> RoleClassificationResult.role("java-entry", ArchitecturalRole.ENTRY)))),
                List.of(original), List.of()).artifacts().getFirst();

        assertThat(enriched.id()).isEqualTo(original.id());
        assertThat(enriched.kind()).isEqualTo(original.kind());
        assertThat(enriched.name()).isEqualTo(original.name());
        assertThat(enriched.qualifiedName()).isEqualTo(original.qualifiedName());
        assertThat(enriched.sourceLocation()).isEqualTo(original.sourceLocation());
        assertThat(enriched.producer()).isEqualTo(original.producer());
        assertThat(enriched.generationId()).isEqualTo(original.generationId());
        assertThat(enriched.evidence()).isEqualTo(original.evidence());
        assertThat(enriched.fields()).containsEntry("role", "legacy-plugin-role");
    }
}
