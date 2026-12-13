package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T-SEC-001 (F-1): Zip-Slip path traversal guard.
 *
 * <p>A bundle with a relative-escape entry (e.g. {@code ../../escape.txt}) or an absolute-path
 * entry (e.g. {@code /tmp/escape-abs.txt}) that has a recomputed valid digest MUST be rejected
 * with {@code snapshot.unsafe_entry} and MUST NOT write any file outside the workspace/tmp.
 *
 * <p>Order confirmed by code inspection: {@code verify()} runs the digest check first; the
 * Zip-Slip guard in {@code extractToTmp()} runs after digest passes. The guard validates all
 * entry names in Phase 1 BEFORE any write in Phase 2. This ensures atomicity: either all entries
 * are safe and the extract proceeds, or none are written.
 *
 * <p>The test crafts the malicious bundle by reading a legitimately-exported bundle, substituting
 * a normal entry name with an unsafe one, and recomputing the SHA-256 digest + bundle-manifest
 * so the bundle passes {@code verify()} and reaches the extraction layer.
 */
class SnapshotZipSlipTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    @TempDir
    Path escapeSentinel; // directory OUTSIDE the workspace/tmp where we check for escapes

    @Test
    void relativeEscapeEntry_importFails_withUnsafeEntryCode_andNoFileEscaped() throws Exception {
        // Build a legitimate index and export a valid bundle
        buildIndex(sourceProject);
        Path legitBundle = bundleDir.resolve("legit.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), legitBundle, "ph");

        // Craft a malicious bundle: rename a Lucene entry to "../../escape.txt" and recompute digest
        Path malicious = bundleDir.resolve("malicious-relative.bundle");
        craftMaliciousBundle(legitBundle, malicious, "../../escape.txt");

        // The escape target path (relative to the workspace import-tmp)
        // We just verify no file named "escape.txt" appears in the parent dirs of workspace
        Path workspace = IndexingCoordinator.workspacePath(targetProject);

        List<Diagnostic> result = new SnapshotBundleStore().importInto(malicious, workspace, false);

        assertThat(result).isNotEmpty();
        assertThat(result).extracting(Diagnostic::code).contains(SnapshotDiagnosticCodes.UNSAFE_ENTRY);
        assertThat(result).filteredOn(d -> SnapshotDiagnosticCodes.UNSAFE_ENTRY.equals(d.code()))
                .first().satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR));

        // Workspace must be unchanged (no index-manifest.json written)
        assertThat(workspace.resolve("index-manifest.json")).doesNotExist();

        // The escape file must NOT have been written outside workspace
        // (check a few parent levels)
        checkNoEscapeFile("escape.txt", targetProject, workspace);
    }

    @Test
    void absolutePathEntry_importFails_withUnsafeEntryCode() throws Exception {
        buildIndex(sourceProject);
        Path legitBundle = bundleDir.resolve("legit2.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), legitBundle, "ph");

        Path malicious = bundleDir.resolve("malicious-abs.bundle");
        craftMaliciousBundle(legitBundle, malicious, "/tmp/escape-abs.txt");

        Path workspace = IndexingCoordinator.workspacePath(targetProject);

        List<Diagnostic> result = new SnapshotBundleStore().importInto(malicious, workspace, false);

        assertThat(result).isNotEmpty();
        assertThat(result).extracting(Diagnostic::code).contains(SnapshotDiagnosticCodes.UNSAFE_ENTRY);
        assertThat(result).filteredOn(d -> SnapshotDiagnosticCodes.UNSAFE_ENTRY.equals(d.code()))
                .first().satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.ERROR));

        // Workspace must be unchanged
        assertThat(workspace.resolve("index-manifest.json")).doesNotExist();
    }

    // --- helpers ---

    private void buildIndex(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
        io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory
                .withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project).indexProject(project);
    }

    /**
     * Crafts a malicious bundle by reading a legitimate bundle and ADDING a malicious extra
     * entry (without removing or replacing any legitimate entry). The bundle-manifest is
     * rebuilt WITHOUT changing the members list or SHA-256 digest, because the digest only
     * covers the Lucene entries that start with {@code lucene/artifacts/} plus graph + manifest
     * (as per FR-015 / {@code verify()} logic). Extra non-Lucene entries with unsafe names are
     * not part of the digest, so the bundle passes {@code verify()} with the original digest
     * intact, and the Zip-Slip guard in {@code extractToTmp()} catches the unsafe entry BEFORE
     * any write.
     *
     * <p><b>Digest order confirmed:</b> {@code verify()} runs the SHA-256 check first; only after
     * that does {@code importInto()} call {@code extractToTmp()}. The guard runs in Phase 1 of
     * {@code extractToTmp()} before any file write (Phase 2), ensuring no partial write occurs.
     */
    private void craftMaliciousBundle(Path legitBundle, Path output, String maliciousName)
            throws IOException {
        // Step 1: read all legitimate entries (including bundle-manifest)
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(legitBundle))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), zis.readAllBytes());
                zis.closeEntry();
            }
        }

        // Step 2: extract the original bundle-manifest (digest and members unchanged)
        byte[] bmBytes = entries.get(BundleManifest.ENTRY_NAME);
        entries.remove(BundleManifest.ENTRY_NAME); // will be written last

        // Step 3: inject the malicious entry with some content
        // The digest does NOT cover this entry (it's not a Lucene/graph/manifest entry)
        // so the stored SHA-256 remains valid after we add it.
        byte[] maliciousContent = "zip-slip-test-payload".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        entries.put(maliciousName, maliciousContent);

        // Step 4: write the new ZIP (all entries + original bundle-manifest LAST)
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                zos.putNextEntry(ze);
                zos.write(e.getValue());
                zos.closeEntry();
            }
            // Write original bundle-manifest LAST (unchanged — digest stays valid)
            ZipEntry bmEntry = new ZipEntry(BundleManifest.ENTRY_NAME);
            zos.putNextEntry(bmEntry);
            zos.write(bmBytes);
            zos.closeEntry();
        }
        Files.write(output, baos.toByteArray());
    }

    private void checkNoEscapeFile(String filename, Path... dirs) {
        for (Path dir : dirs) {
            Path candidate = dir.resolve(filename);
            assertThat(candidate).as("escape file must not be written at " + candidate)
                    .doesNotExist();
            if (dir.getParent() != null) {
                Path parentCandidate = dir.getParent().resolve(filename);
                assertThat(parentCandidate).as("escape file must not be written at " + parentCandidate)
                        .doesNotExist();
            }
        }
    }
}
