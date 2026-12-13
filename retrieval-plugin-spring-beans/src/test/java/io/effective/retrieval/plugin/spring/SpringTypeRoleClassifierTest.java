package io.effective.retrieval.plugin.spring;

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
 * Feature 116 — the Spring FOREIGN type classifier: assigns roles to {@code java.class} artifacts from
 * the Spring annotations the Java extractor recorded. Distinctive Spring names match by simple name;
 * ambiguous stereotype names require a Spring import; plain POJOs stay unclassified.
 */
class SpringTypeRoleClassifierTest {
    private final SpringTypeRoleClassifier classifier = new SpringTypeRoleClassifier();

    @Test
    void isAForeignClassifier() {
        assertThat(classifier.appliesToForeignArtifacts()).isTrue();
    }

    @Test
    void restControllerAndMappingsResolveToController() {
        assertThat(role(type("RestController", List.of(), List.of()))).isEqualTo(ArchitecturalRole.CONTROLLER);
        for (String mapping : List.of("RequestMapping", "GetMapping", "PostMapping",
                "PutMapping", "DeleteMapping", "PatchMapping")) {
            assertThat(role(type(mapping, List.of(), List.of()))).as(mapping)
                    .isEqualTo(ArchitecturalRole.CONTROLLER);
        }
    }

    @Test
    void stereotypesResolveByImport() {
        assertThat(role(type("Controller", List.of("org.springframework.stereotype.Controller"), List.of())))
                .isEqualTo(ArchitecturalRole.CONTROLLER);
        assertThat(role(type("Service", List.of("org.springframework.stereotype.Service"), List.of())))
                .isEqualTo(ArchitecturalRole.SERVICE);
        assertThat(role(type("Repository", List.of("org.springframework.stereotype.Repository"), List.of())))
                .isEqualTo(ArchitecturalRole.REPOSITORY);
    }

    @Test
    void stereotypeResolvesViaWildcardImport() {
        assertThat(role(type("Service", List.of(), List.of("org.springframework.stereotype"))))
                .isEqualTo(ArchitecturalRole.SERVICE);
    }

    @Test
    void ambiguousStereotypeWithoutSpringImportDoesNotMatch() {
        assertThat(role(type("Service", List.of(), List.of()))).isNull();
        assertThat(role(type("Controller", List.of(), List.of()))).isNull();
        assertThat(role(type("Repository", List.of(), List.of()))).isNull();
        // Wrong-package @Service is not a Spring stereotype.
        assertThat(role(type("Service", List.of("com.acme.annotations.Service"), List.of()))).isNull();
    }

    @Test
    void controllerOutranksServiceWithinThisClassifier() {
        // @RestController + @Service on one type → controller (precedence inside this classifier).
        Artifact type = type(List.of("RestController", "Service"),
                List.of("org.springframework.stereotype.Service"), List.of());
        assertThat(role(type)).isEqualTo(ArchitecturalRole.CONTROLLER);
    }

    @Test
    void doesNotClassifyNonTypeArtifacts() {
        Artifact bean = new Artifact("spring.bean:x", "spring.bean", "m", "x", "x", "s", "x", "src",
                Map.of("annotationType", "org.springframework.stereotype.Service"), "spring-beans", "gen-1",
                List.of(new Evidence("spring-beans", "src", 1, 2, "x", "f", Confidence.EXACT)));
        assertThat(classifier.classify(context(bean)).role()).isNull();
    }

    @Test
    void plainPojoStaysUnclassified() {
        assertThat(role(type(List.of(), List.of(), List.of()))).isNull();
        // Name-only @Service-less class with an unrelated import stays unclassified.
        assertThat(role(type(List.of("Override"), List.of("java.lang.Override"), List.of()))).isNull();
    }

    @Test
    void classifiesInterfaceEnumAndRecordKinds() {
        for (String kind : List.of("java.interface", "java.enum", "java.record")) {
            Artifact t = new Artifact(kind + ":com.acme.T", kind, "m", "T", "com.acme.T", "s", "x",
                    "src/T.java", Map.of("annotations", List.of("RestController"),
                            "imports", Map.of("normal", List.of(), "static", List.of(), "wildcard", List.of()),
                            "superclass", "", "interfaces", List.of()),
                    "java-source", "gen-1",
                    List.of(new Evidence("java-source", "src/T.java", 1, 2, "T", "f", Confidence.EXACT)));
            assertThat(classifier.classify(context(t)).role()).as(kind).isEqualTo(ArchitecturalRole.CONTROLLER);
        }
    }

    @Test
    void recordsASpringReasonAndIsIdempotent() {
        Artifact t = type("RestController", List.of(), List.of());
        assertThat(classifier.classify(context(t)).reason()).contains("Spring");
        assertThat(role(t)).isEqualTo(role(t)).isEqualTo(ArchitecturalRole.CONTROLLER);
    }

    private String role(Artifact artifact) {
        return classifier.classify(context(artifact)).role();
    }

    private RoleClassificationContext context(Artifact artifact) {
        return RoleClassificationContext.forArtifact(new ProjectProfile("default", Path.of("."), List.of(),
                List.of(), Map.of(), List.of(), Map.of(), "gen-1"), artifact, "gen-1");
    }

    private Artifact type(String annotation, List<String> normalImports, List<String> wildcardImports) {
        return type(List.of(annotation), normalImports, wildcardImports);
    }

    private Artifact type(List<String> annotations, List<String> normalImports, List<String> wildcardImports) {
        Map<String, Object> imports = Map.of("normal", normalImports, "static", List.of(),
                "wildcard", wildcardImports);
        return new Artifact("java.class:com.acme.T", "java.class", "m", "T", "com.acme.T", "s",
                "x", "src/T.java", Map.of("annotations", annotations, "imports", imports,
                        "superclass", "", "interfaces", List.of()),
                "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/T.java", 1, 2, "T", "f", Confidence.EXACT)));
    }
}
