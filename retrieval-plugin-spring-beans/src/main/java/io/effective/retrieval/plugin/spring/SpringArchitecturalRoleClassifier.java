package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

public class SpringArchitecturalRoleClassifier implements RoleClassifier {
    @Override
    public String id() {
        return "spring-architectural-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of();
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact == null || !"spring.bean".equals(artifact.kind())) {
            return RoleClassificationResult.noRole(id());
        }
        Object annotationType = artifact.fields().get("annotationType");
        if (!(annotationType instanceof String annotation)) {
            return RoleClassificationResult.noRole(id());
        }
        return switch (annotation) {
            case SpringAnnotationNameResolver.CONTROLLER, SpringAnnotationNameResolver.REST_CONTROLLER ->
                    RoleClassificationResult.role(id(), ArchitecturalRole.CONTROLLER, "Spring controller stereotype");
            case SpringAnnotationNameResolver.SERVICE ->
                    RoleClassificationResult.role(id(), ArchitecturalRole.SERVICE, "Spring service stereotype");
            case SpringAnnotationNameResolver.REPOSITORY ->
                    RoleClassificationResult.role(id(), ArchitecturalRole.REPOSITORY, "Spring repository stereotype");
            default -> RoleClassificationResult.noRole(id());
        };
    }
}
