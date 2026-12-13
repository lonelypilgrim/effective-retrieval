package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CompatibilityFingerprint;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T034, FR-001/FR-012/I2): a brand-new current-build index stamps the current fingerprint and
 * loads FRESH with ZERO compatibility diagnostics (positive control; guards against false-incompatible
 * regressions). ALSO the I2 producerBuild-tolerance: a same-build write→read where the producerBuild is the
 * deterministic reactor fallback round-trips COMPATIBLE — NO false INCOMPATIBLE from a producerBuild-only
 * delta (the verdict keys ONLY on the two version dimensions).
 */
class FreshBuildPositiveControlTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void freshCurrentBuildIndexLoadsFreshWithNoCompatibilityDiagnostic() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);

        RetrievalStatus status = IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root);

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.diagnostics()).noneMatch(
                d -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(d.code()));
        // The stamped fingerprint equals the current build's.
        assertThat(new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)).orElseThrow()
                .fingerprint()).isEqualTo(CompatibilityFingerprint.current());
    }

    @Test
    void producerBuildOnlyDeltaWithEqualVersionsRoundTripsCompatible() throws Exception {
        // Same version dimensions (engine "1", Lucene "10.4") but a DIFFERENT producerBuild → still
        // COMPATIBLE → FRESH (no false INCOMPATIBLE / SC-005 drift). This covers the reactor case where the
        // writer used the deterministic fallback id and a hypothetical reader sees a different packaged id.
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        CompatibilityFingerprint current = CompatibilityFingerprint.current();
        setProducerBuildOnly(root, current.engineIndexSchemaVersion(), current.luceneMajorMinor(),
                "a-totally-different-packaged-build");

        RetrievalStatus status = IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root);

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.diagnostics()).noneMatch(
                d -> IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(d.code()));
    }

    private void setProducerBuildOnly(Path root, String engine, String lucene, String producer)
            throws Exception {
        Path file = IndexingCoordinator.manifestPath(root);
        ObjectNode node = (ObjectNode) MAPPER.readTree(file.toFile());
        node.put("engineIndexSchemaVersion", engine);
        node.put("luceneMajorMinor", lucene);
        node.put("producerBuild", producer);
        Files.writeString(file, MAPPER.writeValueAsString(node));
    }
}
