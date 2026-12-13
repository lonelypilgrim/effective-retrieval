package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.PluginConfigValidator;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Feature 490 (T019, FR-019, research R7): {@code pluginSettings.java-source.referencesType} read the way an index
 * reads it — a {@code retrieval-profile.yml} through the real {@link ProjectProfileLoader}, whose YAML may hand the
 * switch over as a Boolean or a string. For each spelling: the effective value, the exact malformed diagnostic (or
 * none), the plugin's index fingerprint, and that the key is never reported as unknown.
 *
 * <p>In {@code retrieval-tests} because the loader lives in core-runtime, which java-source must not depend on;
 * in this package (like {@code LexicalGateParityTest}) to read the package-visible settings.
 */
class ReferencesTypeSettingTest {

    private final JavaSourceRetrievalPlugin plugin = new JavaSourceRetrievalPlugin();

    @ParameterizedTest(name = "[{index}] {0}")
    // Backtick quoting, so a YAML single-quoted string reaches the loader as written.
    @CsvSource(delimiter = '|', quoteCharacter = '`', nullValues = "NONE", value = {
            // yaml value  | effective | malformed message (NONE = no diagnostic)
            "on            | true      | NONE",
            "'on'          | true      | NONE",
            "\"ON\"        | true      | NONE",
            "ON            | true      | NONE",
            "true          | true      | NONE",
            "' True '      | true      | NONE",
            "off           | false     | NONE",
            "'off'         | false     | NONE",
            "false         | false     | NONE",
            "ABSENT        | true      | NONE", // feature 492 (T051): on by default
            // The loader's YAML is 1.1: a bare yes is already Boolean true, so the plugin cannot see it as malformed.
            "yes           | true      | NONE",
            "'yes'         | false     | pluginSettings.java-source.referencesType must be on, off, true or false; observed: \"yes\"",
            "1             | false     | pluginSettings.java-source.referencesType must be on, off, true or false; observed: Integer",
            "[on]          | false     | pluginSettings.java-source.referencesType must be on, off, true or false; observed: List",
    })
    void theSwitchReadsEverySpellingTheLoaderDelivers(String yamlValue, boolean effective, String malformed,
            @TempDir Path project) throws Exception {
        String body = yamlValue.equals("ABSENT") ? "    symbolSolver: false\n" : "    referencesType: " + yamlValue + "\n";
        Files.writeString(project.resolve("retrieval-profile.yml"), "pluginSettings:\n  java-source:\n" + body);
        List<Diagnostic> loaderDiagnostics = new ArrayList<>();
        Map<String, Object> pluginSettings = new ProjectProfileLoader().loadPluginSettings(project, loaderDiagnostics);
        // The loader reports an INFO profile.settings_loaded; only a WARN or ERROR would mean it mangled the value.
        assertThat(loaderDiagnostics).noneMatch(diagnostic -> diagnostic.severity() != DiagnosticSeverity.INFO);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "gen");

        List<Diagnostic> diagnostics = new ArrayList<>();
        assertThat(JavaSourceSettings.from(profile, diagnostics::add).referencesType()).isEqualTo(effective);
        if (malformed == null) {
            assertThat(diagnostics).isEmpty();
        } else {
            assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
                assertThat(diagnostic.code()).isEqualTo("java-source.malformed_settings");
                assertThat(diagnostic.message()).isEqualTo(malformed);
                assertThat(diagnostic.recommendedAction()).isEqualTo(
                        "Set pluginSettings.java-source.referencesType to on or off; falling back to off.");
            });
        }
        // Feature 492 (research R6): the on fingerprint names the type-level sources.
        assertThat(plugin.indexInputFingerprint(profile)).isEqualTo(
                effective ? "referencesType=on;sources=type" : "");

        @SuppressWarnings("unchecked")
        Map<String, Object> javaSource = (Map<String, Object>) pluginSettings.get("java-source");
        List<Diagnostic> validation = new ArrayList<>();
        PluginConfigValidator.validate("java-source", plugin.descriptor(), javaSource, validation::add);
        assertThat(validation).filteredOn(diagnostic -> diagnostic.code().equals("java-source.unknown_setting"))
                .extracting(diagnostic -> diagnostic.details().get("unknownKey")).doesNotContain("referencesType");
    }
}
