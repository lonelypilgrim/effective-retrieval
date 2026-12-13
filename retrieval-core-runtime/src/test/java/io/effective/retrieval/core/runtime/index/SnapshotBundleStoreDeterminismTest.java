package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T011: two exports of the same generation produce byte-identical gzip graph member
 * and equal bundle-manifest generationId/profileHash; Lucene member is NOT required
 * to be byte-identical across runs (research.md §3).
 */
class SnapshotBundleStoreDeterminismTest {

    @TempDir
    Path projectRoot;

    @TempDir
    Path exportDir;

    @Test
    void twoExportsSameGenerationYieldByteIdenticalGraphMember() throws Exception {
        buildIndex();

        Path bundle1 = exportDir.resolve("snap1.bundle");
        Path bundle2 = exportDir.resolve("snap2.bundle");
        SnapshotBundleStore store = new SnapshotBundleStore();
        store.export(IndexingCoordinator.workspacePath(projectRoot), bundle1, "ph-1");
        store.export(IndexingCoordinator.workspacePath(projectRoot), bundle2, "ph-1");

        byte[] graph1 = extractMember(bundle1, "graph-snapshot.json");
        byte[] graph2 = extractMember(bundle2, "graph-snapshot.json");
        assertThat(graph1).isEqualTo(graph2);
    }

    @Test
    void twoExportsSameGenerationYieldEqualBundleManifestGenerationAndProfileHash() throws Exception {
        buildIndex();
        SnapshotBundleStore store = new SnapshotBundleStore();

        Path bundle1 = exportDir.resolve("snap1.bundle");
        Path bundle2 = exportDir.resolve("snap2.bundle");
        store.export(IndexingCoordinator.workspacePath(projectRoot), bundle1, "ph-same");
        store.export(IndexingCoordinator.workspacePath(projectRoot), bundle2, "ph-same");

        BundleManifest m1 = SnapshotBundleStoreExportTest.readBundleManifest(bundle1);
        BundleManifest m2 = SnapshotBundleStoreExportTest.readBundleManifest(bundle2);
        assertThat(m1.generationId()).isEqualTo(m2.generationId());
        assertThat(m1.profileHash()).isEqualTo(m2.profileHash());
    }

    @Test
    void twoExportsDifferentProfileHashesYieldDifferentBundleManifestProfileHash_T_I5a() throws Exception {
        // T-I5a: export-time profileHash is recomputed each export (FR-018)
        buildIndex();
        SnapshotBundleStore store = new SnapshotBundleStore();

        Path bundle1 = exportDir.resolve("snap1.bundle");
        Path bundle2 = exportDir.resolve("snap2.bundle");
        store.export(IndexingCoordinator.workspacePath(projectRoot), bundle1, "profile-P1");
        store.export(IndexingCoordinator.workspacePath(projectRoot), bundle2, "profile-P2");

        BundleManifest m1 = SnapshotBundleStoreExportTest.readBundleManifest(bundle1);
        BundleManifest m2 = SnapshotBundleStoreExportTest.readBundleManifest(bundle2);
        assertThat(m1.generationId()).isEqualTo(m2.generationId()); // same index gen
        assertThat(m1.profileHash()).isEqualTo("profile-P1");
        assertThat(m2.profileHash()).isEqualTo("profile-P2");
        assertThat(m1.profileHash()).isNotEqualTo(m2.profileHash());
    }

    // --- helpers ---

    private void buildIndex() throws Exception {
        Files.writeString(projectRoot.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
        RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(projectRoot).indexProject(projectRoot);
    }

    static byte[] extractMember(Path bundle, String memberName) throws IOException {
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(bundle))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (memberName.equals(entry.getName())) {
                    return zis.readAllBytes();
                }
                zis.closeEntry();
            }
        }
        throw new AssertionError("Member not found: " + memberName);
    }
}
