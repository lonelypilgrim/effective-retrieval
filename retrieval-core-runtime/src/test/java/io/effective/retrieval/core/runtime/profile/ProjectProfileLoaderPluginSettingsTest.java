package io.effective.retrieval.core.runtime.profile;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectProfileLoaderPluginSettingsTest {

    private final ProjectProfileLoader loader = new ProjectProfileLoader();

    @TempDir
    Path tempDir;

    private Path fixture(String name) {
        try {
            return Path.of(Objects.requireNonNull(
                    getClass().getResource("/fixtures/profile/" + name)).toURI());
        } catch (java.net.URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void loadsPluginSettingsFromValidYaml() throws Exception {
        Path root = tempDir;
        Files.copy(fixture("valid-settings.yml"), root.resolve("retrieval-profile.yml"));
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, Object> settings = loader.loadPluginSettings(root, diagnostics);

        assertThat(settings).containsOnlyKeys("sql-schema", "spring-beans");
        assertThat(diagnostics).hasSize(1);
        Diagnostic d = diagnostics.getFirst();
        assertThat(d.code()).isEqualTo("profile.settings_loaded");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("retrieval-core-runtime");
        assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
        assertThat(d.message()).isEqualTo("Loaded plugin settings from retrieval-profile.yml: sql-schema, spring-beans");
    }

    @Test
    void returnsEmptyMapWhenFileAbsent() {
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, Object> settings = loader.loadPluginSettings(tempDir, diagnostics);

        assertThat(settings).isEmpty();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void returnsEmptyMapWhenFileHasNoPluginSettingsKey() throws Exception {
        Path root = tempDir;
        Files.copy(fixture("no-pluginsettings.yml"), root.resolve("retrieval-profile.yml"));
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, Object> settings = loader.loadPluginSettings(root, diagnostics);

        assertThat(settings).isEmpty();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void returnsEmptyMapWhenPluginSettingsIsNull() throws Exception {
        Path root = tempDir;
        Files.copy(fixture("null-pluginsettings.yml"), root.resolve("retrieval-profile.yml"));
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, Object> settings = loader.loadPluginSettings(root, diagnostics);

        assertThat(settings).isEmpty();
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void returnsEmptyMapAndWarnsOnInvalidYaml() throws Exception {
        Path root = tempDir;
        Files.copy(fixture("invalid-yaml.yml"), root.resolve("retrieval-profile.yml"));
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, Object> settings = loader.loadPluginSettings(root, diagnostics);

        assertThat(settings).isEmpty();
        assertThat(diagnostics).hasSize(1);
        Diagnostic d = diagnostics.getFirst();
        assertThat(d.code()).isEqualTo("profile.settings_malformed");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo("retrieval-core-runtime");
        assertThat(d.recommendedAction())
                .isEqualTo("retrieval-profile.yml contains invalid YAML syntax; correct the file and re-index");
    }

    @Test
    void returnsEmptyMapAndWarnsWhenPluginSettingsIsNotAMapping() throws Exception {
        Path root = tempDir;
        Files.copy(fixture("non-mapping-settings.yml"), root.resolve("retrieval-profile.yml"));
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, Object> settings = loader.loadPluginSettings(root, diagnostics);

        assertThat(settings).isEmpty();
        assertThat(diagnostics).hasSize(1);
        Diagnostic d = diagnostics.getFirst();
        assertThat(d.code()).isEqualTo("profile.settings_malformed");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        // prefix-only: the fixture produces "String" but the exact type is not the behavior under test;
        // the list variant pins the exact type ("ArrayList") as its own assertion
        assertThat(d.recommendedAction())
                .startsWith("pluginSettings must be a YAML mapping (key: value pairs); found:");
    }

    @Test
    void returnsEmptyMapAndWarnsWhenPluginSettingsIsAList() throws Exception {
        Path root = tempDir;
        Files.copy(fixture("list-settings.yml"), root.resolve("retrieval-profile.yml"));
        List<Diagnostic> diagnostics = new ArrayList<>();

        Map<String, Object> settings = loader.loadPluginSettings(root, diagnostics);

        assertThat(settings).isEmpty();
        assertThat(diagnostics).hasSize(1);
        Diagnostic d = diagnostics.getFirst();
        assertThat(d.code()).isEqualTo("profile.settings_malformed");
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.recommendedAction())
                .startsWith("pluginSettings must be a YAML mapping (key: value pairs); found: ArrayList");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void returnsEmptyMapAndWarnsWhenFileIsUnreadable() throws IOException {
        Path profileFile = tempDir.resolve("retrieval-profile.yml");
        Files.writeString(profileFile, "pluginSettings:\n  key: value\n");
        profileFile.toFile().setReadable(false);
        List<Diagnostic> diagnostics = new ArrayList<>();

        try {
            Map<String, Object> settings = loader.loadPluginSettings(tempDir, diagnostics);

            assertThat(settings).isEmpty();
            assertThat(diagnostics).hasSize(1);
            Diagnostic d = diagnostics.getFirst();
            assertThat(d.code()).isEqualTo("profile.settings_malformed");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.recommendedAction())
                    .isEqualTo("retrieval-profile.yml cannot be read; check file permissions and re-index");
        } finally {
            profileFile.toFile().setReadable(true);
        }
    }
}
