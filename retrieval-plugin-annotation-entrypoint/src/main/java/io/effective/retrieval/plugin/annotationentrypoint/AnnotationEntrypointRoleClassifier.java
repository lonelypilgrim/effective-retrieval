package io.effective.retrieval.plugin.annotationentrypoint;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 249 — {@code entrypoint.annotated} → {@code role.entry} (the annotated method IS the boundary).
 * Mirrors {@code SpringEndpointRoleClassifier}: although the extractor stamps the {@code architecturalRole}
 * field at mint time, the coordinator's role-assignment pass resets a kind with no classifier to
 * {@code role.unknown}, so the plugin MUST own a classifier to keep the role (and thereby light up in
 * {@code get_architecture}, FR-008/R2).
 */
public class AnnotationEntrypointRoleClassifier implements RoleClassifier {

    @Override
    public String id() {
        return "annotation-entrypoint-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of(ArchitecturalRole.ENTRY);
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact != null && AnnotationEntrypointArtifactExtractor.KIND.equals(artifact.kind())) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY,
                    "Profile-declared annotation entrypoint (HTTP/boundary entry)");
        }
        return RoleClassificationResult.noRole(id());
    }
}
