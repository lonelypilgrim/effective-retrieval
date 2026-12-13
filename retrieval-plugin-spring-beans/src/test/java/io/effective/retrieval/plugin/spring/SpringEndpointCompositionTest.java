package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 — additional {@code spring.endpoint} composition cases: a no-value shortcut mapping (root
 * path), multiple handler methods per controller (one artifact each), a class-level-only mapping, and
 * determinism of endpoint ids across two extractions.
 */
class SpringEndpointCompositionTest {

    private List<Artifact> extract(Path projectRoot) {
        return new SpringEndpointArtifactExtractor().extract(projectRoot, null, p -> true);
    }

    private static void write(Path projectRoot, String relativeJavaPath, String source) throws IOException {
        Path file = projectRoot.resolve("src/main/java").resolve(relativeJavaPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
    }

    @Test
    void shortcutMappingWithNoValueComposesToClassLevelPathOnly(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/RootController.java",
                "package com.acme;\nimport org.springframework.web.bind.annotation.*;\n"
                        + "@RestController\n@RequestMapping(\"/root\")\n"
                        + "public class RootController {\n"
                        + "  @GetMapping\n  public String index() { return \"x\"; }\n}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.get(0).fields()).containsEntry("urlPatterns", List.of("/root"))
                .containsEntry("httpMethods", List.of("GET"));
    }

    @Test
    void eachHandlerMethodBecomesItsOwnEndpoint(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/MultiMethodController.java",
                "package com.acme;\nimport org.springframework.web.bind.annotation.*;\n"
                        + "@RestController\n@RequestMapping(\"/m\")\n"
                        + "public class MultiMethodController {\n"
                        + "  @GetMapping(\"/a\")\n  public String a() { return \"a\"; }\n"
                        + "  @PostMapping(\"/b\")\n  public String b() { return \"b\"; }\n"
                        + "  @DeleteMapping(\"/c\")\n  public String c() { return \"c\"; }\n}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).extracting(Artifact::id).containsExactly(
                "spring.endpoint:com.acme.MultiMethodController#a()",
                "spring.endpoint:com.acme.MultiMethodController#b()",
                "spring.endpoint:com.acme.MultiMethodController#c()");
        assertThat(endpoints).extracting(a -> a.fields().get("httpMethods"))
                .containsExactly(List.of("GET"), List.of("POST"), List.of("DELETE"));
        assertThat(endpoints).extracting(a -> a.fields().get("urlPatterns"))
                .containsExactly(List.of("/m/a"), List.of("/m/b"), List.of("/m/c"));
    }

    @Test
    void classLevelMappingWithMethodLevelShortcutComposesPaths(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/PutController.java",
                "package com.acme;\nimport org.springframework.web.bind.annotation.*;\n"
                        + "@Controller\n@RequestMapping(\"/orders\")\n"
                        + "public class PutController {\n"
                        + "  @PutMapping(\"/{id}/status\")\n  public String s() { return \"x\"; }\n}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.get(0).fields()).containsEntry("urlPatterns", List.of("/orders/{id}/status"))
                .containsEntry("httpMethods", List.of("PUT"));
    }

    @Test
    void endpointIdsAreDeterministicAcrossTwoExtractions(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/DetController.java",
                "package com.acme;\nimport org.springframework.web.bind.annotation.*;\n"
                        + "@RestController\npublic class DetController {\n"
                        + "  @GetMapping(\"/x\")\n  public String x() { return \"x\"; }\n"
                        + "  @PostMapping(\"/y\")\n  public String y() { return \"y\"; }\n}\n");

        List<String> first = extract(projectRoot).stream().map(Artifact::id).toList();
        List<String> second = extract(projectRoot).stream().map(Artifact::id).toList();

        assertThat(second).isEqualTo(first);
    }
}
