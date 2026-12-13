package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.SearchableText;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaSourceExtractorEnterpriseShapeTest {
    @Test
    void deterministicTraversalSortsSourceFilesBeforeEmittingArtifacts(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/zeta/Zeta.java", """
                package com.acme.zeta;
                class Zeta {
                    void zed() {}
                }
                """);
        write(project, "src/main/java/com/acme/alpha/Alpha.java", """
                package com.acme.alpha;
                class Alpha {
                    void first() {}
                }
                """);
        write(project, "src/main/java/com/acme/AlphaSibling.java", """
                package com.acme;
                class AlphaSibling {
                    String value;
                }
                """);

        JavaSourceExtractionResult result = extract(project, Map.of("java", List.of("src/main/java")));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "java.class:com.acme.AlphaSibling",
                "java.field:com.acme.AlphaSibling#value",
                "java.class:com.acme.alpha.Alpha",
                "java.method:com.acme.alpha.Alpha#first()",
                "java.class:com.acme.zeta.Zeta",
                "java.method:com.acme.zeta.Zeta#zed()"
        );
    }

    @Test
    void overloadsAndConstructorsHaveCollisionFreeSourceFormIds(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Overloads.java", """
                package com.acme;
                import java.util.List;
                class Overloads {
                    Overloads() {}
                    Overloads(String id) {}
                    Overloads(String id, int count) {}
                    void find() {}
                    void find(String id) {}
                    void find(String id, int count) {}
                    void find(List<String> ids) {}
                    void find(String... ids) {}
                }
                """);

        JavaSourceExtractionResult result = extract(project, Map.of("java", List.of("src/main/java")));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "java.class:com.acme.Overloads",
                "java.constructor:com.acme.Overloads#<init>()",
                "java.constructor:com.acme.Overloads#<init>(String)",
                "java.constructor:com.acme.Overloads#<init>(String,int)",
                "java.method:com.acme.Overloads#find()",
                "java.method:com.acme.Overloads#find(String)",
                "java.method:com.acme.Overloads#find(String,int)",
                "java.method:com.acme.Overloads#find(List<String>)",
                "java.method:com.acme.Overloads#find(String...)"
        );
        assertThat(result.artifacts()).extracting(Artifact::id).doesNotHaveDuplicates();
        assertThat(artifact(result, "java.method:com.acme.Overloads#find(String...)").fields())
                .containsEntry(JavaArtifactFields.VARARGS, true);
        assertThat(artifact(result, "java.constructor:com.acme.Overloads#<init>(String,int)").fields()
                .get(JavaArtifactFields.PARAMETERS)).asList().containsExactly(
                        Map.of("name", "id", "type", "String", "modifiers", List.of(), "annotations", List.of(), "varargs", false),
                        Map.of("name", "count", "type", "int", "modifiers", List.of(), "annotations", List.of(), "varargs", false)
                );
    }

    @Test
    void memberAnnotationsArePreservedAcrossConstructorsFieldsRecordComponentsAndEnumConstants(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/AnnotatedMembers.java", """
                package com.acme;
                @interface Marker { String value(); }
                class AnnotatedMembers {
                    @Marker("ctor")
                    AnnotatedMembers(@Marker("param") String id) {}
                    @Marker("field")
                    private String field;
                }
                record AnnotatedRecord(@Marker("component") String id) {}
                enum AnnotatedEnum {
                    @Marker("ready")
                    READY
                }
                """);

        JavaSourceExtractionResult result = extract(project, Map.of("java", List.of("src/main/java")));

        assertThat(result.diagnostics()).isEmpty();
        Artifact constructor = artifact(result, "java.constructor:com.acme.AnnotatedMembers#<init>(String)");
        Artifact field = artifact(result, "java.field:com.acme.AnnotatedMembers#field");
        Artifact component = artifact(result, "java.record_component:com.acme.AnnotatedRecord#id");
        Artifact constant = artifact(result, "java.enum_constant:com.acme.AnnotatedEnum#READY");
        assertThat(constructor.fields().get(JavaArtifactFields.ANNOTATIONS)).asList().containsExactly("Marker");
        assertThat(constructor.fields().get(JavaArtifactFields.ANNOTATION_VALUES)).asList()
                .containsExactly(Map.of("annotation", "Marker", "member", "value", "value", "\"ctor\""));
        assertThat(constructor.fields().get(JavaArtifactFields.PARAMETERS)).asList().containsExactly(
                Map.of("name", "id", "type", "String", "modifiers", List.of(), "annotations", List.of("Marker"), "varargs", false)
        );
        assertThat(field.fields().get(JavaArtifactFields.ANNOTATION_VALUES)).asList()
                .containsExactly(Map.of("annotation", "Marker", "member", "value", "value", "\"field\""));
        assertThat(component.fields().get(JavaArtifactFields.ANNOTATION_VALUES)).asList()
                .containsExactly(Map.of("annotation", "Marker", "member", "value", "value", "\"component\""));
        assertThat(constant.fields().get(JavaArtifactFields.ANNOTATION_VALUES)).asList()
                .containsExactly(Map.of("annotation", "Marker", "member", "value", "value", "\"ready\""));
    }

    @Test
    void modifiersAndVisibilityAreExactForTypesAndMembers(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Modifiers.java", """
                package com.acme;
                public abstract class Modifiers {
                    protected abstract void template();
                    public static synchronized void sync() {}
                    private final String id = "x";
                    volatile int counter;
                }
                final class FinalType {}
                """);

        JavaSourceExtractionResult result = extract(project, Map.of("java", List.of("src/main/java")));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(artifact(result, "java.class:com.acme.Modifiers").fields())
                .containsEntry(JavaArtifactFields.VISIBILITY, "public")
                .containsEntry(JavaArtifactFields.MODIFIERS, List.of("public", "abstract"));
        assertThat(artifact(result, "java.method:com.acme.Modifiers#template()").fields())
                .containsEntry(JavaArtifactFields.VISIBILITY, "protected")
                .containsEntry(JavaArtifactFields.MODIFIERS, List.of("protected", "abstract"));
        assertThat(artifact(result, "java.method:com.acme.Modifiers#sync()").fields())
                .containsEntry(JavaArtifactFields.VISIBILITY, "public")
                .containsEntry(JavaArtifactFields.MODIFIERS, List.of("public", "static", "synchronized"));
        assertThat(artifact(result, "java.field:com.acme.Modifiers#id").fields())
                .containsEntry(JavaArtifactFields.VISIBILITY, "private")
                .containsEntry(JavaArtifactFields.MODIFIERS, List.of("private", "final"))
                .containsEntry(JavaArtifactFields.FINAL, true)
                .containsEntry(JavaArtifactFields.HAS_INITIALIZER, true);
        assertThat(artifact(result, "java.field:com.acme.Modifiers#counter").fields())
                .containsEntry(JavaArtifactFields.VISIBILITY, "package-private")
                .containsEntry(JavaArtifactFields.VOLATILE, true);
        assertThat(artifact(result, "java.class:com.acme.FinalType").fields())
                .containsEntry(JavaArtifactFields.MODIFIERS, List.of("final"));
    }

    @Test
    void interfaceDefaultStaticAndPrivateMethodsRemainJavaMethodsWithExactModifiers(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/InterfaceShapes.java", """
                package com.acme;
                interface InterfaceShapes {
                    void required();
                    default String label() { return helper(); }
                    static InterfaceShapes noop() { return null; }
                    private String helper() { return "x"; }
                }
                """);

        JavaSourceExtractionResult result = extract(project, Map.of("java", List.of("src/main/java")));

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "java.interface:com.acme.InterfaceShapes",
                "java.method:com.acme.InterfaceShapes#required()",
                "java.method:com.acme.InterfaceShapes#label()",
                "java.method:com.acme.InterfaceShapes#noop()",
                "java.method:com.acme.InterfaceShapes#helper()"
        );
        assertThat(artifact(result, "java.method:com.acme.InterfaceShapes#required()").fields())
                .containsEntry(JavaArtifactFields.VISIBILITY, "package-private")
                .containsEntry(JavaArtifactFields.MODIFIERS, List.of())
                .containsEntry(JavaArtifactFields.RETURN_TYPE, "void");
        assertThat(artifact(result, "java.method:com.acme.InterfaceShapes#label()").fields())
                .containsEntry(JavaArtifactFields.MODIFIERS, List.of("default"))
                .containsEntry(JavaArtifactFields.RETURN_TYPE, "String");
        assertThat(artifact(result, "java.method:com.acme.InterfaceShapes#noop()").fields())
                .containsEntry(JavaArtifactFields.MODIFIERS, List.of("static"))
                .containsEntry(JavaArtifactFields.RETURN_TYPE, "InterfaceShapes");
        assertThat(artifact(result, "java.method:com.acme.InterfaceShapes#helper()").fields())
                .containsEntry(JavaArtifactFields.VISIBILITY, "private")
                .containsEntry(JavaArtifactFields.MODIFIERS, List.of("private"))
                .containsEntry(JavaArtifactFields.RETURN_TYPE, "String");
    }

    @Test
    void mixedMainTestAndCustomRootsPreserveSourceRootModuleAndEvidencePaths(@TempDir Path project) throws IOException {
        write(project, "module-one/src/main/java/com/acme/MainType.java", """
                package com.acme;
                class MainType {}
                """);
        write(project, "module-one/src/test/java/com/acme/MainTypeTest.java", """
                package com.acme;
                class MainTypeTest {}
                """);
        write(project, "generated-java/com/acme/GeneratedButConfigured.java", """
                package com.acme;
                class GeneratedButConfigured {}
                """);

        JavaSourceExtractionResult result = extract(project, Map.of(
                "java", List.of("module-one/src/main/java", "generated-java"),
                "tests", List.of("module-one/src/test/java")
        ));

        assertThat(result.diagnostics()).isEmpty();
        Artifact main = artifact(result, "java.class:com.acme.MainType");
        Artifact generated = artifact(result, "java.class:com.acme.GeneratedButConfigured");
        Artifact test = artifact(result, "java.class:com.acme.MainTypeTest");
        assertThat(main.module()).isEqualTo("module-one");
        assertThat(main.fields()).containsEntry(JavaArtifactFields.SOURCE_ROOT, "module-one/src/main/java")
                .containsEntry(JavaArtifactFields.TEST_SCOPE, false);
        assertThat(main.evidence().getFirst().sourcePath()).isEqualTo("module-one/src/main/java/com/acme/MainType.java");
        assertThat(generated.module()).isEqualTo("root");
        assertThat(generated.fields()).containsEntry(JavaArtifactFields.SOURCE_ROOT, "generated-java")
                .containsEntry(JavaArtifactFields.TEST_SCOPE, false);
        assertThat(generated.evidence().getFirst().sourcePath()).isEqualTo("generated-java/com/acme/GeneratedButConfigured.java");
        assertThat(test.module()).isEqualTo("module-one");
        assertThat(test.fields()).containsEntry(JavaArtifactFields.SOURCE_ROOT, "module-one/src/test/java")
                .containsEntry(JavaArtifactFields.TEST_SCOPE, true);
        assertThat(test.evidence().getFirst().sourcePath()).isEqualTo("module-one/src/test/java/com/acme/MainTypeTest.java");
    }

    @Test
    void structuralSearchTextIncludesNavigationTermsButNoInitializerOrMethodBodies(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/SearchShape.java", """
                package com.acme;
                import java.util.Optional;
                @Deprecated(since = "1")
                class SearchShape {
                    private Optional<String> payload = Optional.of("initializer-secret");
                    String readToken() {
                        String localSecret = "method-body-secret";
                        return localSecret;
                    }
                }
                """);

        JavaSourceExtractionResult result = extract(project, Map.of("java", List.of("src/main/java")));

        assertThat(result.diagnostics()).isEmpty();
        Artifact type = artifact(result, "java.class:com.acme.SearchShape");
        Artifact field = artifact(result, "java.field:com.acme.SearchShape#payload");
        Artifact method = artifact(result, "java.method:com.acme.SearchShape#readToken()");
        assertThat(SearchableText.indexed(type)).contains(
                "java.class:com.acme.SearchShape",
                "SearchShape",
                "com.acme",
                "Deprecated",
                "java.util.Optional"
        );
        assertThat(SearchableText.indexed(field)).contains(
                "java.field:com.acme.SearchShape#payload",
                "Optional<String>",
                "private",
                "true",
                "initializer-secret"
        );
        assertThat(SearchableText.indexed(method)).contains(
                "java.method:com.acme.SearchShape#readToken()",
                "String",
                "readToken"
        );
        assertThat(SearchableText.indexed(type)).doesNotContain("initializer-secret", "method-body-secret", "localSecret");
        assertThat(SearchableText.indexed(field)).doesNotContain("method-body-secret", "localSecret");
        assertThat(SearchableText.indexed(method)).doesNotContain("initializer-secret", "method-body-secret", "localSecret");
        assertThat(type.fields().keySet()).doesNotContainAnyElementsOf(JavaArtifactFields.forbiddenRawSourceFields());
        assertThat(field.fields().keySet()).doesNotContainAnyElementsOf(JavaArtifactFields.forbiddenRawSourceFields());
        assertThat(method.fields().keySet()).doesNotContainAnyElementsOf(JavaArtifactFields.forbiddenRawSourceFields());
    }

    private JavaSourceExtractionResult extract(Path project, Map<String, List<String>> roots) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), roots, "hash");
        return new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile);
    }

    private void write(Path project, String relativePath, String content) throws IOException {
        Path file = project.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private Artifact artifact(JavaSourceExtractionResult result, String id) {
        return result.artifacts().stream()
                .filter(artifact -> artifact.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + id + " in " + result.artifacts()));
    }
}
