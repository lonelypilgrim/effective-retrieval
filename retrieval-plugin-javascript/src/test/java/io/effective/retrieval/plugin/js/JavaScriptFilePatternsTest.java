package io.effective.retrieval.plugin.js;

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
 * Feature 100 US1 — javascript filePatterns:
 * default family *.js,*.mjs,... parity; override; extensions coexistence + precedence + redundancy diagnostic.
 */
class JavaScriptFilePatternsTest {

    private static final String JS_CONTENT = "function hello() { return 'world'; }";

    @TempDir
    Path projectRoot;

    private Path createFile(String relPath, String content) throws IOException {
        Path file = projectRoot.resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private ProjectProfile profileWithSettings(Map<String, Object> jsSettings) {
        Map<String, Object> pluginSettings = jsSettings == null
                ? Map.of()
                : Map.of("javascript", jsSettings);
        return new ProjectProfile("p", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "h");
    }

    private List<Artifact> extract(ProjectProfile profile) {
        JavaScriptFileExtractor extractor = new JavaScriptFileExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        return extractor.extract(projectRoot, profile, sink::add);
    }

    private List<Diagnostic> extractDiagnostics(ProjectProfile profile) {
        JavaScriptFileExtractor extractor = new JavaScriptFileExtractor();
        List<Diagnostic> sink = new ArrayList<>();
        extractor.extract(projectRoot, profile, sink::add);
        return sink;
    }

    // Default family parity

    @Test
    void defaultParity_jsFileIsMatched() throws IOException {
        createFile("src/main/webapp/app.js", JS_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(null));
        assertThat(artifacts.stream().filter(a -> "js.file".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void defaultParity_tsFileIsMatched() throws IOException {
        createFile("src/main/webapp/app.ts", JS_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(null));
        assertThat(artifacts.stream().filter(a -> "js.file".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void defaultParity_mjsFileIsMatched() throws IOException {
        createFile("src/main/webapp/app.mjs", JS_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(null));
        assertThat(artifacts.stream().filter(a -> "js.file".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void defaultParity_nonJsExtensionNotMatched() throws IOException {
        createFile("src/main/webapp/app.java", JS_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(null));
        assertThat(artifacts.stream().filter(a -> "js.file".equals(a.kind()))).isEmpty();
    }

    // Override: filePatterns replaces the extension default

    @Test
    void override_customExtensionIsMatched() throws IOException {
        createFile("src/main/webapp/app.es", JS_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(Map.of("filePatterns", List.of("*.es"))));
        assertThat(artifacts.stream().filter(a -> "js.file".equals(a.kind()))).isNotEmpty();
    }

    @Test
    void override_defaultExtensionNoLongerMatchedWhenOverrideSet() throws IOException {
        createFile("src/main/webapp/app.js", JS_CONTENT);
        List<Artifact> artifacts = extract(profileWithSettings(Map.of("filePatterns", List.of("*.es"))));
        assertThat(artifacts.stream().filter(a -> "js.file".equals(a.kind()))).isEmpty();
    }

    // extensions + filePatterns coexistence: filePatterns wins

    @Test
    void filePatternsTakesPrecedenceOverExtensions() throws IOException {
        createFile("src/main/webapp/app.es", JS_CONTENT);
        createFile("src/main/webapp/other.js", JS_CONTENT);
        // filePatterns=*.es, extensions=[.js] — filePatterns wins
        List<Artifact> artifacts = extract(profileWithSettings(
                Map.of("filePatterns", List.of("*.es"), "extensions", List.of(".js"))));
        long esCount = artifacts.stream()
                .filter(a -> "js.file".equals(a.kind()))
                .filter(a -> a.sourceLocation().endsWith(".es"))
                .count();
        long jsCount = artifacts.stream()
                .filter(a -> "js.file".equals(a.kind()))
                .filter(a -> a.sourceLocation().endsWith(".js"))
                .count();
        assertThat(esCount).isEqualTo(1L);
        assertThat(jsCount).isEqualTo(0L);
    }

    @Test
    void bothFilePattersAndExtensionsSetEmitsRedundantSettingDiagnostic() throws IOException {
        createFile("src/main/webapp/app.js", JS_CONTENT);
        List<Diagnostic> diagnostics = extractDiagnostics(profileWithSettings(
                Map.of("filePatterns", List.of("*.js"), "extensions", List.of(".js"))));
        assertThat(diagnostics.stream()
                .filter(d -> d.code().contains("redundant_setting"))).isNotEmpty();
    }

    // FR-020 (F-1): zero-match diagnostic for EXPLICITLY configured filePatterns

    @Test
    void zeroMatch_explicitlyConfiguredFilePatterns_emitsNoRootsMatchDiagnostic() throws IOException {
        // Root exists with a .js file but configured pattern is *.es (won't match)
        createFile("src/main/webapp/app.js", JS_CONTENT);
        List<Diagnostic> diagnostics = extractDiagnostics(profileWithSettings(
                Map.of("filePatterns", List.of("*.es"))));
        assertThat(diagnostics.stream()
                .filter(d -> "javascript.no_roots_match".equals(d.code())))
                .as("expected javascript.no_roots_match when configured filePatterns matches zero files")
                .isNotEmpty();
        Diagnostic diag = diagnostics.stream()
                .filter(d -> "javascript.no_roots_match".equals(d.code()))
                .findFirst().get();
        assertThat(diag.severity().name()).isEqualTo("WARN");
        assertThat(diag.details()).containsKey("configuredPatterns");
        assertThat(diag.details().get("key")).isEqualTo("pluginSettings.javascript.filePatterns");
    }

    @Test
    void zeroMatch_defaultExtensions_emitsNoDiagnostic() throws IOException {
        // Root exists but no JS/TS file — a plain .java file only; default extensions matching nothing is SILENT
        createFile("src/main/webapp/app.java", JS_CONTENT);
        // No filePatterns configured — extensions default matching nothing must be SILENT
        List<Diagnostic> diagnostics = extractDiagnostics(profileWithSettings(null));
        assertThat(diagnostics.stream()
                .filter(d -> "javascript.no_roots_match".equals(d.code())))
                .as("default pattern matching zero files must NOT emit no_roots_match")
                .isEmpty();
    }
}
