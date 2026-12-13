package io.effective.retrieval.plugin.security;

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

/** Feature 098 — the spring-security walk honors the project-wide file selector (FR-002/FR-003). */
class SpringSecurityRuleExtractorFileSelectionTest {

    @TempDir
    Path projectRoot;

    private static final String SECURITY_XML = "<beans:beans xmlns:beans=\"http://www.springframework.org/schema/beans\""
            + " xmlns=\"http://www.springframework.org/schema/security\">"
            + "<http><intercept-url pattern=\"/admin/**\" access=\"ROLE_ADMIN\"/></http></beans:beans>\n";

    @Test
    void excludedSecurityXmlYieldsNoArtifact() throws IOException {
        write("src/main/resources/applicationContext-security.xml", SECURITY_XML);
        write("src/main/resources/excluded/applicationContext-security.xml", SECURITY_XML);
        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");
        List<Diagnostic> sink = new ArrayList<>();

        List<Artifact> artifacts = new SpringSecurityRuleExtractor().extract(projectRoot, profile, sink::add,
                FileSelector.of(List.of(), List.of("**/excluded/**"))::accepts);

        assertThat(artifacts).isNotEmpty();
        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .noneMatch(path -> path.contains("excluded/"))
                .anyMatch(path -> path.equals("src/main/resources/applicationContext-security.xml"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
