package io.effective.retrieval.plugin.freemarker;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 100 US1 — freemarker filePatterns:
 * default *.ftl parity; override replacement; extensions+filePatterns precedence (filePatterns wins)
 * + redundant_setting diagnostic (FR-006); .ftl ≡ *.ftl sugar.
 */
class FreeMarkerFilePatternsTest {

    private static final String FTL_CONTENT = "Hello ${name}!";

    @TempDir
    Path projectRoot;

    private Path createTemplate(String relPath, String content) throws IOException {
        Path file = projectRoot.resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private ProjectProfile profileWithSettings(Map<String, Object> fmSettings) {
        Map<String, Object> pluginSettings = fmSettings == null
                ? Map.of()
                : Map.of("freemarker", fmSettings);
        return new ProjectProfile("p", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "h");
    }

    private List<Artifact> extract(ProjectProfile profile) {
        FreeMarkerTemplateExtractor extractor = new FreeMarkerTemplateExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        return extractor.extract(projectRoot, profile, sink::add);
    }

    private List<Diagnostic> extractDiagnostics(ProjectProfile profile) {
        FreeMarkerTemplateExtractor extractor = new FreeMarkerTemplateExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        extractor.extract(projectRoot, profile, sink::add);
        return sink;
    }

    // Default parity: *.ftl is matched

    @Test
    void defaultParity_ftlFileIsMatched() throws IOException {
        createTemplate("webapp/WEB-INF/templates/hello.ftl", FTL_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(null));
        assertThat(artifacts.stream().filter(a -> "ftl.template".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void defaultParity_nonFtlFileIsNotMatched() throws IOException {
        createTemplate("webapp/WEB-INF/templates/hello.html", FTL_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(null));
        assertThat(artifacts.stream().filter(a -> "ftl.template".equals(a.kind()))).isEmpty();
    }

    // Override: filePatterns replaces the extension default

    @Test
    void override_filePatterns_indexesCustomExtension() throws IOException {
        createTemplate("webapp/WEB-INF/templates/hello.ftlh", FTL_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(Map.of("filePatterns", List.of("*.ftlh"))));
        assertThat(artifacts.stream().filter(a -> "ftl.template".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void override_filePatterns_defaultExtensionNoLongerMatched() throws IOException {
        createTemplate("webapp/WEB-INF/templates/hello.ftl", FTL_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(Map.of("filePatterns", List.of("*.ftlh"))));
        assertThat(artifacts.stream().filter(a -> "ftl.template".equals(a.kind()))).isEmpty();
    }

    // extensions + filePatterns coexistence: filePatterns wins (FR-006)

    @Test
    void filePatternsTakesPrecedenceOverExtensions() throws IOException {
        createTemplate("webapp/WEB-INF/templates/hello.ftlh", FTL_CONTENT);
        createTemplate("webapp/WEB-INF/templates/other.ftl", FTL_CONTENT);
        // filePatterns=*.ftlh, extensions=[.ftl] — filePatterns wins, so only *.ftlh matches
        List<Artifact> artifacts = extract(profileWithSettings(
                Map.of("filePatterns", List.of("*.ftlh"), "extensions", List.of(".ftl"))));
        long ftlhCount = artifacts.stream()
                .filter(a -> "ftl.template".equals(a.kind()))
                .filter(a -> a.sourceLocation().endsWith(".ftlh"))
                .count();
        long ftlCount = artifacts.stream()
                .filter(a -> "ftl.template".equals(a.kind()))
                .filter(a -> a.sourceLocation().endsWith(".ftl"))
                .count();
        assertThat(ftlhCount).isEqualTo(1L);
        assertThat(ftlCount).isEqualTo(0L);
    }

    @Test
    void bothFilePattersAndExtensionsSetEmitsRedundantSettingDiagnostic() throws IOException {
        createTemplate("webapp/WEB-INF/templates/hello.ftl", FTL_CONTENT);
        List<Diagnostic> diagnostics = extractDiagnostics(profileWithSettings(
                Map.of("filePatterns", List.of("*.ftl"), "extensions", List.of(".ftl"))));
        // Expect a redundant_setting diagnostic
        assertThat(diagnostics.stream()
                .filter(d -> d.code().contains("redundant_setting"))).isNotEmpty();
    }

    // extensions-only still works (no filePatterns configured)

    @Test
    void extensions_onlyStillWorksWithoutFilePatterns() throws IOException {
        createTemplate("webapp/WEB-INF/templates/hello.ftlh", FTL_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(Map.of("extensions", List.of(".ftlh"))));
        assertThat(artifacts.stream().filter(a -> "ftl.template".equals(a.kind()))).isNotEmpty();
    }

    // FR-020 (F-1): zero-match diagnostic — configured filePatterns matches nothing

    @Test
    void zeroMatch_explicitlyConfiguredFilePatterns_emitsNoRootsMatchDiagnostic() throws IOException {
        // Root exists with a .ftl file but configured pattern is *.ftlh (won't match)
        createTemplate("webapp/WEB-INF/templates/hello.ftl", FTL_CONTENT);
        List<Diagnostic> diagnostics = extractDiagnostics(profileWithSettings(
                Map.of("filePatterns", List.of("*.ftlh"))));
        assertThat(diagnostics.stream()
                .filter(d -> "freemarker.no_roots_match".equals(d.code())))
                .as("expected freemarker.no_roots_match when configured filePatterns matches zero files")
                .isNotEmpty();
        Diagnostic diag = diagnostics.stream()
                .filter(d -> "freemarker.no_roots_match".equals(d.code()))
                .findFirst().get();
        assertThat(diag.severity().name()).isEqualTo("WARN");
        assertThat(diag.details()).containsKey("configuredPatterns");
        assertThat(diag.details().get("key")).isEqualTo("pluginSettings.freemarker.filePatterns");
    }

    @Test
    void zeroMatch_defaultExtensions_emitsNoDiagnostic() throws IOException {
        // Root exists but no .ftl file — default extensions matching nothing must be SILENT
        createTemplate("webapp/WEB-INF/templates/hello.html", FTL_CONTENT);
        // No filePatterns configured — extensions default (*.ftl) matches nothing — MUST be silent
        List<Diagnostic> diagnostics = extractDiagnostics(profileWithSettings(null));
        assertThat(diagnostics.stream()
                .filter(d -> "freemarker.no_roots_match".equals(d.code())))
                .as("default pattern matching zero files must NOT emit no_roots_match")
                .isEmpty();
    }
}
