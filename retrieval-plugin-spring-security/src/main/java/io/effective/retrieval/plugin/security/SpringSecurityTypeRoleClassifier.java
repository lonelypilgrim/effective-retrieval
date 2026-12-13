package io.effective.retrieval.plugin.security;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import io.effective.retrieval.core.api.plugin.sdk.TypeMetadataRoleResolver;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 116 — a FOREIGN classifier: it assigns {@code role.security} to Java TYPE artifacts
 * ({@code java.class}/{@code java.interface}/…) produced by {@code java-source} that match a SPRING
 * SECURITY framework pattern — a distinctive Spring Security annotation ({@code @PreAuthorize},
 * {@code @Secured}, {@code @RolesAllowed}, {@code @PostAuthorize}) or a Spring Security framework base
 * type ({@code AuthenticationProvider}, {@code UserDetailsService}, {@code AuthenticationEntryPoint},
 * {@code AccessDecisionManager}, security filter base types). Every rule is a published Spring Security
 * type/annotation — NO project/name heuristic; a plain POJO stays unclassified.
 */
public class SpringSecurityTypeRoleClassifier implements RoleClassifier {

    private static final Set<String> TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record");

    // Distinctive Spring Security (and JSR-250 security) annotation simple names → security.
    private static final Set<String> SECURITY_ANNOTATIONS = Set.of(
            "PreAuthorize", "PostAuthorize", "Secured", "RolesAllowed");

    // Spring Security framework base-type simple names → security.
    private static final Set<String> SECURITY_BASE_TYPES = Set.of(
            "AuthenticationProvider", "UserDetailsService", "AuthenticationEntryPoint",
            "AccessDecisionManager", "OncePerRequestFilter", "GenericFilterBean",
            "AbstractAuthenticationProcessingFilter");

    @Override
    public String id() {
        return "spring-security-type-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of();
    }

    @Override
    public boolean appliesToForeignArtifacts() {
        return true;
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact == null || !TYPE_KINDS.contains(artifact.kind())) {
            return RoleClassificationResult.noRole(id());
        }
        Map<String, Object> fields = artifact.fields();
        for (String annotation : TypeMetadataRoleResolver.stringList(fields.get("annotations"))) {
            if (SECURITY_ANNOTATIONS.contains(TypeMetadataRoleResolver.simpleName(annotation))) {
                return RoleClassificationResult.role(id(), ArchitecturalRole.SECURITY,
                        "Spring Security annotation @" + TypeMetadataRoleResolver.simpleName(annotation));
            }
        }
        String superclass = fields.get("superclass") instanceof String s ? s : "";
        if (SECURITY_BASE_TYPES.contains(TypeMetadataRoleResolver.simpleName(superclass))) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.SECURITY,
                    "Spring Security base type " + TypeMetadataRoleResolver.simpleName(superclass));
        }
        for (String iface : TypeMetadataRoleResolver.stringList(fields.get("interfaces"))) {
            if (SECURITY_BASE_TYPES.contains(TypeMetadataRoleResolver.simpleName(iface))) {
                return RoleClassificationResult.role(id(), ArchitecturalRole.SECURITY,
                        "Spring Security base type " + TypeMetadataRoleResolver.simpleName(iface));
            }
        }
        return RoleClassificationResult.noRole(id());
    }
}
