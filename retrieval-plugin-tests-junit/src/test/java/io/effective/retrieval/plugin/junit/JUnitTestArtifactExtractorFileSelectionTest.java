package io.effective.retrieval.plugin.junit;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 098 — the tests-junit walk honors the selector via ExtractionContext.accepts (FR-002/FR-003). */
class JUnitTestArtifactExtractorFileSelectionTest {

    @TempDir
    Path projectRoot;

    private static final String TEST = "package %s;\nimport org.junit.jupiter.api.Test;\n"
            + "class %s {\n  @Test void t() {}\n}\n";

    @Test
    void excludedTestFileYieldsNoArtifact() throws IOException {
        write("src/test/java/com/acme/KeepTest.java", String.format(TEST, "com.acme", "KeepTest"));
        write("src/test/java/com/acme/excluded/DropTest.java",
                String.format(TEST, "com.acme.excluded", "DropTest"));
        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFileSelector(FileSelector.of(List.of(), List.of("**/excluded/**")));

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(projectRoot, context);

        assertThat(artifacts).extracting(Artifact::id)
                .anyMatch(id -> id.contains("KeepTest"))
                .noneMatch(id -> id.contains("DropTest"));
        assertThat(context.excludedFileCount()).isEqualTo(1);
    }

    @Test
    void selectorAppliesUnderEveryConfiguredTestRoot() throws IOException {
        // Feature 103: the exclude applies under BOTH configured java.test roots, not just the first.
        write("api/src/test/java/com/acme/KeepTest.java", String.format(TEST, "com.acme", "KeepTest"));
        write("api/src/test/java/com/acme/excluded/DropApiTest.java",
                String.format(TEST, "com.acme.excluded", "DropApiTest"));
        write("web/src/test/java/com/acme/web/KeepWebTest.java",
                String.format(TEST, "com.acme.web", "KeepWebTest"));
        write("web/src/test/java/com/acme/web/excluded/DropWebTest.java",
                String.format(TEST, "com.acme.web.excluded", "DropWebTest"));
        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of("java.test", List.of("api/src/test/java", "web/src/test/java")), "h");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFileSelector(FileSelector.of(List.of(), List.of("**/excluded/**")));

        List<Artifact> artifacts = new JUnitTestArtifactExtractor().extract(projectRoot, context);

        assertThat(artifacts).extracting(Artifact::id)
                .anyMatch(id -> id.contains("KeepTest"))
                .anyMatch(id -> id.contains("KeepWebTest"))
                .noneMatch(id -> id.contains("DropApiTest"))
                .noneMatch(id -> id.contains("DropWebTest"));
        assertThat(context.excludedFileCount()).isEqualTo(2);
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
