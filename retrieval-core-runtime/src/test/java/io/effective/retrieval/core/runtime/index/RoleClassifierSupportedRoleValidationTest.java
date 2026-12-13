package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class RoleClassifierSupportedRoleValidationTest {
    @Test
    void acceptsDeclaredCustomRoleLabels() {
        RoleAssignmentService.Result result = new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(),
                "gen-1",
                List.of(RoleAssignmentServiceTest.plugin("custom-plugin",
                        RoleAssignmentServiceTest.classifier("custom", List.of("role.workflow"),
                                context -> RoleClassificationResult.role("custom", "role.workflow")))),
                List.of(RoleAssignmentServiceTest.artifact("custom.node:workflow", "custom.node", "custom-plugin")),
                List.of());

        assertThat(result.artifacts().getFirst().fields()).containsEntry(ArchitecturalRole.FIELD, "role.workflow");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void rejectsUndeclaredValidRoleLabels() {
        RoleAssignmentService.Result result = new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(),
                "gen-1",
                List.of(RoleAssignmentServiceTest.plugin("custom-plugin",
                        RoleAssignmentServiceTest.classifier("custom", List.of(),
                                context -> RoleClassificationResult.role("custom", "role.workflow")))),
                List.of(RoleAssignmentServiceTest.artifact("custom.node:workflow", "custom.node", "custom-plugin")),
                List.of());

        assertThat(result.artifacts().getFirst().fields()).containsEntry(ArchitecturalRole.FIELD,
                ArchitecturalRole.UNKNOWN);
        assertThat(result.diagnostics()).extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .containsExactly(RoleClassificationDiagnosticCodes.INVALID);
    }

    @Test
    void rejectsInvalidSupportedRoleDeclarationsBeforeAcceptingOutput() {
        RoleAssignmentService.Result result = new RoleAssignmentService().assign(RoleAssignmentServiceTest.profile(),
                "gen-1",
                List.of(RoleAssignmentServiceTest.plugin("custom-plugin",
                        RoleAssignmentServiceTest.classifier("custom", List.of("custom.workflow"),
                                context -> RoleClassificationResult.role("custom", "custom.workflow")))),
                List.of(RoleAssignmentServiceTest.artifact("custom.node:workflow", "custom.node", "custom-plugin")),
                List.of());

        assertThat(result.artifacts().getFirst().fields()).containsEntry(ArchitecturalRole.FIELD,
                ArchitecturalRole.UNKNOWN);
        assertThat(result.diagnostics()).extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .containsExactly(RoleClassificationDiagnosticCodes.INVALID);
    }
}
