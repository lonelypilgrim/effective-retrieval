package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.SearchableText;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaSourceExtractorComprehensiveContractTest {
    @Test
    void typeKindsUseDistinctArtifactKindsAndStableQualifiedNames(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Types.java", """
                package com.acme;
                class Plain {}
                interface Port {}
                enum Mode { A, B }
                record Key(String id) {}
                @interface Marker {}
                """);

        JavaSourceExtractionResult result = extract(project);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.artifacts()).extracting(Artifact::id).contains(
                "java.class:com.acme.Plain",
                "java.interface:com.acme.Port",
                "java.enum:com.acme.Mode",
                "java.record:com.acme.Key",
                "java.annotation:com.acme.Marker"
        );
        assertThat(artifact(result, "java.class:com.acme.Plain").fields())
                .containsEntry(JavaArtifactFields.DECLARATION_KIND, "class")
                .containsEntry(JavaArtifactFields.PACKAGE_NAME, "com.acme");
        assertThat(artifact(result, "java.interface:com.acme.Port").fields())
                .containsEntry(JavaArtifactFields.DECLARATION_KIND, "interface")
                .containsEntry(JavaArtifactFields.PACKAGE_NAME, "com.acme");
        assertThat(artifact(result, "java.enum:com.acme.Mode").fields())
                .containsEntry(JavaArtifactFields.DECLARATION_KIND, "enum")
                .containsEntry(JavaArtifactFields.PACKAGE_NAME, "com.acme");
        assertThat(artifact(result, "java.record:com.acme.Key").fields())
                .containsEntry(JavaArtifactFields.DECLARATION_KIND, "record")
                .containsEntry(JavaArtifactFields.PACKAGE_NAME, "com.acme");
        assertThat(artifact(result, "java.annotation:com.acme.Marker").fields())
                .containsEntry(JavaArtifactFields.DECLARATION_KIND, "annotation")
                .containsEntry(JavaArtifactFields.PACKAGE_NAME, "com.acme");
    }

    @Test
    void methodAndConstructorIdsPreserveSourceFormParameterSignatures(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Signatures.java", """
                package com.acme;
                import java.util.List;
                class Signatures<T> {
                    Signatures() {}
                    private Signatures(String id) {}
                    protected Signatures(List<String> names, int... flags) throws IllegalStateException {}
                    public void noArgs() {}
                    public String one(String id) { return id; }
                    public List<String> generic(List<String> names) { return names; }
                    public void arrays(String[] names, int[][] counts) {}
                    public void varargs(String prefix, long... ids) {}
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        assertThat(result.artifacts()).extracting(Artifact::id).contains(
                "java.constructor:com.acme.Signatures#<init>()",
                "java.constructor:com.acme.Signatures#<init>(String)",
                "java.constructor:com.acme.Signatures#<init>(List<String>,int...)",
                "java.method:com.acme.Signatures#noArgs()",
                "java.method:com.acme.Signatures#one(String)",
                "java.method:com.acme.Signatures#generic(List<String>)",
                "java.method:com.acme.Signatures#arrays(String[],int[][])",
                "java.method:com.acme.Signatures#varargs(String,long...)"
        );
        Artifact protectedConstructor = artifact(result, "java.constructor:com.acme.Signatures#<init>(List<String>,int...)");
        assertThat(protectedConstructor.fields()).containsEntry(JavaArtifactFields.VISIBILITY, "protected")
                .containsEntry(JavaArtifactFields.VARARGS, true);
        assertThat(protectedConstructor.fields().get(JavaArtifactFields.THROWS_TYPES)).asList()
                .containsExactly("IllegalStateException");
        Artifact arrayMethod = artifact(result, "java.method:com.acme.Signatures#arrays(String[],int[][])");
        assertThat(arrayMethod.fields().get(JavaArtifactFields.PARAMETERS)).asList().containsExactly(
                Map.of("name", "names", "type", "String[]", "modifiers", List.of(), "annotations", List.of(), "varargs", false),
                Map.of("name", "counts", "type", "int[][]", "modifiers", List.of(), "annotations", List.of(), "varargs", false)
        );
    }

    @Test
    void annotationsPreserveMarkerSingleMemberNormalAndDefaultMemberShapes(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Annotated.java", """
                package com.acme;
                @Marker
                @Single("alpha")
                @Normal(name = "order", enabled = true, levels = {1, 2})
                class Annotated {
                    @Marker
                    @Single("field")
                    String id;
                    @Normal(name = "method", enabled = false, levels = {3})
                    void handle(@Single("param") String input) {}
                }
                @interface Marker {}
                @interface Single { String value(); }
                @interface Normal {
                    String name();
                    boolean enabled();
                    int[] levels() default {};
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        Artifact type = artifact(result, "java.class:com.acme.Annotated");
        assertThat(type.fields().get(JavaArtifactFields.ANNOTATIONS)).asList().containsExactly("Marker", "Single", "Normal");
        assertThat(type.fields().get(JavaArtifactFields.ANNOTATION_VALUES)).asList().containsExactly(
                Map.of("annotation", "Marker", "member", "", "value", ""),
                Map.of("annotation", "Single", "member", "value", "value", "\"alpha\""),
                Map.of("annotation", "Normal", "member", "name", "value", "\"order\""),
                Map.of("annotation", "Normal", "member", "enabled", "value", "true"),
                Map.of("annotation", "Normal", "member", "levels", "value", "{ 1, 2 }")
        );
        Artifact method = artifact(result, "java.method:com.acme.Annotated#handle(String)");
        assertThat(method.fields().get(JavaArtifactFields.ANNOTATION_VALUES)).asList().containsExactly(
                Map.of("annotation", "Normal", "member", "name", "value", "\"method\""),
                Map.of("annotation", "Normal", "member", "enabled", "value", "false"),
                Map.of("annotation", "Normal", "member", "levels", "value", "{ 3 }")
        );
        assertThat(method.fields().get(JavaArtifactFields.PARAMETERS)).asList().containsExactly(
                Map.of("name", "input", "type", "String", "modifiers", List.of(), "annotations", List.of("Single"), "varargs", false)
        );
        Artifact annotationMember = artifact(result, "java.annotation_member:com.acme.Normal#levels()");
        assertThat(annotationMember.fields()).containsEntry(JavaArtifactFields.RETURN_TYPE, "int[]")
                .containsEntry(JavaArtifactFields.HAS_DEFAULT_VALUE, true);
    }

    @Test
    void fieldArtifactsPreserveMultiVariableDeclarationsAndFieldFlags(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Fields.java", """
                package com.acme;
                class Fields {
                    private static final String ONE = "1", TWO = "2";
                    protected transient volatile int counter;
                    boolean active;
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        assertThat(result.artifacts()).extracting(Artifact::id).contains(
                "java.field:com.acme.Fields#ONE",
                "java.field:com.acme.Fields#TWO",
                "java.field:com.acme.Fields#counter",
                "java.field:com.acme.Fields#active"
        );
        assertThat(artifact(result, "java.field:com.acme.Fields#ONE").fields())
                .containsEntry(JavaArtifactFields.FIELD_TYPE, "String")
                .containsEntry(JavaArtifactFields.STATIC, true)
                .containsEntry(JavaArtifactFields.FINAL, true)
                .containsEntry(JavaArtifactFields.HAS_INITIALIZER, true)
                .containsEntry(JavaArtifactFields.VALUE, "\"1\"");
        assertThat(artifact(result, "java.field:com.acme.Fields#TWO").fields())
                .containsEntry(JavaArtifactFields.FIELD_TYPE, "String")
                .containsEntry(JavaArtifactFields.STATIC, true)
                .containsEntry(JavaArtifactFields.FINAL, true)
                .containsEntry(JavaArtifactFields.HAS_INITIALIZER, true)
                .containsEntry(JavaArtifactFields.VALUE, "\"2\"");
        assertThat(artifact(result, "java.field:com.acme.Fields#counter").fields())
                .containsEntry(JavaArtifactFields.VISIBILITY, "protected")
                .containsEntry(JavaArtifactFields.TRANSIENT, true)
                .containsEntry(JavaArtifactFields.VOLATILE, true)
                .containsEntry(JavaArtifactFields.HAS_INITIALIZER, false);
        assertThat(artifact(result, "java.field:com.acme.Fields#active").fields())
                .containsEntry(JavaArtifactFields.VISIBILITY, "package-private")
                .containsEntry(JavaArtifactFields.FIELD_TYPE, "boolean");
    }

    @Test
    void nestedTypesUseContainingTypePathForQualifiedNames(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Nested.java", """
                package com.acme;
                class Nested {
                    class Inner {
                        interface Port {
                            void call();
                        }
                    }
                    static record Key(String id) {}
                    enum State { READY }
                    @interface Local { String value(); }
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        assertThat(result.artifacts()).extracting(Artifact::id).contains(
                "java.class:com.acme.Nested",
                "java.class:com.acme.Nested.Inner",
                "java.interface:com.acme.Nested.Inner.Port",
                "java.method:com.acme.Nested.Inner.Port#call()",
                "java.record:com.acme.Nested.Key",
                "java.record_component:com.acme.Nested.Key#id",
                "java.enum:com.acme.Nested.State",
                "java.enum_constant:com.acme.Nested.State#READY",
                "java.annotation:com.acme.Nested.Local",
                "java.annotation_member:com.acme.Nested.Local#value()"
        );
        assertThat(artifact(result, "java.method:com.acme.Nested.Inner.Port#call()").fields())
                .containsEntry(JavaArtifactFields.CONTAINING_TYPE, "com.acme.Nested.Inner.Port");
    }

    @Test
    void importsAreSeparatedIntoNormalStaticAndWildcardLists(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Imports.java", """
                package com.acme;
                import java.util.List;
                import java.util.*;
                import static java.util.Collections.emptyList;
                import static java.util.Comparator.*;
                class Imports {
                    List<String> names = emptyList();
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        Artifact artifact = artifact(result, "java.class:com.acme.Imports");
        assertThat(SearchableText.indexed(artifact)).contains("java.util.List", "static java.util.Comparator.*", "java.util.*");
        assertThat(artifact.fields().get(JavaArtifactFields.IMPORTS)).isEqualTo(Map.of(
                "normal", List.of("java.util.List"),
                "static", List.of("java.util.Collections.emptyList"),
                "wildcard", List.of("java.util.*", "static java.util.Comparator.*")
        ));
    }

    @Test
    void sourceFormGenericsPreserveBoundsWildcardsAndArrays(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Generics.java", """
                package com.acme;
                import java.util.List;
                import java.util.Map;
                class Generics<T extends Number & Comparable<T>> {
                    Map<String, List<? extends T[]>> values;
                    <R extends CharSequence> R convert(List<? super String> names) { return null; }
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        Artifact type = artifact(result, "java.class:com.acme.Generics");
        assertThat(type.fields().get(JavaArtifactFields.TYPE_PARAMETERS)).asList()
                .containsExactly(Map.of("name", "T", "bounds", List.of("Number", "Comparable<T>")));
        assertThat(artifact(result, "java.field:com.acme.Generics#values").fields())
                .containsEntry(JavaArtifactFields.FIELD_TYPE, "Map<String,List<? extends T[]>>");
        Artifact method = artifact(result, "java.method:com.acme.Generics#convert(List<? super String>)");
        assertThat(method.fields().get(JavaArtifactFields.TYPE_PARAMETERS)).asList()
                .containsExactly(Map.of("name", "R", "bounds", List.of("CharSequence")));
        assertThat(method.fields().get(JavaArtifactFields.PARAMETERS)).asList().containsExactly(
                Map.of("name", "names", "type", "List<? super String>", "modifiers", List.of(), "annotations", List.of(), "varargs", false)
        );
    }

    @Test
    void frameworkAndLombokAnnotationsDoNotCreateSyntheticOrFrameworkArtifacts(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/FrameworkAnnotated.java", """
                package com.acme;
                @Service
                @Entity
                @Data
                class FrameworkAnnotated {
                    private String id;
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "java.class:com.acme.FrameworkAnnotated",
                "java.field:com.acme.FrameworkAnnotated#id"
        );
        Artifact type = artifact(result, "java.class:com.acme.FrameworkAnnotated");
        assertThat(type.fields().get(JavaArtifactFields.ANNOTATIONS)).asList().containsExactly("Service", "Entity", "Data");
        assertThat(result.artifacts()).extracting(Artifact::kind)
                .doesNotContain("spring.bean", "jpa.entity", "java.method");
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void evidenceUsesActualDeclarationLineRangesAndStructuralLabels(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Lines.java", """
                package com.acme;


                class Lines {

                    String value;

                    String value() {
                        return value;
                    }
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        Artifact type = artifact(result, "java.class:com.acme.Lines");
        Artifact field = artifact(result, "java.field:com.acme.Lines#value");
        Artifact method = artifact(result, "java.method:com.acme.Lines#value()");
        assertThat(type.evidence().getFirst().lineStart()).isEqualTo(4);
        assertThat(type.evidence().getFirst().lineEnd()).isEqualTo(11);
        assertThat(type.evidence().getFirst().snippet()).isEqualTo("Java class com.acme.Lines");
        assertThat(field.evidence().getFirst().lineStart()).isEqualTo(6);
        assertThat(field.evidence().getFirst().lineEnd()).isEqualTo(6);
        assertThat(field.evidence().getFirst().snippet()).isEqualTo("Java field com.acme.Lines#value");
        assertThat(method.evidence().getFirst().lineStart()).isEqualTo(8);
        assertThat(method.evidence().getFirst().lineEnd()).isEqualTo(10);
        assertThat(method.evidence().getFirst().snippet()).isEqualTo("Java method com.acme.Lines#value()");
    }

    @Test
    void duplicateSimpleNamesInMainAndTestRootsStayDistinctByTestScopeAndSourcePath(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/SameName.java", "package com.acme;\nclass SameName {}\n");
        write(project, "src/test/java/com/acme/SameNameTest.java", "package com.acme;\nclass SameNameTest {}\n");
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(),
                Map.of("java", List.of("src/main/java"), "tests", List.of("src/test/java")), "hash");

        JavaSourceExtractionResult result = new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile);

        Artifact main = artifact(result, "java.class:com.acme.SameName");
        Artifact test = artifact(result, "java.class:com.acme.SameNameTest");
        assertThat(main.fields()).containsEntry(JavaArtifactFields.TEST_SCOPE, false)
                .containsEntry(JavaArtifactFields.SOURCE_ROOT, "src/main/java");
        assertThat(test.fields()).containsEntry(JavaArtifactFields.TEST_SCOPE, true)
                .containsEntry(JavaArtifactFields.SOURCE_ROOT, "src/test/java");
        assertThat(main.evidence().getFirst().sourcePath()).isEqualTo("src/main/java/com/acme/SameName.java");
        assertThat(test.evidence().getFirst().sourcePath()).isEqualTo("src/test/java/com/acme/SameNameTest.java");
    }

    private JavaSourceExtractionResult extract(Path project) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(),
                Map.of("java", List.of("src/main/java")), "hash");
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
                .orElseThrow(() -> new AssertionError("Missing artifact " + id));
    }
}
