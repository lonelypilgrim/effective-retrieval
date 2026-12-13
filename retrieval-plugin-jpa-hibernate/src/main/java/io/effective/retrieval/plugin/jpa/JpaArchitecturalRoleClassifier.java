package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

public class JpaArchitecturalRoleClassifier implements RoleClassifier {
    @Override
    public String id() {
        return "jpa-architectural-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of();
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact != null && ("jpa.entity".equals(artifact.kind()) || "db.table".equals(artifact.kind()))) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.DATA_STORE, "JPA persistence metadata");
        }
        Link link = context.link();
        if (link != null && "maps_to".equals(link.type())) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.DATA_STORE, "JPA entity-table mapping");
        }
        return RoleClassificationResult.noRole(id());
    }
}
