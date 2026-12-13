package io.effective.retrieval.core.runtime.profile;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader.LoadedProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 098 — loadProfile reads top-level sourceRoots/include/exclude with bounded diagnostics. */
class ProjectProfileLoaderProfileTest {

    private final ProjectProfileLoader loader = new ProjectProfileLoader();

    @TempDir
    Path tempDir;

    private void writeProfile(String yaml) throws IOException {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), yaml);
    }

    @Test
    void missingFileYieldsEmptyDefaultsAndNoDiagnostics() {
        List<Diagnostic> sink = new ArrayList<>();

        LoadedProfile profile = loader.loadProfile(tempDir, sink);

        assertThat(profile.pluginSettings()).isEmpty();
        assertThat(profile.sourceRoots()).isEmpty();
        assertThat(profile.includePatterns()).isEmpty();
        assertThat(profile.excludePatterns()).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void parsesAllTopLevelKeys() throws IOException {
        writeProfile("""
                sourceRoots:
                  java.source: [ backend/src/main/java ]
                  resource.main: [ backend/src/main/resources ]
                include:
                  - "**/*.java"
                exclude:
                  - "**/generated/**"
                pluginSettings:
                  freemarker:
                    extensions: [ ".ftl" ]
                """);
        List<Diagnostic> sink = new ArrayList<>();

        LoadedProfile profile = loader.loadProfile(tempDir, sink);

        assertThat(profile.sourceRoots())
                .containsEntry("java.source", List.of("backend/src/main/java"))
                .containsEntry("resource.main", List.of("backend/src/main/resources"));
        assertThat(profile.includePatterns()).containsExactly("**/*.java");
        assertThat(profile.excludePatterns()).containsExactly("**/generated/**");
        assertThat(profile.pluginSettings()).containsKey("freemarker");
        // Only the settings_loaded INFO; nothing malformed.
        assertThat(sink).extracting(Diagnostic::code).containsExactly("profile.settings_loaded");
    }

    @Test
    void sourceRootsNotAMapEmitsSettingsMalformedAndIsIgnored() throws IOException {
        writeProfile("sourceRoots: not-a-map\n");
        List<Diagnostic> sink = new ArrayList<>();

        LoadedProfile profile = loader.loadProfile(tempDir, sink);

        assertThat(profile.sourceRoots()).isEmpty();
        assertThat(sink).hasSize(1);
        assertThat(sink.getFirst().code()).isEqualTo(ProfileDiagnosticCodes.SETTINGS_MALFORMED);
        assertThat(sink.getFirst().severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(sink.getFirst().recommendedAction()).contains("sourceRoots");
    }

    @Test
    void unknownRootKindEmitsUnknownRootKindAndKeepsKnownKinds() throws IOException {
        writeProfile("""
                sourceRoots:
                  java.source: [ src/main/java ]
                  made.up.kind: [ somewhere ]
                """);
        List<Diagnostic> sink = new ArrayList<>();

        LoadedProfile profile = loader.loadProfile(tempDir, sink);

        assertThat(profile.sourceRoots()).containsOnlyKeys("java.source");
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.getFirst();
        assertThat(d.code()).isEqualTo(ProfileDiagnosticCodes.UNKNOWN_ROOT_KIND);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.message()).contains("made.up.kind");
    }

    @Test
    void includeNotAListEmitsSettingsMalformedAndIsIgnored() throws IOException {
        writeProfile("include: just-a-scalar\n");
        List<Diagnostic> sink = new ArrayList<>();

        LoadedProfile profile = loader.loadProfile(tempDir, sink);

        assertThat(profile.includePatterns()).isEmpty();
        assertThat(sink).hasSize(1);
        assertThat(sink.getFirst().code()).isEqualTo(ProfileDiagnosticCodes.SETTINGS_MALFORMED);
        assertThat(sink.getFirst().recommendedAction()).contains("include");
    }

    @Test
    void parentDirectoryTraversalInPathIsRejectedAndDropped() throws IOException {
        writeProfile("""
                sourceRoots:
                  java.source: [ "../escape", "src/main/java" ]
                exclude:
                  - "../../etc/**"
                  - "**/generated/**"
                """);
        List<Diagnostic> sink = new ArrayList<>();

        LoadedProfile profile = loader.loadProfile(tempDir, sink);

        // The ".." path is dropped; the safe path remains.
        assertThat(profile.sourceRoots()).containsEntry("java.source", List.of("src/main/java"));
        assertThat(profile.excludePatterns()).containsExactly("**/generated/**");
        assertThat(sink).extracting(Diagnostic::code)
                .containsOnly(ProfileDiagnosticCodes.SETTINGS_MALFORMED);
        assertThat(sink).hasSize(2);
        assertThat(sink).allSatisfy(d -> assertThat(d.recommendedAction()).contains(".."));
    }

    @Test
    void leadingSlashGlobIsDiagnosedNotSilentlyDropped() throws IOException {
        writeProfile("""
                exclude:
                  - "/generated/**"
                """);
        List<Diagnostic> sink = new ArrayList<>();

        LoadedProfile profile = loader.loadProfile(tempDir, sink);

        // Diagnosed (not silent); kept so the operator sees why it has no effect.
        assertThat(profile.excludePatterns()).containsExactly("/generated/**");
        assertThat(sink).hasSize(1);
        Diagnostic d = sink.getFirst();
        assertThat(d.code()).isEqualTo(ProfileDiagnosticCodes.SETTINGS_MALFORMED);
        assertThat(d.recommendedAction()).contains("leading");
    }

    @Test
    void loadPluginSettingsDelegatesAndStaysBackCompatible() throws IOException {
        writeProfile("""
                pluginSettings:
                  sql-schema:
                    roots: [ db ]
                exclude:
                  - "**/generated/**"
                """);
        List<Diagnostic> sink = new ArrayList<>();

        // loadPluginSettings only surfaces pluginSettings, but parses the whole file once.
        assertThat(loader.loadPluginSettings(tempDir, sink)).containsOnlyKeys("sql-schema");
        assertThat(sink).extracting(Diagnostic::code).contains("profile.settings_loaded");
    }
}
