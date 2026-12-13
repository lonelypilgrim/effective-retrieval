package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import io.effective.retrieval.core.api.plugin.sdk.TypeMetadataRoleResolver;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 116 — a FOREIGN classifier: it classifies Java TYPE artifacts ({@code java.class}/
 * {@code java.interface}/{@code java.enum}/{@code java.record}) produced by the {@code java-source}
 * plugin, by the SPRING framework annotations the Java extractor already recorded on them.
 *
 * <p>Every rule is a published Spring annotation FQN/simple-name — NO project/name heuristic:
 * <ul>
 *   <li>{@code @RestController} / Spring MVC mapping annotations ({@code @RequestMapping}/{@code @GetMapping}/
 *       {@code @PostMapping}/{@code @PutMapping}/{@code @DeleteMapping}/{@code @PatchMapping}) → controller</li>
 *   <li>{@code @Controller} → controller</li>
 *   <li>{@code @Service} → service</li>
 *   <li>{@code @Repository} → repository</li>
 * </ul>
 *
 * <p>Ambiguous simple names that collide with ordinary words ({@code Controller}/{@code Service}/
 * {@code Repository}) match ONLY when the type's {@code imports} resolve them to the Spring FQN (explicit
 * import or {@code org.springframework.*} wildcard). Distinctive Spring names ({@code RestController},
 * {@code GetMapping}, …) match by simple name. A plain POJO ({@code FooService} with no Spring import)
 * stays unclassified. Returns at most one role (controller &gt; repository &gt; service precedence within
 * this classifier); cross-plugin conflicts are resolved by core's role precedence.
 */
public class SpringTypeRoleClassifier implements RoleClassifier {

    private static final java.util.Set<String> TYPE_KINDS = java.util.Set.of(
            "java.class", "java.interface", "java.enum", "java.record");

    // Distinctive Spring annotation simple names → role (match without an import).
    private static final Map<String, String> DISTINCTIVE = Map.ofEntries(
            Map.entry("RestController", ArchitecturalRole.CONTROLLER),
            Map.entry("RequestMapping", ArchitecturalRole.CONTROLLER),
            Map.entry("GetMapping", ArchitecturalRole.CONTROLLER),
            Map.entry("PostMapping", ArchitecturalRole.CONTROLLER),
            Map.entry("PutMapping", ArchitecturalRole.CONTROLLER),
            Map.entry("DeleteMapping", ArchitecturalRole.CONTROLLER),
            Map.entry("PatchMapping", ArchitecturalRole.CONTROLLER));

    // Ambiguous Spring stereotype simple names → (Spring FQN, role); require an import to match.
    private static final Map<String, String[]> AMBIGUOUS = Map.ofEntries(
            Map.entry("Controller", new String[]{
                    "org.springframework.stereotype.Controller", ArchitecturalRole.CONTROLLER}),
            Map.entry("Service", new String[]{
                    "org.springframework.stereotype.Service", ArchitecturalRole.SERVICE}),
            Map.entry("Repository", new String[]{
                    "org.springframework.stereotype.Repository", ArchitecturalRole.REPOSITORY}));

    @Override
    public String id() {
        return "spring-type-role";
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
        List<String> annotations = TypeMetadataRoleResolver.stringList(fields.get("annotations"));
        List<String> normalImports = TypeMetadataRoleResolver.importList(fields.get("imports"), "normal");
        List<String> wildcardImports = TypeMetadataRoleResolver.importList(fields.get("imports"), "wildcard");

        String best = null;
        for (String annotation : annotations) {
            String role = role(TypeMetadataRoleResolver.simpleName(annotation), normalImports, wildcardImports);
            if (role != null && (best == null
                    || ArchitecturalRole.precedence(role) < ArchitecturalRole.precedence(best))) {
                best = role;
            }
        }
        if (best == null) {
            return RoleClassificationResult.noRole(id());
        }
        return RoleClassificationResult.role(id(), best, "Spring framework annotation");
    }

    private static String role(String simpleName, List<String> normalImports, List<String> wildcardImports) {
        String distinctive = DISTINCTIVE.get(simpleName);
        if (distinctive != null) {
            return distinctive;
        }
        String[] ambiguous = AMBIGUOUS.get(simpleName);
        if (ambiguous == null) {
            return null;
        }
        return TypeMetadataRoleResolver.resolvesToFramework(simpleName, ambiguous[0], normalImports,
                wildcardImports) ? ambiguous[1] : null;
    }

    static List<String> distinctiveNames() {
        return new ArrayList<>(DISTINCTIVE.keySet());
    }
}
