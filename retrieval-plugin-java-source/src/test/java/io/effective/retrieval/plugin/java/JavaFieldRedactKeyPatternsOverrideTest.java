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

/** Feature 298 (FR-007) — {@code java-parse.redactKeyPatterns} override parity with properties. */
class JavaFieldRedactKeyPatternsOverrideTest {

    @Test
    void customRedactKeyPatternsRedactsMatchingFieldName(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Pins {
                    private static final String pinCode = "1234";
                }
                """);
        ProjectProfile profile = profile(project, Map.of(
                "java-parse", Map.of("redactKeyPatterns", List.of("pin"))));

        Artifact field = extract(profile, project).stream()
                .filter(artifact -> artifact.id().equals("java.field:com.example.Pins#pinCode"))
                .findFirst()
                .orElseThrow();

        assertThat(field.fields()).containsEntry(JavaArtifactFields.VALUE, SecretValueRedactor.REDACTED);
        assertThat(SearchableText.indexed(field)).doesNotContain("1234");
    }

    @Test
    void emptyOrMalformedOverrideRevertsToDefaultRedactionPatterns(@TempDir Path project) throws IOException {
        write(project, """
                package com.example;
                class Defaults {
                    private static final String password = "hunter2";
                }
                """);
        ProjectProfile empty = profile(project, Map.of("java-parse", Map.of("redactKeyPatterns", List.of())));
        ProjectProfile malformed = profile(project, Map.of("java-parse", Map.of("redactKeyPatterns", List.of("(bad"))));

        for (ProjectProfile profile : List.of(empty, malformed)) {
            Artifact field = extract(profile, project).stream()
                    .filter(artifact -> artifact.id().equals("java.field:com.example.Defaults#password"))
                    .findFirst()
                    .orElseThrow();
            assertThat(field.fields()).containsEntry(JavaArtifactFields.VALUE, SecretValueRedactor.REDACTED);
            assertThat(SearchableText.indexed(field)).doesNotContain("hunter2");
        }
    }

    private static List<Artifact> extract(ProjectProfile profile, Path project) {
        return new JavaSourceArtifactExtractor().extractWithDiagnostics(project, profile).artifacts();
    }

    private static ProjectProfile profile(Path project, Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", project, List.of(), List.of(),
                pluginSettings, List.of(), Map.of("java", List.of("src/main/java")), "gen");
    }

    private static void write(Path project, String source) throws IOException {
        Path file = project.resolve("src/main/java/com/example/Fixture.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }
}
