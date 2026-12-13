package io.effective.retrieval.plugin.annotationentrypoint;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 249 (T024 / C8, C9, C12, C12a, C13, C15, FR-010/FR-011/FR-013/FR-014, M-2/M-3) — the generic
 * annotation-entrypoint extractor, exercised with a SYNTHETIC {@code @FixtureEntry}/{@code @FixtureResource}
 * annotation (no real framework) declared via a test {@link ProjectProfile}.
 */
class AnnotationEntrypointArtifactExtractorTest {

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private static Path write(Path projectRoot, String relativeJavaPath, String source) throws IOException {
        Path file = projectRoot.resolve("src/main/java").resolve(relativeJavaPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
        return file;
    }

    private static ProjectProfile profile(Path root, List<String> annotations,
                                          Map<String, String> attributeMapping) {
        Map<String, Object> block = new java.util.LinkedHashMap<>();
        if (annotations != null) {
            block.put("annotations", annotations);
        }
        if (attributeMapping != null) {
            block.put("attributeMapping", attributeMapping);
        }
        Map<String, Object> pluginSettings = Map.of("annotation-entrypoint", block);
        return new ProjectProfile("test", root, List.of(), List.of(), pluginSettings, List.of(), Map.of(),
                "test-gen");
    }

    private List<Artifact> extract(Path root, ProjectProfile profile) {
        return new AnnotationEntrypointArtifactExtractor()
                .extract(root, profile, p -> true, diagnostics::add);
    }

    @Test
    void methodLevelAnnotationMintsOneArtifactWithRoleAndInferredEvidence(@TempDir Path root)
            throws IOException {
        write(root, "com/acme/R.java",
                "package com.acme;\n"
                        + "public class R {\n"
                        + "  @FixtureEntry\n"
                        + "  public String read() { return \"x\"; }\n"
                        + "  public String helper() { return \"y\"; }\n"
                        + "}\n");

        List<Artifact> artifacts = extract(root, profile(root, List.of("FixtureEntry"), null));

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("entrypoint.annotated");
            assertThat(a.id()).isEqualTo("entrypoint.annotated:com.acme.R#read()");
            assertThat(a.producer()).isEqualTo("annotation-entrypoint");
            assertThat(a.fields()).containsEntry(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
            assertThat(a.evidence()).singleElement().satisfies(e -> {
                assertThat(e.confidence()).isEqualTo(Confidence.INFERRED);
                assertThat(e.sourcePath()).isEqualTo("src/main/java/com/acme/R.java");
                assertThat(e.lineStart()).isNotNull();
                assertThat(e.reason()).contains("matched annotation simple name `FixtureEntry`")
                        .contains("(method-level)");
            });
        });
    }

    @Test
    void parseServicePathSkipsFilesWithoutConfiguredAnnotationNeedles(@TempDir Path root)
            throws IOException {
        write(root, "com/acme/Plain.java", "package com.acme; public class Plain { public void m() {} }\n");
        write(root, "com/acme/Hit.java",
                "package com.acme;\n"
                        + "public class Hit {\n"
                        + "  @FixtureEntry\n"
                        + "  public void run() {}\n"
                        + "}\n");
        ProjectProfile profile = profile(root, List.of("FixtureEntry"), null);
        io.effective.retrieval.javaparse.ParseService service =
                io.effective.retrieval.javaparse.ParseService.forRun(
                        io.effective.retrieval.core.api.plugin.ParseRunState.create(),
                        profile, java.util.Optional.of(17), 25, "test-gen");

        List<Artifact> artifacts = new AnnotationEntrypointArtifactExtractor()
                .extract(root, profile, p -> true, diagnostics::add, service);

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("entrypoint.annotated:com.acme.Hit#run()");
        assertThat(service.backendParseInvocations()).isEqualTo(1);
    }

    @Test
    void attributeMappingPopulatesUrlAndVerbFields(@TempDir Path root) throws IOException {
        write(root, "com/acme/Api.java",
                "package com.acme;\n"
                        + "public class Api {\n"
                        + "  @FixtureEntry(path=\"/x\", method=\"GET\")\n"
                        + "  public String get() { return \"x\"; }\n"
                        + "}\n");

        List<Artifact> artifacts = extract(root, profile(root, List.of("FixtureEntry"),
                Map.of("path", "urlPatterns", "method", "httpMethods")));

        assertThat(artifacts).singleElement().satisfies(a -> assertThat(a.fields())
                .containsEntry("urlPatterns", List.of("/x"))
                .containsEntry("httpMethods", List.of("GET")));
    }

    @Test
    void simpleNameMatchWorksWhenConfiguredAsFqn(@TempDir Path root) throws IOException {
        write(root, "com/acme/Api.java",
                "package com.acme;\n"
                        + "import com.thirdparty.FixtureEntry;\n"
                        + "public class Api {\n"
                        + "  @FixtureEntry\n"
                        + "  public void op() {}\n"
                        + "}\n");

        // Configured as a FQN; the AST exposes the simple name → still matches (FR-013).
        List<Artifact> artifacts = extract(root, profile(root, List.of("com.thirdparty.FixtureEntry"), null));

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("entrypoint.annotated:com.acme.Api#op()");
    }

    @Test
    void methodWithTwoConfiguredAnnotationsMintsExactlyOneArtifact(@TempDir Path root) throws IOException {
        write(root, "com/acme/Api.java",
                "package com.acme;\n"
                        + "public class Api {\n"
                        + "  @FixtureEntry @FixtureResource\n"
                        + "  public void op() {}\n"
                        + "}\n");

        List<Artifact> artifacts = extract(root,
                profile(root, List.of("FixtureEntry", "FixtureResource"), null));

        assertThat(artifacts).hasSize(1);
        // First in profile order (FixtureEntry) drives the reason/primary.
        assertThat(artifacts.get(0).evidence().get(0).reason())
                .contains("matched annotation simple name `FixtureEntry`");
    }

    @Test
    void typeLevelAnnotationMintsOneArtifactPerPublicMethodWithTypeLevelReason(@TempDir Path root)
            throws IOException {
        write(root, "com/acme/Resource.java",
                "package com.acme;\n"
                        + "@FixtureResource\n"
                        + "public class Resource {\n"
                        + "  public String readAll() { return \"a\"; }\n"
                        + "  public String readOne() { return \"b\"; }\n"
                        + "  private String secret() { return \"s\"; }\n"
                        + "}\n");

        List<Artifact> artifacts = extract(root, profile(root, List.of("FixtureResource"), null));

        // One per PUBLIC method; the private method is excluded.
        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "entrypoint.annotated:com.acme.Resource#readAll()",
                "entrypoint.annotated:com.acme.Resource#readOne()");
        assertThat(artifacts).allSatisfy(a -> assertThat(a.evidence().get(0).reason())
                .contains("matched annotation simple name `FixtureResource`").contains("(type-level)"));
    }

    @Test
    void methodLevelAnnotationWinsOverTypeLevelForTheReason(@TempDir Path root) throws IOException {
        write(root, "com/acme/Mixed.java",
                "package com.acme;\n"
                        + "@FixtureResource\n"
                        + "public class Mixed {\n"
                        + "  @FixtureEntry(path=\"/p\")\n"
                        + "  public void marked() {}\n"
                        + "}\n");

        List<Artifact> artifacts = extract(root,
                profile(root, List.of("FixtureEntry", "FixtureResource"),
                        Map.of("path", "urlPatterns")));

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.evidence().get(0).reason()).contains("(method-level)")
                    .contains("matched annotation simple name `FixtureEntry`");
            // Method-level annotation drives attributes.
            assertThat(a.fields()).containsEntry("urlPatterns", List.of("/p"));
        });
    }

    @Test
    void noAnnotationsConfiguredMintsZeroArtifacts(@TempDir Path root) throws IOException {
        write(root, "com/acme/R.java",
                "package com.acme;\npublic class R { @FixtureEntry public void op() {} }\n");

        assertThat(extract(root, profile(root, List.of(), null))).isEmpty();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void unparseableFileYieldsNoArtifactsAndDoesNotCrash(@TempDir Path root) throws IOException {
        write(root, "com/acme/Broken.java", "package com.acme; this is not valid java {{{");
        write(root, "com/acme/Good.java",
                "package com.acme;\npublic class Good { @FixtureEntry public void ok() {} }\n");

        List<Artifact> artifacts = extract(root, profile(root, List.of("FixtureEntry"), null));

        // The broken file is skipped; the good file still yields its artifact.
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("entrypoint.annotated:com.acme.Good#ok()");
    }

    @Test
    void overloadedMethodsGetDistinctIds(@TempDir Path root) throws IOException {
        write(root, "com/acme/Ov.java",
                "package com.acme;\n"
                        + "public class Ov {\n"
                        + "  @FixtureEntry public void op() {}\n"
                        + "  @FixtureEntry public void op(String a) {}\n"
                        + "}\n");

        List<Artifact> artifacts = extract(root, profile(root, List.of("FixtureEntry"), null));

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "entrypoint.annotated:com.acme.Ov#op()",
                "entrypoint.annotated:com.acme.Ov#op(String)");
    }
}
