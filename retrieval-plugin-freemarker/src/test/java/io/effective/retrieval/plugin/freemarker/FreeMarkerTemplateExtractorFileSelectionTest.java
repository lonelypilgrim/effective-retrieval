package io.effective.retrieval.plugin.freemarker;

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

/** Feature 098 — the freemarker walk honors the project-wide file selector (FR-002/FR-003). */
class FreeMarkerTemplateExtractorFileSelectionTest {

    @TempDir
    Path projectRoot;

    @Test
    void excludedTemplateYieldsNoArtifact() throws IOException {
        write("webapp/WEB-INF/templates/keep.ftl", "<#macro keep></#macro>\n");
        write("webapp/WEB-INF/templates/excluded/drop.ftl", "<#macro drop></#macro>\n");
        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = new FreeMarkerTemplateExtractor().extract(projectRoot, profile, sink::add,
                FileSelector.of(List.of(), List.of("**/excluded/**"))::accepts);

        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .noneMatch(path -> path.contains("excluded/"))
                .anyMatch(path -> path.equals("webapp/WEB-INF/templates/keep.ftl"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
