package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.PersistedGenerationManifest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Collectors;

public class PersistedGenerationManifestService {
    public void save(Path file, PersistedGenerationManifest manifest) {
        try {
            Files.createDirectories(file.getParent());
            Properties properties = new Properties();
            properties.setProperty("generationId", manifest.generationId());
            properties.setProperty("artifactIndexId", manifest.artifactIndexId());
            properties.setProperty("graphSnapshotId", manifest.graphSnapshotId());
            properties.setProperty("schemaVersion", manifest.schemaVersion());
            properties.setProperty("sourceFingerprint", manifest.sourceFingerprint());
            properties.setProperty("freshnessState", manifest.freshnessState().name());
            properties.setProperty("createdAt", manifest.createdAt().toString());
            properties.setProperty("pluginVersions", manifest.pluginVersions().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(entry -> entry.getKey() + "=" + entry.getValue())
                    .collect(Collectors.joining(",")));
            try (var writer = Files.newBufferedWriter(file)) {
                properties.store(writer, "effective retrieval generation manifest");
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to save generation manifest " + file, ex);
        }
    }

    public Optional<PersistedGenerationManifest> load(Path file) {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try (var reader = Files.newBufferedReader(file)) {
            Properties properties = new Properties();
            properties.load(reader);
            return Optional.of(new PersistedGenerationManifest(
                    properties.getProperty("generationId"),
                    properties.getProperty("artifactIndexId"),
                    properties.getProperty("graphSnapshotId"),
                    properties.getProperty("schemaVersion"),
                    parsePluginVersions(properties.getProperty("pluginVersions", "")),
                    properties.getProperty("sourceFingerprint"),
                    GenerationFreshnessState.valueOf(properties.getProperty("freshnessState")),
                    Instant.parse(properties.getProperty("createdAt"))));
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to load generation manifest " + file, ex);
        }
    }

    private Map<String, String> parsePluginVersions(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        return java.util.Arrays.stream(value.split(","))
                .map(entry -> entry.split("=", 2))
                .collect(Collectors.toMap(parts -> parts[0], parts -> parts.length == 2 ? parts[1] : ""));
    }
}
