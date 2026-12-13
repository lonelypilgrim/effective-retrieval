package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 287 (AC-012, FR-013/FR-016/FR-018) — the additive curated {@code java.method} field
 * {@code distinctiveStringLiterals}: present ONLY when a gate-passing literal exists in the method
 * body; a method whose only literals are non-distinctive OMITS the field entirely (key absence, NOT an
 * empty list — the single FR-013 contract).
 */
class DistinctiveStringLiteralsTest {

    @Test
    void methodWithADistinctiveLiteralCapturesValueAndLine(@TempDir Path project) throws IOException {
        Path sourceRoot = project.resolve("src/main/java/com/acme");
        Files.createDirectories(sourceRoot);
        Files.writeString(sourceRoot.resolve("Dao.java"), """
                package com.acme;

                public class Dao {
                    void lookup(java.sql.Connection conn, String id) {
                        getPreparedStatement(conn, id, "C_RESOURCES_READBYID");
                    }

                    private void getPreparedStatement(java.sql.Connection conn, String id, String key) {
                    }
                }
                """);

        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(project);
        Artifact method = methodNamed(artifacts, "lookup");

        assertThat(method.fields()).containsKey(JavaArtifactFields.DISTINCTIVE_STRING_LITERALS);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> literals =
                (List<Map<String, Object>>) method.fields().get(JavaArtifactFields.DISTINCTIVE_STRING_LITERALS);
        assertThat(literals).hasSize(1);
        assertThat(literals.get(0).get("value")).isEqualTo("C_RESOURCES_READBYID");
        assertThat(literals.get(0).get("line")).isEqualTo(5);
    }

    @Test
    void methodWithOnlyNonDistinctiveLiteralsOmitsTheFieldEntirely(@TempDir Path project) throws IOException {
        Path sourceRoot = project.resolve("src/main/java/com/acme");
        Files.createDirectories(sourceRoot);
        Files.writeString(sourceRoot.resolve("Simple.java"), """
                package com.acme;

                public class Simple {
                    String status() {
                        boolean ok = Boolean.parseBoolean("true");
                        return ok ? "ok" : "ok";
                    }
                }
                """);

        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(project);
        Artifact method = methodNamed(artifacts, "status");

        // Key ABSENCE, not an empty list — the byte-identity contract for a method with no distinctive
        // literal (no golden churn, no capture-path drift).
        assertThat(method.fields()).doesNotContainKey(JavaArtifactFields.DISTINCTIVE_STRING_LITERALS);
    }

    @Test
    void methodWithNoStringLiteralsAtAllOmitsTheField(@TempDir Path project) throws IOException {
        Path sourceRoot = project.resolve("src/main/java/com/acme");
        Files.createDirectories(sourceRoot);
        Files.writeString(sourceRoot.resolve("NoLiterals.java"), """
                package com.acme;

                public class NoLiterals {
                    int add(int a, int b) {
                        return a + b;
                    }
                }
                """);

        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(project);
        Artifact method = methodNamed(artifacts, "add");

        assertThat(method.fields()).doesNotContainKey(JavaArtifactFields.DISTINCTIVE_STRING_LITERALS);
    }

    private Artifact methodNamed(List<Artifact> artifacts, String methodName) {
        return artifacts.stream()
                .filter(a -> "java.method".equals(a.kind()) && a.name().equals(methodName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing java.method named " + methodName + " among "
                        + artifacts.stream().map(Artifact::id).toList()));
    }
}
