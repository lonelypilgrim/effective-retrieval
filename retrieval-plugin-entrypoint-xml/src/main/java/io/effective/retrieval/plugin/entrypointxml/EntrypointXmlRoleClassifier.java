package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 261 — {@code entrypoint.profile} → {@code role.entry} (the XML-config route IS the boundary).
 * Mirrors {@code AnnotationEntrypointRoleClassifier}: although the extractor stamps the
 * {@code architecturalRole} field at mint time, the coordinator's role-assignment pass resets a kind with no
 * classifier to {@code role.unknown}, so the plugin MUST own a classifier to keep the role (and thereby light
 * up in {@code get_architecture}, US1 scenario 2).
 */
public class EntrypointXmlRoleClassifier implements RoleClassifier {

    @Override
    public String id() {
        return "entrypoint-xml-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of(ArchitecturalRole.ENTRY);
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        // Feature 261/262: entrypoint.profile (direct route) + entrypoint.profile.service (service def) +
        // entrypoint.profile.service_route (service-routed request-map) are ALL role.entry boundaries.
        if (artifact != null && (EntrypointXmlArtifactExtractor.KIND.equals(artifact.kind())
                || EntrypointXmlArtifactExtractor.SERVICE_KIND.equals(artifact.kind())
                || EntrypointXmlArtifactExtractor.SERVICE_ROUTE_KIND.equals(artifact.kind()))) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY,
                    "Profile-declared XML-config entrypoint (HTTP/boundary entry)");
        }
        return RoleClassificationResult.noRole(id());
    }
}
