package io.effective.retrieval.plugin.java;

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
 * Feature 116 — classifies {@code java-source}-produced artifacts.
 *
 * <p>Explicit web kinds keep their role ({@code struts.action} → entry,
 * {@code template.view} → view). For its OWN TYPE artifacts ({@code java.class}/{@code java.interface}/
 * {@code java.enum}/{@code java.record}) it recognizes the PLATFORM web-entrypoint contracts the Java/
 * Jakarta EE runtime defines — the Servlet API ({@code javax.servlet.*}/{@code jakarta.servlet.*} base
 * types {@code HttpServlet}/{@code GenericServlet}/{@code Servlet}/{@code Filter}/{@code *Listener}, and
 * the {@code @WebServlet}/{@code @WebFilter}/{@code @WebListener} annotations) and JAX-RS
 * ({@code javax.ws.rs.Path}/{@code jakarta.ws.rs.Path}) — as {@code role.entry}. These are platform
 * specifications, not third-party frameworks. THIRD-PARTY framework roles (Spring MVC/stereotypes,
 * Spring Security) are contributed by the framework plugins via foreign classifiers, NEVER here. Member
 * artifacts ({@code java.method}/{@code java.field}/…) are never type-role classified. No type NAME is
 * ever inspected.
 */
public class JavaArchitecturalRoleClassifier implements RoleClassifier {

    private static final Set<String> TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record");

    // Distinctive web-entrypoint annotation simple names → entry (Servlet 3.0 @WebX).
    private static final Set<String> WEB_ANNOTATIONS = Set.of("WebServlet", "WebFilter", "WebListener");

    // Servlet API base-type simple names (javax.servlet.* / jakarta.servlet.*) → entry.
    private static final Set<String> SERVLET_BASE_TYPES = Set.of(
            "HttpServlet", "GenericServlet", "Servlet", "Filter",
            "ServletContextListener", "HttpSessionListener", "ServletRequestListener");

    // Ambiguous JAX-RS annotation: @Path collides with java.nio.file.Path → require a ws.rs import.
    private static final String JAXRS_PATH_FRAGMENT = "ws.rs.Path";

    @Override
    public String id() {
        return "java-architectural-role";
    }

    @Override
    public List<String> supportedRoles() {
        return List.of();
    }

    @Override
    public RoleClassificationResult classify(RoleClassificationContext context) {
        Artifact artifact = context.artifact();
        if (artifact == null) {
            return RoleClassificationResult.noRole(id());
        }
        switch (artifact.kind()) {
            case "struts.action":
                return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY, "explicit web entry artifact");
            case "template.view":
                return RoleClassificationResult.role(id(), ArchitecturalRole.VIEW, "explicit template view artifact");
            default:
                break;
        }
        if (TYPE_KINDS.contains(artifact.kind())) {
            return classifyType(artifact);
        }
        return RoleClassificationResult.noRole(id());
    }

    private RoleClassificationResult classifyType(Artifact artifact) {
        Map<String, Object> fields = artifact.fields();
        List<String> annotations = TypeMetadataRoleResolver.stringList(fields.get(JavaArtifactFields.ANNOTATIONS));
        List<String> normalImports = TypeMetadataRoleResolver.importList(fields.get(JavaArtifactFields.IMPORTS),
                "normal");
        List<String> wildcardImports = TypeMetadataRoleResolver.importList(fields.get(JavaArtifactFields.IMPORTS),
                "wildcard");

        for (String annotation : annotations) {
            String simple = TypeMetadataRoleResolver.simpleName(annotation);
            if (WEB_ANNOTATIONS.contains(simple)) {
                return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY,
                        "Servlet web annotation @" + simple);
            }
            if ("Path".equals(simple) && TypeMetadataRoleResolver.resolvesToFramework(
                    simple, JAXRS_PATH_FRAGMENT, normalImports, wildcardImports)) {
                return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY, "JAX-RS @Path resource");
            }
        }

        String superclass = fields.get(JavaArtifactFields.SUPERCLASS) instanceof String s ? s : "";
        if (SERVLET_BASE_TYPES.contains(TypeMetadataRoleResolver.simpleName(superclass))) {
            return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY,
                    "Servlet API base type " + TypeMetadataRoleResolver.simpleName(superclass));
        }
        for (String iface : TypeMetadataRoleResolver.stringList(fields.get(JavaArtifactFields.INTERFACES))) {
            if (SERVLET_BASE_TYPES.contains(TypeMetadataRoleResolver.simpleName(iface))) {
                return RoleClassificationResult.role(id(), ArchitecturalRole.ENTRY,
                        "Servlet API base type " + TypeMetadataRoleResolver.simpleName(iface));
            }
        }
        return RoleClassificationResult.noRole(id());
    }
}
