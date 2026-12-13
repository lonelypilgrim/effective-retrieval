package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 154 (FR-009) — anchors {@code role.repository} (existing {@link ArchitecturalRole#REPOSITORY}) on
 * {@code springdata.repository} artifacts ONLY, so repositories surface in {@code get_architecture}. The role
 * is assigned even when the entity is unresolved (the repository is still a repository).
 */
public class SpringDataRoleClassifier implements RoleClassifier {

    @Override
    public String id() {
        return "spring-data-jpa-architectural-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of(ArchitecturalRole.REPOSITORY);
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact != null && "springdata.repository".equals(artifact.kind())) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.REPOSITORY, "Spring Data repository");
        }
        return RoleClassificationResult.noRole(id());
    }
}
