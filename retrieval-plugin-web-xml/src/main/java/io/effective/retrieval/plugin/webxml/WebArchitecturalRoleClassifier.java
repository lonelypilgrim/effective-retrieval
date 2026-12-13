package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 150 (FR-008, gate-2 C-1) — assigns {@code role.entry} to {@code web.mapping} ONLY (the URL
 * surface). {@code web.servlet}/{@code web.filter} do NOT carry {@code role.entry} — their resolved
 * {@code java.class} targets already become entrypoints via the java-source classifier
 * (servlet-base-type / {@code @WebServlet}/{@code @WebFilter}); anchoring the web artifacts too would
 * double-surface the same HTTP entry. {@code web.listener} is a lifecycle hook — no role.
 */
public class WebArchitecturalRoleClassifier implements RoleClassifier {

    @Override
    public String id() {
        return "web-architectural-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of(ArchitecturalRole.ENTRY);
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact != null && WebXmlArtifactExtractor.KIND_MAPPING.equals(artifact.kind())) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY, "web.xml URL mapping (HTTP entry)");
        }
        return RoleClassificationResult.noRole(id());
    }
}
