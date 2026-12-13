package io.effective.retrieval.plugin.jaxrs;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 350 — {@code jaxrs.endpoint} → {@code role.entry}.
 *
 * <p>The extractor already stamps the {@code architecturalRole} field at mint time, but that is NOT
 * sufficient: the coordinator's role-assignment pass resets a kind with no classifier to
 * {@code role.unknown}, so without this class the endpoints would silently vanish from
 * {@code get_architecture}'s entrypoint anchors while every field still looked correct. Feature 249
 * recorded the same trap for {@code entrypoint.annotated}.
 *
 * <p>{@code jaxrs.application} is deliberately given NO role. It is a deployment prefix, not a
 * handler; listing it as an entry anchor would put a node with no handler chain into the section
 * agents read as "things you can trace from".
 */
public class JaxrsRoleClassifier implements RoleClassifier {

    @Override
    public String id() {
        return "jaxrs-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of(ArchitecturalRole.ENTRY);
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact != null && JaxrsEndpointArtifactExtractor.KIND.equals(artifact.kind())) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY,
                    "JAX-RS resource method (HTTP boundary entry)");
        }
        return RoleClassificationResult.noRole(id());
    }
}
