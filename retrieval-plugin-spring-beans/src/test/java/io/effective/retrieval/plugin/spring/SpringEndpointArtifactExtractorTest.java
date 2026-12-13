package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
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
 * Feature 150 (T026, US3) — {@code @RequestMapping}-family → {@code spring.endpoint} composition: class+method
 * url composition, {@code httpMethods}, role.entry, multi-url/multi-verb single artifact, {@code ${...}}
 * literal, no-{@code method=} unrestricted, mapping-less negative, meta-annotation/interface no-crash.
 */
class SpringEndpointArtifactExtractorTest {

    private List<Artifact> extract(Path projectRoot) {
        return new SpringEndpointArtifactExtractor().extract(projectRoot, null, p -> true);
    }

    private static Path write(Path projectRoot, String relativeJavaPath, String source) throws IOException {
        Path file = projectRoot.resolve("src/main/java").resolve(relativeJavaPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void composesClassAndMethodPathWithHttpMethodAndRoleEntry(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/PatientController.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "@RestController\n@RequestMapping(\"/patient\")\n"
                        + "public class PatientController {\n"
                        + "  @PostMapping(\"/{id}\")\n"
                        + "  public String save(@PathVariable String id) { return id; }\n"
                        + "}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).hasSize(1);
        Artifact endpoint = endpoints.get(0);
        assertThat(endpoint.kind()).isEqualTo("spring.endpoint");
        assertThat(endpoint.id()).isEqualTo("spring.endpoint:com.acme.PatientController#save(String)");
        assertThat(endpoint.fields()).containsEntry("urlPatterns", List.of("/patient/{id}"))
                .containsEntry("httpMethods", List.of("POST"))
                .containsEntry("handlerType", "com.acme.PatientController")
                .containsEntry("handlerMethod", "save")
                .containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
    }

    @Test
    void multiUrlAndMultiVerbProduceSingleArtifactWithBothAsFields(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/MultiController.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "@Controller\n"
                        + "public class MultiController {\n"
                        + "  @RequestMapping(value={\"/a\",\"/b\"}, "
                        + "method={RequestMethod.GET, RequestMethod.POST})\n"
                        + "  public String handle() { return \"x\"; }\n"
                        + "}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.get(0).fields()).containsEntry("urlPatterns", List.of("/a", "/b"))
                .containsEntry("httpMethods", List.of("GET", "POST"));
    }

    @Test
    void propertyPlaceholderInUrlIsKeptLiteralVerbatim(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/PlaceholderController.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "@RestController\n@RequestMapping(\"${api.base}/v1\")\n"
                        + "public class PlaceholderController {\n"
                        + "  @GetMapping(\"/list\")\n  public String list() { return \"x\"; }\n"
                        + "}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.get(0).fields()).containsEntry("urlPatterns", List.of("${api.base}/v1/list"));
    }

    @Test
    void requestMappingWithoutMethodYieldsEmptyHttpMethods(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/PlainController.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "@Controller\n"
                        + "public class PlainController {\n"
                        + "  @RequestMapping(\"/plain\")\n  public String plain() { return \"x\"; }\n"
                        + "}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.get(0).fields()).containsEntry("httpMethods", List.of());
    }

    @Test
    void mappingLessControllerMethodProducesNoEndpoint(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/MixedController.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "@Controller\n"
                        + "public class MixedController {\n"
                        + "  @GetMapping(\"/mapped\")\n  public String mapped() { return \"x\"; }\n"
                        + "  public String helper() { return \"y\"; }\n"
                        + "}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).hasSize(1);
        assertThat(endpoints.get(0).fields().get("handlerMethod")).isEqualTo("mapped");
    }

    @Test
    void interfaceDeclaredMappingDoesNotCrashAndProducesNoEndpoint(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/Api.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "@RequestMapping(\"/api\")\n"
                        + "public interface Api {\n"
                        + "  @GetMapping(\"/x\")\n  String x();\n"
                        + "}\n");

        List<Artifact> endpoints = extract(projectRoot);

        // Interface mappings are OUT of v1 — no endpoint, no crash.
        assertThat(endpoints).isEmpty();
    }

    @Test
    void nonControllerClassProducesNoEndpoint(@TempDir Path projectRoot) throws IOException {
        write(projectRoot, "com/acme/PlainService.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "public class PlainService {\n"
                        + "  @GetMapping(\"/x\")\n  public String x() { return \"y\"; }\n"
                        + "}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).isEmpty();
    }

    @Test
    void overloadedMappedHandlersProduceTwoDistinctEndpointsWithParamDisambiguatedIds(
            @TempDir Path projectRoot) throws IOException {
        // gate-4 #1: two same-name @PostMapping overloads MUST NOT silently merge into one artifact id
        // (IndexingCoordinator dedups duplicate ids). The id is param-list-disambiguated.
        write(projectRoot, "com/acme/OverloadController.java",
                "package com.acme;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "@RestController\n@RequestMapping(\"/patient\")\n"
                        + "public class OverloadController {\n"
                        + "  @PostMapping(\"/by-id/{id}\")\n"
                        + "  public String save(@PathVariable String id) { return id; }\n"
                        + "  @PostMapping(\"/by-code/{code}\")\n"
                        + "  public String save(@PathVariable int code, @RequestParam String name) { return name; }\n"
                        + "}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).hasSize(2);
        assertThat(endpoints.stream().map(Artifact::id).toList())
                .containsExactly(
                        "spring.endpoint:com.acme.OverloadController#save(String)",
                        "spring.endpoint:com.acme.OverloadController#save(int,String)");
        // Each overload keeps its own url-patterns/http-methods (no merge).
        Artifact byId = endpoints.stream()
                .filter(e -> e.id().endsWith("#save(String)")).findFirst().orElseThrow();
        Artifact byCode = endpoints.stream()
                .filter(e -> e.id().endsWith("#save(int,String)")).findFirst().orElseThrow();
        assertThat(byId.fields()).containsEntry("urlPatterns", List.of("/patient/by-id/{id}"))
                .containsEntry("httpMethods", List.of("POST"))
                .containsEntry("handlerMethod", "save");
        assertThat(byCode.fields()).containsEntry("urlPatterns", List.of("/patient/by-code/{code}"))
                .containsEntry("httpMethods", List.of("POST"))
                .containsEntry("handlerMethod", "save");
    }

    @Test
    void metaAnnotatedMappingProducesNoEndpointAndDoesNotCrash(@TempDir Path projectRoot) throws IOException {
        // gate-4 #2 (4b C-2): a custom @MyMapping meta-annotated with @RequestMapping is OUT of v1 —
        // only LITERAL annotation simple-names are recognized, so it yields zero endpoints, no crash.
        write(projectRoot, "com/acme/MyMapping.java",
                "package com.acme;\n"
                        + "import java.lang.annotation.*;\n"
                        + "import org.springframework.web.bind.annotation.*;\n"
                        + "@Target(ElementType.METHOD)\n@Retention(RetentionPolicy.RUNTIME)\n"
                        + "@RequestMapping(method = RequestMethod.GET)\n"
                        + "public @interface MyMapping { String[] value() default {}; }\n");
        write(projectRoot, "com/acme/MetaController.java",
                "package com.acme;\n"
                        + "import org.springframework.stereotype.Controller;\n"
                        + "@Controller\n"
                        + "public class MetaController {\n"
                        + "  @MyMapping(\"/meta\")\n  public String meta() { return \"x\"; }\n"
                        + "}\n");

        List<Artifact> endpoints = extract(projectRoot);

        assertThat(endpoints).isEmpty();
    }
}
