package io.effective.retrieval.plugin.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 116 — the Spring Security FOREIGN type classifier: assigns {@code role.security} to
 * {@code java.class} artifacts matching a Spring Security annotation or framework base type. Plain
 * POJOs stay unclassified; no NAME heuristic.
 */
class SpringSecurityTypeRoleClassifierTest {
    private final SpringSecurityTypeRoleClassifier classifier = new SpringSecurityTypeRoleClassifier();

    @Test
    void isAForeignClassifier() {
        assertThat(classifier.appliesToForeignArtifacts()).isTrue();
    }

    @Test
    void securityAnnotationsResolveToSecurity() {
        for (String ann : List.of("PreAuthorize", "PostAuthorize", "Secured", "RolesAllowed")) {
            assertThat(role(type(List.of(ann), "", List.of()))).as(ann).isEqualTo(ArchitecturalRole.SECURITY);
        }
    }

    @Test
    void securityBaseTypesResolveToSecurity() {
        assertThat(role(type(List.of(), "", List.of("AuthenticationProvider"))))
                .isEqualTo(ArchitecturalRole.SECURITY);
        assertThat(role(type(List.of(), "", List.of("UserDetailsService"))))
                .isEqualTo(ArchitecturalRole.SECURITY);
        assertThat(role(type(List.of(), "OncePerRequestFilter", List.of())))
                .isEqualTo(ArchitecturalRole.SECURITY);
        assertThat(role(type(List.of(), "GenericFilterBean", List.of())))
                .isEqualTo(ArchitecturalRole.SECURITY);
    }

    @Test
    void plainPojoStaysUnclassified() {
        assertThat(role(type(List.of(), "", List.of()))).isNull();
        assertThat(role(type(List.of("Override"), "AbstractBase", List.of("Serializable")))).isNull();
    }

    @Test
    void doesNotClassifyNonTypeArtifacts() {
        Artifact rule = new Artifact("security.rule:x", "security.rule", "root", "x", "x", "s", "x", "src",
                Map.of(), "spring-security", "gen-1",
                List.of(new Evidence("spring-security", "src", 1, 2, "x", "f", Confidence.EXACT)));
        assertThat(classifier.classify(context(rule)).role()).isNull();
    }

    @Test
    void classifiesInterfaceKindAndIsIdempotent() {
        Artifact iface = new Artifact("java.interface:com.acme.UserService", "java.interface", "m",
                "UserService", "com.acme.UserService", "s", "x", "src/U.java",
                Map.of("annotations", List.of(),
                        "imports", Map.of("normal", List.of(), "static", List.of(), "wildcard", List.of()),
                        "superclass", "", "interfaces", List.of("UserDetailsService")),
                "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/U.java", 1, 2, "U", "f", Confidence.EXACT)));
        assertThat(role(iface)).isEqualTo(role(iface)).isEqualTo(ArchitecturalRole.SECURITY);
    }

    @Test
    void recordsASecurityReason() {
        assertThat(classifier.classify(context(type(List.of("PreAuthorize"), "", List.of()))).reason())
                .contains("Security");
    }

    private String role(Artifact artifact) {
        return classifier.classify(context(artifact)).role();
    }

    private RoleClassificationContext context(Artifact artifact) {
        return RoleClassificationContext.forArtifact(new ProjectProfile("default", Path.of("."), List.of(),
                List.of(), Map.of(), List.of(), Map.of(), "gen-1"), artifact, "gen-1");
    }

    private Artifact type(List<String> annotations, String superclass, List<String> interfaces) {
        return new Artifact("java.class:com.acme.T", "java.class", "m", "T", "com.acme.T", "s",
                "x", "src/T.java", Map.of("annotations", annotations,
                        "imports", Map.of("normal", List.of(), "static", List.of(), "wildcard", List.of()),
                        "superclass", superclass, "interfaces", interfaces),
                "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/T.java", 1, 2, "T", "f", Confidence.EXACT)));
    }
}
