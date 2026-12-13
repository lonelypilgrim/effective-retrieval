package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T010: export an indexed fixture workspace → a single bundle file at the target path;
 * bundle-manifest fields are exact; write.lock is EXCLUDED from the Lucene member (FR-017/T-I3a).
 */
class SnapshotBundleStoreExportTest {

    @TempDir
    Path projectRoot;

    @TempDir
    Path exportDir;

    @Test
    void exportProducesABundleAtTargetPath() throws Exception {
        indexFixture();
        Path bundle = exportDir.resolve("test.bundle");
        SnapshotBundleStore store = new SnapshotBundleStore();
        store.export(IndexingCoordinator.workspacePath(projectRoot), bundle, "profile-hash-test");
        assertThat(bundle).exists();
        assertThat(Files.size(bundle)).isGreaterThan(0);
    }

    @Test
    void exportedBundleContainsRequiredMembers() throws Exception {
        indexFixture();
        Path bundle = exportDir.resolve("test.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), bundle, "ph");

        List<String> entries = listEntryNames(bundle);
        assertThat(entries).contains(BundleManifest.ENTRY_NAME);
        assertThat(entries).contains("index-manifest.json");
        assertThat(entries).contains("graph-snapshot.json");
        // At least one Lucene segment file
        assertThat(entries).anyMatch(e -> e.startsWith("lucene/artifacts/"));
    }

    @Test
    void bundleManifestFieldsAreExact() throws Exception {
        indexFixture();
        Path bundle = exportDir.resolve("test.bundle");
        String profileHash = "my-profile-hash";
        SnapshotBundleStore store = new SnapshotBundleStore();
        store.export(IndexingCoordinator.workspacePath(projectRoot), bundle, profileHash);

        BundleManifest manifest = readBundleManifest(bundle);
        assertThat(manifest.envelopeVersion()).isEqualTo(BundleManifest.ENVELOPE_VERSION);
        assertThat(manifest.generationId()).isNotNull().isNotBlank();
        assertThat(manifest.profileHash()).isEqualTo(profileHash);
        assertThat(manifest.sha256()).isNotNull().isNotBlank().hasSize(64); // 32 bytes = 64 hex chars
    }

    @Test
    void bundleManifestGenerationMatchesIndexedGeneration() throws Exception {
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin())).create(projectRoot);
        writeSource();
        RetrievalStatus indexStatus = service.indexProject(projectRoot);
        String indexedGeneration = indexStatus.artifactGenerationId();

        Path bundle = exportDir.resolve("test.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), bundle, "ph");

        BundleManifest manifest = readBundleManifest(bundle);
        assertThat(manifest.generationId()).isEqualTo(indexedGeneration);
    }

    @Test
    void writeLockIsExcludedFromBundle_T_I3a() throws Exception {
        indexFixture();
        // Create a write.lock in the Lucene dir to simulate it being present
        Path luceneDir = IndexingCoordinator.workspacePath(projectRoot).resolve("lucene").resolve("artifacts");
        Files.writeString(luceneDir.resolve("write.lock"), "lock");

        Path bundle = exportDir.resolve("test.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), bundle, "ph");

        List<String> entries = listEntryNames(bundle);
        assertThat(entries).noneMatch(e -> e.endsWith("write.lock"));
    }

    @Test
    void sha256FieldIsNonNull() throws Exception {
        indexFixture();
        Path bundle = exportDir.resolve("test.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), bundle, "ph");
        BundleManifest manifest = readBundleManifest(bundle);
        // The digest value varies per export, but its SHAPE is deterministic: a lowercase 64-char hex
        // SHA-256. Pinning the shape catches a truncated/uppercase/non-hex digest that isNotBlank() would miss.
        assertThat(manifest.sha256()).matches("[0-9a-f]{64}");
    }

    @Test
    void membersListContainsExpectedEntries() throws Exception {
        indexFixture();
        Path bundle = exportDir.resolve("test.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), bundle, "ph");

        BundleManifest manifest = readBundleManifest(bundle);
        assertThat(manifest.members()).contains("graph-snapshot.json", "index-manifest.json");
        assertThat(manifest.members()).anyMatch(m -> m.startsWith("lucene/artifacts/"));
        // bundle-manifest itself must NOT be in the members list
        assertThat(manifest.members()).doesNotContain(BundleManifest.ENTRY_NAME);
    }

    // --- helpers ---

    void indexFixture() throws Exception {
        writeSource();
        RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(projectRoot).indexProject(projectRoot);
    }

    void writeSource() throws Exception {
        Path pom = projectRoot.resolve("pom.xml");
        Files.writeString(pom, "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
    }

    static List<String> listEntryNames(Path bundle) throws IOException {
        List<String> names = new ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(bundle))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                names.add(entry.getName());
                zis.closeEntry();
            }
        }
        return names;
    }

    static BundleManifest readBundleManifest(Path bundle) throws IOException {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(bundle))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (BundleManifest.ENTRY_NAME.equals(entry.getName())) {
                    return mapper.readValue(zis.readAllBytes(), BundleManifest.class);
                }
                zis.closeEntry();
            }
        }
        throw new AssertionError("bundle-manifest.json not found in bundle");
    }
}
