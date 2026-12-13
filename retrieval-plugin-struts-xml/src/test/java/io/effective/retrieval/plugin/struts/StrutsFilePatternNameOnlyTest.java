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

/**
 * Feature 100 TQ-006b (I-1): subdirectory orthogonality — filePatterns matches the file NAME only
 * and is orthogonal to subdirectory location.
 *
 * <p>Same file name under two subdirectories both match a glob (name is orthogonal to location);
 * an {@code exclude} path still suppresses one via {@code context.accepts}.
 */
class StrutsFilePatternNameOnlyTest {

    private static final String STRUTS_CONTENT = """
            <?xml version="1.0"?>
            <!DOCTYPE struts-config PUBLIC "-//Apache Software Foundation//DTD Struts Configuration 1.3//EN"
                "http://struts.apache.org/dtds/struts-config_1_3.dtd">
            <struts-config>
              <action-mappings>
                <action path="/login" type="com.example.LoginAction"/>
              </action-mappings>
            </struts-config>
            """;

    @TempDir
    Path projectRoot;

    private Path createFile(String relPath, String content) throws IOException {
        Path file = projectRoot.resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    // I-1: same file name under two subdirectories — both match the glob

    @Test
    void sameFileNameInTwoSubdirsMatchesGlob() throws IOException {
        // struts.xml exists in two different directories
        createFile("src/main/webapp/WEB-INF/struts.xml", STRUTS_CONTENT);
        createFile("src/main/resources/struts.xml", STRUTS_CONTENT);

        ProjectProfile profile = new ProjectProfile("p", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "h");
        StrutsActionExtractor extractor = new StrutsActionExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add);

        // Both struts.xml files should be found — the glob matches by name regardless of location
        long actionCount = artifacts.stream().filter(a -> "struts.action".equals(a.kind())).count();
        assertThat(actionCount).isGreaterThanOrEqualTo(2L);
    }

    // I-1 with exclude: exclude on one path still suppresses it via context.accepts

    @Test
    void excludePathSuppressesOneOfTwoSubdirMatches() throws IOException {
        createFile("src/main/webapp/WEB-INF/struts.xml", STRUTS_CONTENT);
        createFile("src/main/resources/struts.xml", STRUTS_CONTENT);

        ProjectProfile profile = new ProjectProfile("p", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "h");

        StrutsActionExtractor extractor = new StrutsActionExtractor();
        List<Diagnostic> sink = new ArrayList<>();

        // With an exclude that suppresses src/main/resources/**:
        // The predicate mimics context.accepts with a plugin selector
        java.util.function.Predicate<String> acceptWithExclude =
                rel -> !rel.startsWith("src/main/resources/");

        List<Artifact> artifacts = extractor.extract(projectRoot, profile, sink::add, acceptWithExclude);

        // Only the webapp one passes the accept filter; resources one is excluded
        long actionCount = artifacts.stream().filter(a -> "struts.action".equals(a.kind())).count();
        assertThat(actionCount).isEqualTo(1L);

        // The file from the excluded path is not present
        assertThat(artifacts.stream()
                .filter(a -> "struts.action".equals(a.kind()))
                .map(Artifact::sourceLocation)
                .filter(loc -> loc.contains("resources/"))).isEmpty();
    }
}
