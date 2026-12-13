package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T019, FR-002/C-2) — discovery finds {@code web.xml} by file NAME across the configured
 * default roots (multi-module via root-walk), the default pattern matches the bare name only (a {@code *}
 * does not cross {@code /}), and a deeply-nested {@code web.xml} is found by the root-walk, not a {@code **}
 * path glob. A single file produces exactly one (non-doubled) artifact set even if roots overlap.
 */
class WebXmlFilePatternsTest {

    private static final String WEB_XML =
            "<?xml version=\"1.0\"?>\n<web-app>\n"
                    + "<servlet><servlet-name>s</servlet-name><servlet-class>com.acme.S</servlet-class></servlet>\n"
                    + "<servlet-mapping><servlet-name>s</servlet-name><url-pattern>/s</url-pattern></servlet-mapping>\n"
                    + "</web-app>\n";

    @Test
    void findsDeeplyNestedWebXmlByNameAcrossDefaultRoots(@TempDir Path projectRoot) throws IOException {
        // openmrs-style deep path under a default root prefix (src/main/webapp/WEB-INF/web.xml).
        Path nested = projectRoot.resolve("src/main/webapp/WEB-INF");
        Files.createDirectories(nested);
        Files.writeString(nested.resolve("web.xml"), WEB_XML, StandardCharsets.UTF_8);

        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = new WebXmlArtifactExtractor()
                .extract(projectRoot, null, diagnostics::add, p -> true);

        // Exactly one servlet + one mapping; not doubled by overlapping default roots.
        assertThat(artifacts).filteredOn(a -> "web.servlet".equals(a.kind())).hasSize(1);
        assertThat(artifacts).filteredOn(a -> "web.mapping".equals(a.kind())).hasSize(1);
        assertThat(artifacts.get(0).sourceLocation()).isEqualTo("src/main/webapp/WEB-INF/web.xml");
    }

    @Test
    void ignoresFilesWhoseNameIsNotExactlyWebXml(@TempDir Path projectRoot) throws IOException {
        Path dir = projectRoot.resolve("src/main/resources");
        Files.createDirectories(dir);
        // A '*' does not cross '/', and the default pattern is the bare 'web.xml' — these must NOT match.
        Files.writeString(dir.resolve("my-web.xml"), WEB_XML, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("web.xml.bak"), WEB_XML, StandardCharsets.UTF_8);

        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = new WebXmlArtifactExtractor()
                .extract(projectRoot, null, diagnostics::add, p -> true);

        assertThat(artifacts).isEmpty();
    }

    @Test
    void webXmlUnderTheClaudeCodeWorktreeIsPrunedNotJustFileRejected(@TempDir Path projectRoot)
            throws IOException {
        // A stale web.xml shadow copy under Claude Code's worktree dir (.claude/worktrees/...) must be
        // pruned during the project-root name-walk. With a permissive accept (p -> true), ONLY the prune
        // (SKIP_SUBTREE on ".claude") prevents the shadow servlet from being extracted.
        Path shadow = projectRoot.resolve(".claude/worktrees/amazing-bassi/src/main/webapp/WEB-INF");
        Files.createDirectories(shadow);
        Files.writeString(shadow.resolve("web.xml"), WEB_XML, StandardCharsets.UTF_8);

        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = new WebXmlArtifactExtractor()
                .extract(projectRoot, null, diagnostics::add, p -> true);

        assertThat(artifacts).isEmpty();
    }
}
