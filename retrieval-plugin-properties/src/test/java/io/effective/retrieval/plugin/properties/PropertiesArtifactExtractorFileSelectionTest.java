package io.effective.retrieval.plugin.properties;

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

/** Feature 098 — the properties walk honors the selector via ExtractionContext.accepts (FR-002/FR-003). */
class PropertiesArtifactExtractorFileSelectionTest {

    @TempDir
    Path projectRoot;

    @Test
    void excludedPropertiesFileYieldsNoArtifact() throws IOException {
        write("src/main/resources/keep.properties", "keep.timeout=30\n");
        write("src/main/resources/excluded/drop.properties", "drop.timeout=99\n");
        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFileSelector(FileSelector.of(List.of(), List.of("**/excluded/**")));

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(projectRoot, context);

        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .noneMatch(path -> path.replace('\\', '/').contains("excluded/"))
                .anyMatch(path -> path.replace('\\', '/').equals("src/main/resources/keep.properties"));
        assertThat(context.excludedFileCount()).isEqualTo(1);
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
