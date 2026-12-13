package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 150 (FR-010, Q1) — {@code spring.endpoint} → {@code role.entry} (the endpoint IS the HTTP
 * boundary). The controller CLASS keeps {@code role.controller} via {@link SpringTypeRoleClassifier} /
 * {@link SpringArchitecturalRoleClassifier}; this classifier only roles the endpoint artifact.
 */
public class SpringEndpointRoleClassifier implements RoleClassifier {

    @Override
    public String id() {
        return "spring-endpoint-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of(ArchitecturalRole.ENTRY);
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact != null && SpringEndpointArtifactExtractor.KIND.equals(artifact.kind())) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY, "Spring MVC endpoint (HTTP entry)");
        }
        return RoleClassificationResult.noRole(id());
    }
}
