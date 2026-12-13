package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.SearchableText;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 298 — field initializer capture as additive {@code fields.value} with 282 redaction and
 * omit-when-empty byte-identity for no-initializer fields.
 */
class FieldInitializerValueTest {

    @Test
    void fieldInitializerCapturedAsValue(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Config {
                    private static final String KEY_JDBC_DRIVER = "db.driver";
                }
                """);

        Artifact field = fieldArtifact(project, "java.field:com.example.Config#KEY_JDBC_DRIVER");

        assertThat(field.fields()).containsEntry(JavaArtifactFields.VALUE, "\"db.driver\"");
        assertThat(SearchableText.indexed(field)).contains("db.driver");
        assertThat(field.name()).isEqualTo("KEY_JDBC_DRIVER");
        assertThat(field.summary()).isEqualTo("Java field com.example.Config#KEY_JDBC_DRIVER");
        assertThat(field.summary()).doesNotContain("db.driver");
        assertThat(field.evidence()).allSatisfy(evidence -> {
            assertThat(evidence.snippet()).doesNotContain("db.driver");
            assertThat(evidence.reason()).doesNotContain("db.driver");
        });
    }

    @Test
    void secretNamedFieldValueRedacted(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Secrets {
                    private static final String API_KEY = "sk-live-secret";
                    private static final String PASSWORD = "hunter2";
                }
                """);

        Artifact apiKey = fieldArtifact(project, "java.field:com.example.Secrets#API_KEY");
        Artifact password = fieldArtifact(project, "java.field:com.example.Secrets#PASSWORD");

        assertThat(apiKey.fields()).containsEntry(JavaArtifactFields.VALUE, SecretValueRedactor.REDACTED);
        assertThat(password.fields()).containsEntry(JavaArtifactFields.VALUE, SecretValueRedactor.REDACTED);
        for (Artifact field : List.of(apiKey, password)) {
            assertThat(field.fields().values()).doesNotContain("sk-live-secret", "hunter2");
            assertThat(SearchableText.indexed(field)).doesNotContain("sk-live-secret", "hunter2");
            assertThat(field.summary()).doesNotContain("sk-live-secret", "hunter2");
            assertThat(field.evidence()).allSatisfy(evidence ->
                    assertThat(evidence.snippet() + evidence.reason()).doesNotContain("sk-live-secret", "hunter2"));
        }
    }

    @Test
    void noInitializerFieldOmitsValueAndIsByteIdentical(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Counters {
                    private int count;
                }
                """);

        Artifact field = fieldArtifact(project, "java.field:com.example.Counters#count");

        assertThat(field.fields()).doesNotContainKey(JavaArtifactFields.VALUE);
        assertThat(field.fields()).containsEntry(JavaArtifactFields.HAS_INITIALIZER, false);
        assertThat(field.id()).isEqualTo("java.field:com.example.Counters#count");
        assertThat(field.kind()).isEqualTo("java.field");
        assertThat(field.name()).isEqualTo("count");
        assertThat(field.qualifiedName()).isEqualTo("com.example.Counters#count");
        assertThat(field.summary()).isEqualTo("Java field com.example.Counters#count");
        assertThat(SearchableText.indexed(field)).isEqualTo(
                "java.field:com.example.Counters#count java.field count com.example.Counters#count "
                        + "com.example.Counters com.example src/main/java false private private int "
                        + "false false false false false");
    }

    @Test
    void nonStringInitializerCaptured(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                import java.util.List;
                class Values {
                    private int answer = 42;
                    private List<String> items = List.of("a");
                }
                """);

        Artifact answer = fieldArtifact(project, "java.field:com.example.Values#answer");
        Artifact items = fieldArtifact(project, "java.field:com.example.Values#items");

        assertThat(answer.fields()).containsEntry(JavaArtifactFields.VALUE, "42");
        assertThat(items.fields().get(JavaArtifactFields.VALUE).toString()).contains("List.of");
    }

    @Test
    void multiDeclaratorEachGetsOwnValue(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Pair {
                    private int a = 1, b = 2;
                }
                """);

        assertThat(fieldArtifact(project, "java.field:com.example.Pair#a").fields())
                .containsEntry(JavaArtifactFields.VALUE, "1");
        assertThat(fieldArtifact(project, "java.field:com.example.Pair#b").fields())
                .containsEntry(JavaArtifactFields.VALUE, "2");
    }

    @Test
    void overLengthInitializerTruncatedToTheJavaFieldCap(@TempDir Path project) throws IOException {
        // Feature 470: the Java field cap moved from SecretValueRedactor's shared 2,000 to 16,384.
        String literal = "x".repeat(JavaBodyLiteralCollector.FIELD_VALUE_CAP + 1000);
        write(project, """
                package com.example;
                class LongVal {
                    private static final String DATA = "%s";
                }
                """.formatted(literal));

        Artifact field = fieldArtifact(project, "java.field:com.example.LongVal#DATA");
        String value = (String) field.fields().get(JavaArtifactFields.VALUE);

        assertThat(value).hasSize(JavaBodyLiteralCollector.FIELD_VALUE_CAP);
        assertThat(value).startsWith("\"");
        assertThat(value).doesNotContain(literal);
        assertThat(field.fields()).containsEntry(JavaArtifactFields.VALUE_TRUNCATED, true);
    }

    @Test
    void initializerPresentButScrubbedEmptyOmitsValue(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class EmptyInit {
                    private static final String BLANK = "";
                }
                """);

        Artifact field = fieldArtifact(project, "java.field:com.example.EmptyInit#BLANK");

        assertThat(field.fields()).containsEntry(JavaArtifactFields.HAS_INITIALIZER, true);
        assertThat(field.fields()).doesNotContainKey(JavaArtifactFields.VALUE);
    }

    private static Artifact fieldArtifact(Path project, String id) throws IOException {
        JavaSourceExtractionResult result = extract(project);
        return result.artifacts().stream()
                .filter(artifact -> artifact.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    private static JavaSourceExtractionResult extract(Path project) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of("java", List.of("src/main/java")), "gen");
        return new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile);
    }

    private static void write(Path project, String source) throws IOException {
        Path file = project.resolve("src/main/java/com/example/Fixture.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
