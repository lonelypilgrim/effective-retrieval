package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 294 (T005/SC-010) — byte-identical redaction characterization oracle for the
 * {@link PropertiesArtifactExtractor} refactor to {@link SecretValueRedactor}.
 */
class PropertiesRedactionCharacterizationTest {

    @Test
    void redactionConstantsAndDefaultPatterns(@TempDir Path project) throws IOException {
        assertThat(PropertiesArtifactExtractor.REDACTED).isEqualTo("[REDACTED]");
        assertThat(PropertiesArtifactExtractor.MAX_VALUE_LENGTH).isEqualTo(2000);
        assertThat(SecretValueRedactor.DEFAULT_REDACT_KEY_PATTERNS).containsExactly(
                "password", "passwd", "secret", "token", "api[._-]?key", "credential");
    }

    @Test
    void boundaryKeeps2000Truncates2001(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/boundary.properties",
                "short=" + "a".repeat(2000) + "\nlong=" + "b".repeat(2001) + "\n");
        var artifacts = new PropertiesArtifactExtractor().extract(project, context(project));
        assertThat(artifacts.get(0).fields().get("value")).asString().hasSize(2000);
        assertThat(artifacts.get(1).fields().get("value")).asString().hasSize(2000);
    }

    @Test
    void nonEmptyOverrideReplacesDefaults(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/custom.properties", "password=secret\npin=123\n");
        ExtractionContext context = context(project, Map.of("redactKeyPatterns", List.of("pin")));
        var artifacts = new PropertiesArtifactExtractor().extract(project, context);
        assertThat(artifacts.get(0).fields()).containsEntry("value", "secret");
        assertThat(artifacts.get(1).fields()).containsEntry("value", "[REDACTED]");
    }

    @Test
    void emptyOrAllInvalidOverrideRevertsToDefaults(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/secure.properties", "password=secret\n");
        ExtractionContext empty = context(project, Map.of("redactKeyPatterns", List.of()));
        assertThat(new PropertiesArtifactExtractor().extract(project, empty).get(0).fields())
                .containsEntry("value", "[REDACTED]");
        ExtractionContext invalid = context(project, Map.of("redactKeyPatterns", List.of("(bad")));
        assertThat(new PropertiesArtifactExtractor().extract(project, invalid).get(0).fields())
                .containsEntry("value", "[REDACTED]");
    }

    private static ExtractionContext context(Path project) {
        return context(project, Map.of());
    }

    private static ExtractionContext context(Path project, Map<String, Object> propertiesSettings) {
        Map<String, Object> pluginSettings = Map.of("properties", propertiesSettings);
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), pluginSettings,
                List.of(), Map.of(), "profile-hash");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new ExtractionContext(profile, lookup);
    }

    private static void write(Path project, String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
