package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T012: verify failure paths — each produces a specific coded diagnostic and leaves workspace unchanged.
 */
class SnapshotBundleStoreVerifyTest {

    @TempDir
    Path projectRoot;

    @TempDir
    Path exportDir;

    @BeforeEach
    void buildIndex() throws Exception {
        Files.writeString(projectRoot.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
        RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(projectRoot).indexProject(projectRoot);
    }

    @Test
    void flippedMemberByteYieldsIntegrityFailed() throws Exception {
        Path goodBundle = exportDir.resolve("good.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), goodBundle, "ph");

        // Build a "corrupted" bundle by reading all entries, flipping a byte in a member,
        // then re-packing — this ensures the ZIP structure is intact but member content differs.
        Path badBundle = exportDir.resolve("corrupted.bundle");
        flipOneMemberByte(goodBundle, badBundle, "graph-snapshot.json");

        List<Diagnostic> diagnostics = new SnapshotBundleStore().verify(badBundle);
        assertThat(diagnostics).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.INTEGRITY_FAILED);
        assertThat(diagnostics).filteredOn(d -> SnapshotDiagnosticCodes.INTEGRITY_FAILED.equals(d.code()))
                .first().satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR));
    }

    @Test
    void tamperedEnvelopeVersionYieldsVersionUnsupported() throws Exception {
        Path goodBundle = exportDir.resolve("good.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), goodBundle, "ph");

        Path badBundle = exportDir.resolve("bad-version.bundle");
        tamperBundleManifestEnvelopeVersion(goodBundle, badBundle, "unknown-version.v99");

        List<Diagnostic> diagnostics = new SnapshotBundleStore().verify(badBundle);
        assertThat(diagnostics).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.VERSION_UNSUPPORTED);
        assertThat(diagnostics).filteredOn(d -> SnapshotDiagnosticCodes.VERSION_UNSUPPORTED.equals(d.code()))
                .first().satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR));
    }

    @Test
    void missingLuceneDirYieldsBundleIncomplete() throws Exception {
        Path goodBundle = exportDir.resolve("good.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), goodBundle, "ph");

        Path badBundle = exportDir.resolve("no-lucene.bundle");
        removeMembersWithPrefix(goodBundle, badBundle, "lucene/");

        List<Diagnostic> diagnostics = new SnapshotBundleStore().verify(badBundle);
        assertThat(diagnostics).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE);
        assertThat(diagnostics).filteredOn(d -> SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE.equals(d.code()))
                .first().satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR));
    }

    @Test
    void missingGraphSnapshotYieldsBundleIncomplete() throws Exception {
        Path goodBundle = exportDir.resolve("good.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), goodBundle, "ph");

        Path badBundle = exportDir.resolve("no-graph.bundle");
        removeMembersWithPrefix(goodBundle, badBundle, "graph-snapshot.json");

        List<Diagnostic> diagnostics = new SnapshotBundleStore().verify(badBundle);
        assertThat(diagnostics).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE);
    }

    @Test
    void missingIndexManifestYieldsBundleIncomplete() throws Exception {
        Path goodBundle = exportDir.resolve("good.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), goodBundle, "ph");

        Path badBundle = exportDir.resolve("no-manifest.bundle");
        removeMembersWithPrefix(goodBundle, badBundle, "index-manifest.json");

        List<Diagnostic> diagnostics = new SnapshotBundleStore().verify(badBundle);
        assertThat(diagnostics).extracting(Diagnostic::code)
                .contains(SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE);
    }

    @Test
    void truncatedArchiveYieldsIntegrityOrBundleIncomplete() throws Exception {
        Path goodBundle = exportDir.resolve("good.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), goodBundle, "ph");

        byte[] bytes = Files.readAllBytes(goodBundle);
        Path truncated = exportDir.resolve("truncated.bundle");
        Files.write(truncated, java.util.Arrays.copyOf(bytes, bytes.length / 2));

        List<Diagnostic> diagnostics = new SnapshotBundleStore().verify(truncated);
        assertThat(diagnostics).extracting(Diagnostic::code).anySatisfy(code ->
                assertThat(code).isIn(SnapshotDiagnosticCodes.INTEGRITY_FAILED,
                        SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE));
    }

    @Test
    void validBundleHasNoDiagnostics() throws Exception {
        Path goodBundle = exportDir.resolve("good.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(projectRoot), goodBundle, "ph");

        List<Diagnostic> diagnostics = new SnapshotBundleStore().verify(goodBundle);
        assertThat(diagnostics).filteredOn(d -> d.severity() == DiagnosticSeverity.ERROR).isEmpty();
    }

    // --- helpers ---

    private static void flipOneMemberByte(Path source, Path dest, String memberName) throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(source));
             ZipOutputStream zos = new ZipOutputStream(out)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                byte[] content = zis.readAllBytes();
                if (memberName.equals(entry.getName()) && content.length > 0) {
                    // Flip a byte in the content (not the first byte, avoid gzip magic)
                    int idx = Math.min(10, content.length - 1);
                    content[idx] ^= 0x42;
                }
                ZipEntry out2 = new ZipEntry(entry.getName());
                zos.putNextEntry(out2);
                zos.write(content);
                zos.closeEntry();
                zis.closeEntry();
            }
        }
        Files.write(dest, out.toByteArray());
    }

    private static void tamperBundleManifestEnvelopeVersion(Path source, Path dest, String badVersion)
            throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(source));
             ZipOutputStream zos = new ZipOutputStream(out)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                byte[] content = zis.readAllBytes();
                if (BundleManifest.ENTRY_NAME.equals(entry.getName())) {
                    BundleManifest orig = mapper.readValue(content, BundleManifest.class);
                    BundleManifest tampered = new BundleManifest(
                            badVersion, orig.generationId(), orig.profileHash(),
                            orig.sha256(), orig.members());
                    content = mapper.writeValueAsBytes(tampered);
                }
                ZipEntry out2 = new ZipEntry(entry.getName());
                zos.putNextEntry(out2);
                zos.write(content);
                zos.closeEntry();
                zis.closeEntry();
            }
        }
        Files.write(dest, out.toByteArray());
    }

    private static void removeMembersWithPrefix(Path source, Path dest, String prefix) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(source));
             ZipOutputStream zos = new ZipOutputStream(out)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                byte[] content = zis.readAllBytes();
                if (!entry.getName().startsWith(prefix)) {
                    ZipEntry out2 = new ZipEntry(entry.getName());
                    zos.putNextEntry(out2);
                    zos.write(content);
                    zos.closeEntry();
                }
                zis.closeEntry();
            }
        }
        Files.write(dest, out.toByteArray());
    }
}
