package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 098 — the java-source walk honors the project-wide file selector. "excluded" is NOT a
 * hardcoded generated dir, so only the selector can keep the excluded copy out (FR-002/FR-003).
 */
class JavaSourceArtifactExtractorFileSelectionTest {

    @TempDir
    Path projectRoot;

    @Test
    void excludedJavaFileYieldsNoArtifact() throws IOException {
        write("src/main/java/com/acme/Keep.java", "package com.acme;\npublic class Keep {}\n");
        write("src/main/java/com/acme/excluded/Drop.java", "package com.acme.excluded;\npublic class Drop {}\n");

        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(projectRoot, null,
                        FileSelector.of(List.of(), List.of("**/excluded/**"))::accepts)
                .artifacts();

        assertThat(artifacts).extracting(Artifact::id)
                .anyMatch(id -> id.contains("com.acme.Keep"))
                .noneMatch(id -> id.contains("com.acme.excluded.Drop"));
        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .noneMatch(path -> path.contains("excluded/"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
