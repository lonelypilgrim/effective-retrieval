package io.effective.retrieval.core.api.model;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PersistedGenerationManifestTest {
    @Test
    void detectsCoherentArtifactAndGraphGenerationPair() {
        PersistedGenerationManifest manifest = new PersistedGenerationManifest("gen-1", "artifacts-1", "graph-1",
                "graph-snapshot.v1", Map.of("java-source", "0.1.0"), "fingerprint",
                GenerationFreshnessState.CURRENT, Instant.parse("2026-05-16T00:00:00Z"));

        assertThat(manifest.coherentWith("artifacts-1", "graph-1")).isTrue();
        assertThat(manifest.coherentWith("artifacts-1", "graph-2")).isFalse();
        assertThat(manifest.pluginVersions()).containsEntry("java-source", "0.1.0");
    }
}
