package io.effective.retrieval.plugin.struts;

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

/** Feature 098 — the struts-xml walk honors the project-wide file selector (FR-002/FR-003). */
class StrutsActionExtractorFileSelectionTest {

    @TempDir
    Path projectRoot;

    private static final String STRUTS_XML = "<!DOCTYPE struts-config PUBLIC"
            + " \"-//Apache Software Foundation//DTD Struts Configuration 1.3//EN\""
            + " \"http://struts.apache.org/dtds/struts-config_1_3.dtd\">\n"
            + "<struts-config><action-mappings>"
            + "<action path=\"/p\" type=\"com.acme.A\"/></action-mappings></struts-config>\n";

    @Test
    void excludedStrutsXmlYieldsNoArtifact() throws IOException {
        write("src/main/resources/struts.xml", STRUTS_XML);
        write("src/main/resources/excluded/struts.xml", STRUTS_XML);
        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = new StrutsActionExtractor().extract(projectRoot, profile, sink::add,
                FileSelector.of(List.of(), List.of("**/excluded/**"))::accepts);

        assertThat(artifacts).isNotEmpty();
        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .noneMatch(path -> path.contains("excluded/"))
                .anyMatch(path -> path.equals("src/main/resources/struts.xml"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
