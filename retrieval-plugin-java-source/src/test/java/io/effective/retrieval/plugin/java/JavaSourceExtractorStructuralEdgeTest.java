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

class JavaSourceExtractorStructuralEdgeTest {
    @Test
    void multilineMethodSignatureKeepsFullLineRangeAndParameterMetadata(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/MultiLine.java", """
                package com.acme;
                import java.io.IOException;
                import java.util.List;
                class MultiLine {
                    public
                    <T extends CharSequence>
                    List<T> convert(
                            final String id,
                            @Marker T value
                    ) throws IOException,
                             IllegalArgumentException {
                        return List.of(value);
                    }
                }
                @interface Marker {}
                """);

        JavaSourceExtractionResult result = extract(project);

        Artifact method = artifact(result, "java.method:com.acme.MultiLine#convert(String,T)");
        assertThat(method.evidence().getFirst().lineStart()).isEqualTo(5);
        assertThat(method.evidence().getFirst().lineEnd()).isEqualTo(13);
        assertThat(method.fields().get(JavaArtifactFields.RETURN_TYPE)).isEqualTo("List<T>");
        assertThat(method.fields().get(JavaArtifactFields.THROWS_TYPES)).asList()
                .containsExactly("IOException", "IllegalArgumentException");
        assertThat(method.fields().get(JavaArtifactFields.TYPE_PARAMETERS)).asList()
                .containsExactly(Map.of("name", "T", "bounds", List.of("CharSequence")));
        assertThat(method.fields().get(JavaArtifactFields.PARAMETERS)).asList().containsExactly(
                Map.of("name", "id", "type", "String", "modifiers", List.of("final"), "annotations", List.of(), "varargs", false),
                Map.of("name", "value", "type", "T", "modifiers", List.of(), "annotations", List.of("Marker"), "varargs", false)
        );
    }

    @Test
    void classInheritanceInterfaceInheritanceEnumAndRecordImplementationsAreStructuralFields(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Hierarchy.java", """
                package com.acme;
                interface Auditable {}
                interface Versioned extends Auditable {}
                class Base {}
                class Child extends Base implements Versioned, java.io.Serializable {}
                enum State implements Versioned { READY }
                record Key(String id) implements Versioned {}
                """);

        JavaSourceExtractionResult result = extract(project);

        assertThat(artifact(result, "java.interface:com.acme.Versioned").fields())
                .containsEntry(JavaArtifactFields.SUPERCLASS, "")
                .containsEntry(JavaArtifactFields.INTERFACES, List.of("Auditable"));
        assertThat(artifact(result, "java.class:com.acme.Child").fields())
                .containsEntry(JavaArtifactFields.SUPERCLASS, "Base")
                .containsEntry(JavaArtifactFields.INTERFACES, List.of("Versioned", "java.io.Serializable"));
        assertThat(artifact(result, "java.enum:com.acme.State").fields())
                .containsEntry(JavaArtifactFields.SUPERCLASS, "")
                .containsEntry(JavaArtifactFields.INTERFACES, List.of("Versioned"));
        assertThat(artifact(result, "java.record:com.acme.Key").fields())
                .containsEntry(JavaArtifactFields.SUPERCLASS, "")
                .containsEntry(JavaArtifactFields.INTERFACES, List.of("Versioned"));
    }

    @Test
    void enumConstantAnonymousBodiesAreFlaggedWithoutSyntheticMethodArtifacts(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/State.java", """
                package com.acme;
                enum State {
                    READY {
                        @Override boolean active() { return true; }
                    },
                    STOPPED;
                    abstract boolean active();
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        Artifact ready = artifact(result, "java.enum_constant:com.acme.State#READY");
        Artifact stopped = artifact(result, "java.enum_constant:com.acme.State#STOPPED");
        assertThat(ready.fields()).containsEntry(JavaArtifactFields.ORDINAL, 0)
                .containsEntry(JavaArtifactFields.HAS_ANONYMOUS_BODY, true);
        assertThat(stopped.fields()).containsEntry(JavaArtifactFields.ORDINAL, 1)
                .containsEntry(JavaArtifactFields.HAS_ANONYMOUS_BODY, false);
        assertThat(result.artifacts()).extracting(Artifact::id)
                .contains("java.method:com.acme.State#active()")
                .doesNotContain("java.method:com.acme.State.READY#active()");
    }

    @Test
    void compactConstructorsCanonicalConstructorsAndStaticInitializersDoNotPolluteArtifacts(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/RecordShape.java", """
                package com.acme;
                record RecordShape(String id, int count) {
                    static final String KIND;
                    static {
                        KIND = "record";
                    }
                    RecordShape {
                        if (id == null) {
                            throw new IllegalArgumentException();
                        }
                    }
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "java.record:com.acme.RecordShape",
                "java.record_component:com.acme.RecordShape#id",
                "java.record_component:com.acme.RecordShape#count",
                "java.field:com.acme.RecordShape#KIND",
                "java.constructor:com.acme.RecordShape#<init>(String,int)"
        );
        assertThat(artifact(result, "java.field:com.acme.RecordShape#KIND").fields())
                .containsEntry(JavaArtifactFields.STATIC, true)
                .containsEntry(JavaArtifactFields.FINAL, true)
                .containsEntry(JavaArtifactFields.HAS_INITIALIZER, false);
        assertThat(result.artifacts()).extracting(Artifact::name)
                .doesNotContain("static", "initializer");
    }

    @Test
    void complexNestedGenericArraysRemainSearchableButMethodBodyTermsDoNot(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/ComplexTypes.java", """
                package com.acme;
                import java.util.List;
                import java.util.Map;
                import java.util.Set;
                class ComplexTypes {
                    Map<String, List<Map<Integer, Set<String>>>> matrix;
                    void consume(List<? extends Map<String, int[]>> values) {
                        String bodyOnlyNeedle = "do-not-index-body";
                    }
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        Artifact field = artifact(result, "java.field:com.acme.ComplexTypes#matrix");
        Artifact method = artifact(result, "java.method:com.acme.ComplexTypes#consume(List<? extends Map<String,int[]>>)");
        assertThat(field.fields()).containsEntry(JavaArtifactFields.FIELD_TYPE, "Map<String,List<Map<Integer,Set<String>>>>");
        assertThat(SearchableText.indexed(field)).contains("Map<String,List<Map<Integer,Set<String>>>>");
        assertThat(method.fields().get(JavaArtifactFields.PARAMETERS)).asList().containsExactly(
                Map.of("name", "values", "type", "List<? extends Map<String,int[]>>", "modifiers", List.of(), "annotations", List.of(), "varargs", false)
        );
        assertThat(SearchableText.indexed(method)).contains("List<? extends Map<String,int[]>>");
        // Body identifiers stay out of the search text. Since feature 470 a body string literal's VALUE is
        // indexed (bodyStringLiterals), so the literal is now in and only the local's name is out.
        assertThat(SearchableText.indexed(method)).doesNotContain("bodyOnlyNeedle");
        assertThat(SearchableText.indexed(method)).contains("do-not-index-body");
        assertThat(method.fields().get(JavaArtifactFields.BODY_STRING_LITERALS)).isEqualTo(List.of("do-not-index-body"));
    }

    @Test
    void noPackageFileUsesSimpleQualifiedNamesAndEmptyPackageField(@TempDir Path project) throws IOException {
        write(project, "src/main/java/NoPackage.java", """
                class NoPackage {
                    NoPackage(String id) {}
                    String id;
                    String id() { return id; }
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        assertThat(result.artifacts()).extracting(Artifact::id).containsExactly(
                "java.class:NoPackage",
                "java.constructor:NoPackage#<init>(String)",
                "java.field:NoPackage#id",
                "java.method:NoPackage#id()"
        );
        assertThat(result.artifacts()).allSatisfy(artifact ->
                assertThat(artifact.fields()).containsEntry(JavaArtifactFields.PACKAGE_NAME, ""));
    }

    @Test
    void annotationMembersKeepDefaultPresenceWithoutCapturingDefaultSource(@TempDir Path project) throws IOException {
        write(project, "src/main/java/com/acme/Config.java", """
                package com.acme;
                @interface Config {
                    String name();
                    int[] levels() default {1, 2, 3};
                    Class<?> type() default Object.class;
                }
                """);

        JavaSourceExtractionResult result = extract(project);

        Artifact name = artifact(result, "java.annotation_member:com.acme.Config#name()");
        Artifact levels = artifact(result, "java.annotation_member:com.acme.Config#levels()");
        Artifact type = artifact(result, "java.annotation_member:com.acme.Config#type()");
        assertThat(name.fields()).containsEntry(JavaArtifactFields.RETURN_TYPE, "String")
                .containsEntry(JavaArtifactFields.HAS_DEFAULT_VALUE, false);
        assertThat(levels.fields()).containsEntry(JavaArtifactFields.RETURN_TYPE, "int[]")
                .containsEntry(JavaArtifactFields.HAS_DEFAULT_VALUE, true);
        assertThat(type.fields()).containsEntry(JavaArtifactFields.RETURN_TYPE, "Class<?>")
                .containsEntry(JavaArtifactFields.HAS_DEFAULT_VALUE, true);
        assertThat(SearchableText.indexed(levels)).doesNotContain("{1, 2, 3}");
        assertThat(SearchableText.indexed(type)).doesNotContain("Object.class");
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
                .orElseThrow(() -> new AssertionError("Missing artifact " + id + " in " + result.artifacts()));
    }
}
