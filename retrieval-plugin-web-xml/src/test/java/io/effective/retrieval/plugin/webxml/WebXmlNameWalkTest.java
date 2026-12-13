package io.effective.retrieval.plugin.webxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 477 (FR-001 … FR-004, FR-006; spec TQ-001, TQ-002): web-xml's project-root walk is the shared
 * {@code PluginNameWalk}. The rooted walk, the union order and the de-duplication are unchanged.
 *
 * <p>Each fixture file declares one servlet named after its row, so the extracted servlets name exactly
 * which files were read, in which order.
 */
class WebXmlNameWalkTest {

    @TempDir
    Path projectRoot;

    @TempDir
    Path outside;

    // ---- US1: the walk rules ------------------------------------------------------------------------

    @Test
    void projectRootWalkFollowsTheSharedRulesAndKeepsTheUnionOrder() throws IOException {
        writeWebXml("a-walked/conf/web.xml", "walkedWithoutWebInf");
        writeWebXml("module-a/src/main/webapp/WEB-INF/web.xml", "nestedModule");
        writeWebXml("module-b/src/test/resources/web.xml", "testFixture");
        writeWebXml("shared/real.xml", "linkedInside");
        symlink("module-c/WEB-INF/web.xml", projectRoot.resolve("shared/real.xml"));
        Path escaping = outside.resolve("web.xml");
        Files.writeString(escaping, webXml("escaping"), StandardCharsets.UTF_8);
        symlink("module-d/WEB-INF/web.xml", escaping);
        writeWebXml("target/x/WEB-INF/web.xml", "underTarget");
        writeWebXml(".git/web.xml", "underGit");
        writeWebXml("src/main/resources/web.xml", "singleRoot");
        writeWebXml("src/main/webapp/WEB-INF/web.xml", "overlappingRoots");
        symlink("src/main/webapp/WEB-INF/linked/web.xml", projectRoot.resolve("shared/real.xml"));

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<String> accepted = new ArrayList<>();
        Predicate<String> recordingAccept = relative -> {
            accepted.add(relative);
            return true;
        };
        List<Artifact> artifacts = new WebXmlArtifactExtractor()
                .extract(projectRoot, null, diagnostics::add, recordingAccept);

        // Ordered: a walked file (a-walked/...) precedes the rooted ones, so the union is sorted as one
        // list (mutant 5). a-walked/conf has no WEB-INF ancestor (mutant 8). module-b is test-scoped,
        // module-d escapes the root, target/ and .git/ are pruned, and the symlink under a resolved root
        // is skipped by the unchanged rooted walk and never reached by the walk (mutant 2, plan D8).
        assertThat(servlets(artifacts)).containsExactly(
                "a-walked/conf/web.xml#walkedWithoutWebInf",
                "module-a/src/main/webapp/WEB-INF/web.xml#nestedModule",
                "module-c/WEB-INF/web.xml#linkedInside",
                "src/main/resources/web.xml#singleRoot",
                "src/main/webapp/WEB-INF/web.xml#overlappingRoots");
        // A symlinked web.xml is recorded at the link's own path, not its target's (RC-002).
        assertThat(artifacts).filteredOn(a -> a.id().endsWith("#linkedInside"))
                .extracting(Artifact::sourceLocation)
                .containsExactly("module-c/WEB-INF/web.xml");
        // src/main/resources is one resolved root and nested in no other, so its file is offered to
        // accept exactly once: by the rooted walk. A walk that re-entered the roots would offer it again.
        assertThat(Collections.frequency(accepted, "src/main/resources/web.xml")).isEqualTo(1);
        assertThat(accepted).doesNotContain("module-b/src/test/resources/web.xml",
                "module-d/WEB-INF/web.xml", "target/x/WEB-INF/web.xml", ".git/web.xml");
        // Dropped files produce no diagnostic: the helper has no sink (plan D7).
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aWebXmlUnderTwoOverlappingDefaultRootsIsExtractedOnce() throws IOException {
        writeWebXml("src/main/webapp/WEB-INF/web.xml", "dispatcher");

        List<Artifact> artifacts = new WebXmlArtifactExtractor()
                .extract(projectRoot, null, d -> { }, p -> true);

        // src/main/webapp and src/main/webapp/WEB-INF are both default roots; the de-dup keeps one copy
        // (mutant 6).
        assertThat(servlets(artifacts)).containsExactly("src/main/webapp/WEB-INF/web.xml#dispatcher");
    }

    // ---- US2: pluginSettings.web-xml.roots fixes the scope -----------------------------------------

    @Test
    void validPluginRootsSuppressTheProjectRootWalk() throws IOException {
        writeWebXml("app/WEB-INF/web.xml", "configured");
        writeWebXml("other/WEB-INF/web.xml", "elsewhere");

        List<Artifact> artifacts = new WebXmlArtifactExtractor().extract(projectRoot,
                profile(Map.of("web-xml", Map.of("roots", List.of("app/WEB-INF"))), Map.of()),
                d -> { }, p -> true);

        // The configured root is still read (mutant 4) and nothing outside it is (mutant 3).
        assertThat(servlets(artifacts)).containsExactly("app/WEB-INF/web.xml#configured");
    }

    @Test
    void validPluginRootsThatDoNotExistExtractNothing() throws IOException {
        writeWebXml("other/WEB-INF/web.xml", "elsewhere");

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Artifact> artifacts = new WebXmlArtifactExtractor().extract(projectRoot,
                profile(Map.of("web-xml", Map.of("roots", List.of("missing"))), Map.of()),
                diagnostics::add, p -> true);

        // fromPluginSettings() is true even when every configured root is missing (466 FR-004), so the
        // operator's exact scope holds and the resolver's no_roots_match diagnostic explains the empty set.
        assertThat(artifacts).isEmpty();
        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("web-xml.no_roots_match");
    }

    @Test
    void malformedPluginRootsFallBackToDefaultsAndTheWalkRuns() throws IOException {
        writeWebXml("app/WEB-INF/web.xml", "configured");
        writeWebXml("other/WEB-INF/web.xml", "elsewhere");

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Artifact> artifacts = new WebXmlArtifactExtractor().extract(projectRoot,
                profile(Map.of("web-xml", Map.of("roots", "app/WEB-INF")), Map.of()),
                diagnostics::add, p -> true);

        assertThat(servlets(artifacts)).containsExactly(
                "app/WEB-INF/web.xml#configured", "other/WEB-INF/web.xml#elsewhere");
        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("web-xml.malformed_settings");
    }

    @Test
    void profileSourceRootsDoNotSuppressTheWalk() throws IOException {
        writeWebXml("app/WEB-INF/web.xml", "configured");
        writeWebXml("other/WEB-INF/web.xml", "elsewhere");

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Artifact> artifacts = new WebXmlArtifactExtractor().extract(projectRoot,
                profile(Map.of(), Map.of("web.resource", List.of("app/WEB-INF"))),
                diagnostics::add, p -> true);

        assertThat(servlets(artifacts)).containsExactly(
                "app/WEB-INF/web.xml#configured", "other/WEB-INF/web.xml#elsewhere");
        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("web-xml.defaults_displaced");
    }

    // ---- fixture helpers -----------------------------------------------------------------------------

    private static List<String> servlets(List<Artifact> artifacts) {
        return artifacts.stream()
                .filter(a -> WebXmlArtifactExtractor.KIND_SERVLET.equals(a.kind()))
                .map(a -> a.id().substring(WebXmlArtifactExtractor.KIND_SERVLET.length() + 1))
                .toList();
    }

    private void writeWebXml(String relativePath, String servletName) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, webXml(servletName), StandardCharsets.UTF_8);
    }

    private void symlink(String relativeLink, Path target) throws IOException {
        Path link = projectRoot.resolve(relativeLink);
        Files.createDirectories(link.getParent());
        Files.createSymbolicLink(link, target);
    }

    private static String webXml(String servletName) {
        return "<?xml version=\"1.0\"?>\n<web-app>\n"
                + "<servlet><servlet-name>" + servletName + "</servlet-name>"
                + "<servlet-class>com.acme.S</servlet-class></servlet>\n"
                + "</web-app>\n";
    }

    private ProjectProfile profile(Map<String, Object> pluginSettings, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), pluginSettings, List.of(),
                sourceRoots, null);
    }
}
