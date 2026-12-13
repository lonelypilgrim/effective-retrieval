package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 150 — assigns {@code role.entry} to {@code struts.action} artifacts (the HTTP action is the
 * Struts request entry point), so Struts actions surface in {@code get_architecture}'s entrypoints section
 * alongside the web.xml/Spring entrypoints (FR-013/SC-009).
 *
 * <p>Pre-150 the only {@code struts.action → role.entry} arm lived in the java-source classifier, which only
 * runs on java-source-produced records — so a struts-xml-produced {@code struts.action} actually received
 * {@code role.unknown} on a real index. This classifier, owned by the producing plugin, closes that gap (the
 * java-source arm is retained but redundant for real actions).
 */
public class StrutsActionRoleClassifier implements RoleClassifier {

    @Override
    public String id() {
        return "struts-action-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of(ArchitecturalRole.ENTRY);
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact != null && StrutsXmlRetrievalPlugin.ACTION_KIND.equals(artifact.kind())) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY, "Struts action (HTTP entry)");
        }
        return RoleClassificationResult.noRole(id());
    }
}
