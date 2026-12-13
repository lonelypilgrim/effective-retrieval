package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.PersistedGenerationManifest;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class PersistedGenerationManifestServiceTest {
    @TempDir
    Path tempDir;

    @Test
    void savesAndLoadsFreshGenerationManifest() {
        PersistedGenerationManifest manifest = new PersistedGenerationManifest("gen-1", "artifacts-1", "graph-1",
                "graph-snapshot.v1", Map.of("java-source", "0.1.0"), "sha256:abc",
                GenerationFreshnessState.CURRENT, Instant.parse("2026-05-16T00:00:00Z"));
        Path file = tempDir.resolve("generation.properties");

        PersistedGenerationManifestService service = new PersistedGenerationManifestService();
        service.save(file, manifest);

        assertThat(service.load(file)).contains(manifest);
    }
}
