package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoleAssignmentIdempotencyTest {
    @Test
    void repeatedAssignmentProducesEquivalentRoleFieldsAndDiagnosticCodes() {
        RoleAssignmentService service = new RoleAssignmentService();
        var plugin = RoleAssignmentServiceTest.plugin("java-source",
                RoleAssignmentServiceTest.classifier("java-entry", List.of(),
                        context -> RoleClassificationResult.role("java-entry", ArchitecturalRole.ENTRY)));
        var artifact = RoleAssignmentServiceTest.artifact("java.class:Main", "java.class", "java-source");

        RoleAssignmentService.Result first = service.assign(RoleAssignmentServiceTest.profile(), "gen-1",
                List.of(plugin), List.of(artifact), List.of());
        RoleAssignmentService.Result second = service.assign(RoleAssignmentServiceTest.profile(), "gen-1",
                List.of(plugin), first.artifacts(), first.links());

        assertThat(second.artifacts().getFirst().fields()).isEqualTo(first.artifacts().getFirst().fields());
        assertThat(second.diagnostics()).extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .isEqualTo(first.diagnostics().stream().map(io.effective.retrieval.core.api.model.Diagnostic::code)
                        .toList());
    }
}
