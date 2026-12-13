package io.effective.retrieval.plugin.properties;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 100 FR-020 — properties filePatterns zero-match diagnostic:
 * filePatterns is LOCKED to *.properties in v1 (not user-overridable, C-1).
 * (a) When operator explicitly configures pluginSettings.properties.filePatterns AND
 *     the scanned roots contain zero .properties files → emit properties.no_roots_match WARN.
 * (b) When no filePatterns is configured (default) and zero .properties files found → SILENT.
 */
class PropertiesFilePatternsTest {

    @TempDir
    Path projectRoot;

    private ExtractionContext contextWithFilePatterns(List<String> patterns) {
        Map<String, Object> propertiesSettings = patterns == null
                ? Map.of()
                : Map.of("filePatterns", patterns);
        Map<String, Object> pluginSettings = propertiesSettings.isEmpty()
                ? Map.of()
                : Map.of("properties", propertiesSettings);
        ProjectProfile profile = new ProjectProfile("p", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "h");
        ArtifactLookup lookup = query -> { throw new AssertionError("Artifact lookup not expected"); };
        return new ExtractionContext(profile, lookup);
    }

    private List<Diagnostic> extractDiagnostics(ExtractionContext context) {
        new PropertiesArtifactExtractor().extract(projectRoot, context);
        return context.diagnostics();
    }

    private void createDir(String relPath) throws IOException {
        Files.createDirectories(projectRoot.resolve(relPath));
    }

    private void writeFile(String relPath, String content) throws IOException {
        Path file = projectRoot.resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    // (a) FR-020: operator explicitly configures filePatterns + zero .properties files found → WARN

    @Test
    void zeroMatch_explicitlyConfiguredFilePatterns_emitsNoRootsMatchDiagnostic() throws IOException {
        // Root exists but contains NO .properties files (only a .xml file)
        writeFile("src/main/resources/config.xml", "<config/>");
        // Configure filePatterns explicitly (even though LOCKED in v1 — declared for discoverability)
        ExtractionContext context = contextWithFilePatterns(List.of("*.nonexistent"));
        List<Diagnostic> diagnostics = extractDiagnostics(context);
        assertThat(diagnostics.stream()
                .filter(d -> "properties.no_roots_match".equals(d.code())))
                .as("expected properties.no_roots_match when filePatterns explicitly configured "
                        + "and zero .properties files found")
                .isNotEmpty();
        Diagnostic diag = diagnostics.stream()
                .filter(d -> "properties.no_roots_match".equals(d.code()))
                .findFirst().get();
        assertThat(diag.severity().name()).isEqualTo("WARN");
        assertThat(diag.details()).containsKey("configuredPatterns");
        assertThat(diag.details().get("key")).isEqualTo("pluginSettings.properties.filePatterns");
    }

    // (b) Default: no filePatterns configured + zero .properties files → SILENT

    @Test
    void zeroMatch_defaultFilePatterns_emitsNoDiagnostic() throws IOException {
        // Root exists but contains NO .properties files (only a .xml file)
        writeFile("src/main/resources/config.xml", "<config/>");
        // No filePatterns configured — default matching nothing must be SILENT
        ExtractionContext context = contextWithFilePatterns(null);
        List<Diagnostic> diagnostics = extractDiagnostics(context);
        assertThat(diagnostics.stream()
                .filter(d -> "properties.no_roots_match".equals(d.code())))
                .as("default filePatterns matching zero files must NOT emit no_roots_match")
                .isEmpty();
    }
}
