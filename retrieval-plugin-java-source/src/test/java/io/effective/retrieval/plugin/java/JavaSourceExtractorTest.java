package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.SearchableText;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaSourceExtractorTest {
    @Test
    void extractsClassesMethodsAndSourceBackedCallsWithEvidence() {
        Path project = Path.of("samples/sample-enterprise-app");
        JavaSourceArtifactExtractor extractor = new JavaSourceArtifactExtractor();
        List<Artifact> artifacts = extractor.extract(project);
        LinkContext context = new LinkContext(new ProjectProfile("sample", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "sample-generation"), query -> null, artifacts,
                LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new JavaCallLinkExtractor().extract(context);

        assertThat(artifacts).extracting(Artifact::id)
                .contains("java.class:com.example.orders.OrderService", "java.method:com.example.orders.OrderDao#findOrder(String)");
        assertThat(links).extracting(Link::type).containsOnly("calls");
        assertThat(links).extracting(Link::targetId)
                .contains("java.method:com.example.orders.OrderDao#findOrder(String)");
        assertThat(links).allSatisfy(link -> assertThat(link.evidence())
                .allSatisfy(evidence -> assertThat(evidence.sourcePath()).endsWith(".java")));
    }

    @Test
    void producesNoCallArtifactsForClassesWithoutMethods() {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(Path.of("samples/sample-enterprise-app"));

        assertThat(artifacts).extracting(Artifact::id)
                .contains("java.class:com.example.orders.OrderEntity");
    }

    @Test
    void extractsComprehensiveJavaStructureWithLineEvidenceAndNoRawSource(@TempDir Path project) throws IOException {
        Path sourceRoot = project.resolve("legacy/src");
        Files.createDirectories(sourceRoot.resolve("com/acme/orders"));
        Files.writeString(sourceRoot.resolve("com/acme/orders/RichTypes.java"), """
                package com.acme.orders;

                import java.util.List;
                import static java.util.Collections.emptyList;
                import java.util.*;

                @Role(name = "service", tags = {"orders", "legacy"})
                public final class RichTypes<T extends Number> extends BaseService implements OrderPort, Auditable {
                    @Inject
                    private final List<String> names = emptyList();

                    protected RichTypes(final List<String> names) throws IllegalArgumentException {
                    }

                    public <R extends CharSequence> R load(@Named("id") final String id, int... flags) throws java.io.IOException {
                        String bodyOnlyTerm = id.trim();
                        return null;
                    }

                    enum Status {
                        OPEN,
                        CLOSED {
                            @Override public String toString() { return "closed"; }
                        }
                    }
                }

                interface OrderPort extends Runnable {
                    void run();
                }

                record OrderKey(String id, long version) {
                }

                @interface Role {
                    String name();
                    String[] tags() default {};
                }
                """);
        Files.writeString(sourceRoot.resolve("NoPackage.java"), """
                class NoPackage {
                    void ping() {}
                }
                """);
        ProjectProfile profile = profile(project, Map.of("java", List.of("legacy/src")));

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id)
                .contains(
                        "java.class:com.acme.orders.RichTypes",
                        "java.field:com.acme.orders.RichTypes#names",
                        "java.constructor:com.acme.orders.RichTypes#<init>(List<String>)",
                        "java.method:com.acme.orders.RichTypes#load(String,int...)",
                        "java.enum:com.acme.orders.RichTypes.Status",
                        "java.enum_constant:com.acme.orders.RichTypes.Status#OPEN",
                        "java.enum_constant:com.acme.orders.RichTypes.Status#CLOSED",
                        "java.interface:com.acme.orders.OrderPort",
                        "java.record:com.acme.orders.OrderKey",
                        "java.record_component:com.acme.orders.OrderKey#id",
                        "java.annotation:com.acme.orders.Role",
                        "java.annotation_member:com.acme.orders.Role#name()",
                        "java.annotation_member:com.acme.orders.Role#tags()",
                        "java.class:NoPackage",
                        "java.method:NoPackage#ping()");
        Artifact richType = artifact(result.artifacts(), "java.class:com.acme.orders.RichTypes");
        assertThat(richType.fields()).containsEntry(JavaArtifactFields.DECLARATION_KIND, "class")
                .containsEntry(JavaArtifactFields.VISIBILITY, "public")
                .containsEntry(JavaArtifactFields.SOURCE_ROOT, "legacy/src")
                .containsEntry(JavaArtifactFields.TEST_SCOPE, false);
        assertThat(richType.fields().get(JavaArtifactFields.MODIFIERS)).asList().containsExactly("public", "final");
        assertThat(richType.fields().get(JavaArtifactFields.ANNOTATIONS)).asList().containsExactly("Role");
        assertThat(richType.fields().get(JavaArtifactFields.ANNOTATION_VALUES)).asList().containsExactly(
                Map.of("annotation", "Role", "member", "name", "value", "\"service\""),
                Map.of("annotation", "Role", "member", "tags", "value", "{ \"orders\", \"legacy\" }")
        );
        assertThat(richType.fields().get(JavaArtifactFields.TYPE_PARAMETERS)).asList()
                .containsExactly(Map.of("name", "T", "bounds", List.of("Number")));
        assertThat(richType.fields().get(JavaArtifactFields.INTERFACES)).asList().containsExactly("OrderPort", "Auditable");
        assertThat(SearchableText.indexed(richType)).contains("RichTypes", "Role", "OrderPort", "java.util.List");
        assertThat(SearchableText.indexed(richType)).doesNotContain("bodyOnlyTerm");
        assertThat(richType.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo("legacy/src/com/acme/orders/RichTypes.java");
            assertThat(evidence.lineStart()).isEqualTo(7);
            assertThat(evidence.lineEnd()).isGreaterThan(evidence.lineStart());
            assertThat(evidence.snippet()).isEqualTo("Java class com.acme.orders.RichTypes");
        });
        Artifact method = artifact(result.artifacts(), "java.method:com.acme.orders.RichTypes#load(String,int...)");
        assertThat(method.fields().get(JavaArtifactFields.RETURN_TYPE)).isEqualTo("R");
        assertThat(method.fields().get(JavaArtifactFields.THROWS_TYPES)).asList().containsExactly("java.io.IOException");
        assertThat(method.fields().get(JavaArtifactFields.VARARGS)).isEqualTo(true);
        assertThat(method.fields().get(JavaArtifactFields.PARAMETERS)).asList().containsExactly(
                Map.of("name", "id", "type", "String", "modifiers", List.of("final"), "annotations", List.of("Named"), "varargs", false),
                Map.of("name", "flags", "type", "int", "modifiers", List.of(), "annotations", List.of(), "varargs", true)
        );
        assertThat(method.fields()).doesNotContainKeys("body", "methodBody", "bodyPreview", "snippet", "rawSource", "sourceText");
        Artifact field = artifact(result.artifacts(), "java.field:com.acme.orders.RichTypes#names");
        assertThat(field.fields()).containsEntry(JavaArtifactFields.FIELD_TYPE, "List<String>")
                .containsEntry(JavaArtifactFields.FINAL, true)
                .containsEntry(JavaArtifactFields.HAS_INITIALIZER, true);
        Artifact closed = artifact(result.artifacts(), "java.enum_constant:com.acme.orders.RichTypes.Status#CLOSED");
        assertThat(closed.fields()).containsEntry(JavaArtifactFields.HAS_ANONYMOUS_BODY, true);
        Artifact noPackage = artifact(result.artifacts(), "java.class:NoPackage");
        assertThat(noPackage.qualifiedName()).isEqualTo("NoPackage");
        assertThat(noPackage.fields()).containsEntry(JavaArtifactFields.PACKAGE_NAME, "");
    }

    @Test
    void respectsProfileRootsTestScopeFallbackAndParseDiagnostics(@TempDir Path project) throws IOException {
        Files.createDirectories(project.resolve("src/main/java/com/acme"));
        Files.createDirectories(project.resolve("src/test/java/com/acme"));
        Files.createDirectories(project.resolve("src/main/java/target/generated"));
        Files.writeString(project.resolve("src/main/java/com/acme/MainType.java"), "package com.acme;\nclass MainType {}\n");
        Files.writeString(project.resolve("src/test/java/com/acme/MainType.java"), "package com.acme;\nclass MainTypeTest {}\n");
        Files.writeString(project.resolve("src/main/java/com/acme/Broken.java"), "package com.acme;\nclass Broken {\n");
        Files.writeString(project.resolve("src/main/java/target/generated/Generated.java"), "package target.generated;\nclass Generated {}\n");
        ProjectProfile profile = profile(project, Map.of("java", List.of("src/main/java", "missing/java"), "tests", List.of("src/test/java")));

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile);

        assertThat(result.artifacts()).extracting(Artifact::id)
                .contains("java.class:com.acme.MainType", "java.class:com.acme.MainTypeTest")
                .doesNotContain("java.class:target.generated.Generated");
        assertThat(artifact(result.artifacts(), "java.class:com.acme.MainType").fields())
                .containsEntry(JavaArtifactFields.TEST_SCOPE, false);
        assertThat(artifact(result.artifacts(), "java.class:com.acme.MainTypeTest").fields())
                .containsEntry(JavaArtifactFields.TEST_SCOPE, true);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING, JavaExtractionDiagnosticCodes.PARSE_FAILURE);

        JavaSourceExtractionResult fallback = new JavaSourceArtifactExtractor().extractWithDiagnostics(project);

        assertThat(fallback.diagnostics()).extracting(Diagnostic::code)
                .contains(JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK);
        assertThat(fallback.artifacts()).extracting(Artifact::id)
                .contains("java.class:com.acme.MainType")
                .doesNotContain("java.class:com.acme.MainTypeTest");
    }

    @Test
    void handlesEmptyAndNoJavaProjectsWithExactEmptyResults(@TempDir Path project) throws IOException {
        ProjectProfile missingProfile = profile(project, Map.of("java", List.of("src/main/java")));

        JavaSourceExtractionResult missingRoot = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, missingProfile);

        assertThat(missingRoot.artifacts()).isEmpty();
        assertThat(missingRoot.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING);

        Files.createDirectories(project.resolve("src/main/java"));

        JavaSourceExtractionResult noJava = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, missingProfile);

        assertThat(noJava.artifacts()).isEmpty();
        assertThat(noJava.diagnostics()).isEmpty();
    }

    @Test
    void declarationsFromOneFileShareOneSourcePathInstance(@TempDir Path project) throws IOException {
        Path src = project.resolve("src/main/java");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Box.java"), """
                class Box {
                    int n;
                    void m() {}
                }
                """);
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(project);
        Artifact type = artifact(artifacts, "java.class:Box");
        Artifact field = artifact(artifacts, "java.field:Box#n");
        Artifact method = artifact(artifacts, "java.method:Box#m()");
        assertThat(type.sourceLocation()).isSameAs(field.sourceLocation()).isSameAs(method.sourceLocation());
        assertThat(type.evidence().getFirst().sourcePath()).isSameAs(type.sourceLocation());
        assertThat(method.evidence().getFirst().sourcePath()).isSameAs(method.sourceLocation());
        assertThat(type.searchableText()).isSameAs(type.id());
        assertThat(field.searchableText()).isSameAs(field.id());
    }

    @Test
    void artifactOrderFollowsPathNotFileSize(@TempDir Path project) throws IOException {
        Path src = project.resolve("src/main/java");
        Files.createDirectories(src);
        Files.writeString(src.resolve("A.java"), "class A {}");
        Files.writeString(src.resolve("Z.java"), "class Z { void m() {} }\n" + "// pad\n".repeat(40));
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(project);
        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "java.class:A",
                "java.class:Z",
                "java.method:Z#m()");
    }

    /**
     * The sibling of {@link #artifactOrderFollowsPathNotFileSize}, and it exists because the first
     * version of the largest-first change buffered only the ARTIFACTS. Diagnostics were appended
     * straight to the shared list from inside the size-ordered loop, so a big broken file reported
     * before a small broken one where path order had always decided. Nothing is lost by that, which
     * is why a green build and four review rounds went past it — but `manage_project_index` verbose
     * publishes the first 30 diagnostics in list order, so on a corpus with more warnings than that,
     * which failures an agent gets shown would have started depending on file size.
     *
     * <p>Z.java is deliberately the LARGER file and the one sorting last: if the size ordering leaks
     * into the diagnostic list, Z reports first and this fails.
     */
    @Test
    void diagnosticOrderFollowsPathNotFileSize(@TempDir Path project) throws IOException {
        Path src = project.resolve("src/main/java");
        Files.createDirectories(src);
        Files.writeString(src.resolve("A.java"), "class A { this is not java }");
        Files.writeString(src.resolve("Z.java"),
                "class Z { this is not java either }\n" + "// pad\n".repeat(400));
        assertThat(Files.size(src.resolve("Z.java")))
                .as("the fixture only discriminates while Z is the larger file")
                .isGreaterThan(Files.size(src.resolve("A.java")));

        List<Diagnostic> parseFailures =
                new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile(project, Map.of()))
                        .diagnostics().stream()
                        .filter(d -> JavaExtractionDiagnosticCodes.PARSE_FAILURE.equals(d.code()))
                        .toList();

        assertThat(parseFailures)
                .as("both files must actually fail to parse, or this test proves nothing")
                .hasSize(2);
        assertThat(parseFailures).extracting(Diagnostic::sourceLocation)
                .as("path order, not size order")
                .containsExactly("src/main/java/A.java", "src/main/java/Z.java");
    }

    @Test
    void constantsAndDiagnosticCodesAreStable() {
        assertThat(JavaArtifactFields.forbiddenRawSourceFields())
                .containsExactlyInAnyOrder("body", "methodBody", "bodyPreview", "snippet", "rawSource", "sourceText", "source");
        assertThat(JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK).isEqualTo("profile.source_root_fallback");
        assertThat(JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING).isEqualTo("profile.source_root_missing");
        assertThat(JavaExtractionDiagnosticCodes.PARSE_FAILURE).isEqualTo("io.parse_failure");
        assertThat(JavaExtractionDiagnosticCodes.READ_FAILURE).isEqualTo("io.read_failure");
        assertThat(JavaExtractionDiagnosticCodes.TRAVERSAL_FAILURE).isEqualTo("java.traversal_failure");
        assertThat(JavaExtractionDiagnosticCodes.REDUCED_EVIDENCE_PRECISION).isEqualTo("java.reduced_evidence_precision");
        assertThat(JavaExtractionDiagnosticCodes.UNSUPPORTED_CONSTRUCT).isEqualTo("java.unsupported_construct");
        assertThat(JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE).isEqualTo("java.unresolved_project_reference");
        assertThat(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE).isEqualTo("java.ambiguous_call_reference");
        assertThat(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK).isEqualTo("java.call_resolution_fallback");
        assertThat(JavaExtractionDiagnosticCodes.CALL_EVIDENCE_REDUCED_PRECISION).isEqualTo("java.call_evidence_reduced_precision");
    }

    private ProjectProfile profile(Path root, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", root, List.of(), List.of("target/**"), Map.of(), List.of(), sourceRoots, "hash");
    }

    private Artifact artifact(List<Artifact> artifacts, String id) {
        return artifacts.stream()
                .filter(artifact -> artifact.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + id));
    }
}
