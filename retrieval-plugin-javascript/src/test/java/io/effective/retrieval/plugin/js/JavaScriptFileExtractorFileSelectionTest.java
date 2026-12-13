package io.effective.retrieval.plugin.js;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 098 — the javascript walk honors the project-wide file selector (FR-002/FR-003). */
class JavaScriptFileExtractorFileSelectionTest {

    @TempDir
    Path projectRoot;

    @Test
    void excludedScriptYieldsNoArtifact() throws IOException {
        write("src/main/webapp/keep.js", "export function keep() {}\n");
        write("src/main/webapp/excluded/drop.js", "export function drop() {}\n");
        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = new JavaScriptFileExtractor().extract(projectRoot, profile, sink::add,
                FileSelector.of(List.of(), List.of("**/excluded/**"))::accepts);

        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .noneMatch(path -> path.contains("excluded/"))
                .anyMatch(path -> path.equals("src/main/webapp/keep.js"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
