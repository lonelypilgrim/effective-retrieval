package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T013, FR-001): the three additive fingerprint fields serialize→deserialize via
 * {@link IndexingManifestStore} EXACTLY; an older manifest missing the keys → {@code fingerprint() == null};
 * a partial fingerprint → {@code fingerprint() == null} (no half-COMPATIBLE).
 */
class IndexingManifestFingerprintTest {
    @TempDir
    Path tempDir;

    @Test
    void roundTripsAllThreeFingerprintFieldsExactly() {
        Path file = tempDir.resolve(".effective-retrieval/index-manifest.json");
        IndexingManifest manifest = new IndexingManifest("gen-fp", 1, Map.of("java.class", 1),
                List.of(), List.of(), List.of(), "2026-06-09T00:00:00Z", Map.of(), Map.of(),
                0, Map.of(), List.of(), 0L, 0, Map.of(), "1", "10.4", "effective-retrieval/1");
        IndexingManifestStore store = new IndexingManifestStore();

        store.save(file, manifest);
        IndexingManifest loaded = store.load(file).orElseThrow();

        assertThat(loaded.engineIndexSchemaVersion()).isEqualTo("1");
        assertThat(loaded.luceneMajorMinor()).isEqualTo("10.4");
        assertThat(loaded.producerBuild()).isEqualTo("effective-retrieval/1");
        assertThat(loaded.fingerprint())
                .isEqualTo(new CompatibilityFingerprint("1", "10.4", "effective-retrieval/1"));
    }

    @Test
    void olderManifestMissingFingerprintKeysYieldsNullFingerprint() throws Exception {
        Path file = tempDir.resolve("index-manifest.json");
        Files.writeString(file, """
                {
                  "generationId": "generation-legacy",
                  "artifactCount": 0,
                  "kindCounts": {},
                  "pluginStatuses": [],
                  "diagnostics": [],
                  "completedAt": "2026-05-17T02:00:00Z",
                  "rootOriginCounts": {},
                  "profileRoots": {}
                }
                """);
        IndexingManifest loaded = new IndexingManifestStore().load(file).orElseThrow();

        assertThat(loaded.engineIndexSchemaVersion()).isNull();
        assertThat(loaded.luceneMajorMinor()).isNull();
        assertThat(loaded.producerBuild()).isNull();
        assertThat(loaded.fingerprint()).isNull();
    }

    @Test
    void partialFingerprintManifestYieldsNullFingerprint() throws Exception {
        Path file = tempDir.resolve("index-manifest.json");
        Files.writeString(file, """
                {
                  "generationId": "generation-partial",
                  "artifactCount": 0,
                  "kindCounts": {},
                  "pluginStatuses": [],
                  "diagnostics": [],
                  "completedAt": "2026-05-17T02:00:00Z",
                  "rootOriginCounts": {},
                  "profileRoots": {},
                  "engineIndexSchemaVersion": "1"
                }
                """);
        IndexingManifest loaded = new IndexingManifestStore().load(file).orElseThrow();

        assertThat(loaded.fingerprint()).isNull();
    }
}
