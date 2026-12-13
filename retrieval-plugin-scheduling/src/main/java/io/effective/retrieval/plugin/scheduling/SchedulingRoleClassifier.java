package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 158 (FR-012) — anchors {@code role.entry} on the two scheduling kinds
 * ({@code scheduling.scheduled_method}, {@code scheduling.quartz_job}) so they surface in the role-fed
 * {@code get_architecture} entrypoints anchor list. Defensive: the extractor already sets the
 * {@code architecturalRole} field; this classifier mirrors {@code SpringEndpointRoleClassifier} and keeps
 * any other kind untouched.
 */
public class SchedulingRoleClassifier implements RoleClassifier {

    @Override
    public String id() {
        return "scheduling-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of(ArchitecturalRole.ENTRY);
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact != null
                && (ScheduledMethodArtifactExtractor.KIND_SCHEDULED_METHOD.equals(artifact.kind())
                || ScheduledMethodArtifactExtractor.KIND_QUARTZ_JOB.equals(artifact.kind()))) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY, "Scheduled-job entrypoint");
        }
        return RoleClassificationResult.noRole(id());
    }
}
