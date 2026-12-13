package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T017: T-I3b / FR-017 — a foreign bundle whose Lucene member contains a write.lock →
 * import drops it and the imported dir opens cleanly (no lock error).
 */
class SnapshotImportWriteLockTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path targetProject;

    @TempDir
    Path bundleDir;

    @Test
    void foreignBundleWithWriteLockIsDroppedAndImportedCleanly() throws Exception {
        Files.writeString(sourceProject.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId><artifactId>app</artifactId><version>1.0</version></project>");
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new SnapshotTestFixtures.MinimalPlugin()));
        factory.create(sourceProject).indexProject(sourceProject);

        Path goodBundle = bundleDir.resolve("good.bundle");
        new SnapshotBundleStore().export(IndexingCoordinator.workspacePath(sourceProject), goodBundle, "ph");

        // Inject a write.lock into the bundle's Lucene member
        Path bundleWithLock = bundleDir.resolve("with-lock.bundle");
        injectWriteLock(goodBundle, bundleWithLock);

        // Verify the bundle has a write.lock entry
        assertThat(listEntries(bundleWithLock)).anyMatch(e -> e.endsWith("write.lock"));

        // Import — must succeed and NOT leave a write.lock in the Lucene dir
        List<Diagnostic> result = new SnapshotBundleStore()
                .importInto(bundleWithLock, IndexingCoordinator.workspacePath(targetProject), false);
        assertThat(result).filteredOn(d -> d.severity() == DiagnosticSeverity.ERROR).isEmpty();

        // The imported Lucene dir must not contain write.lock
        Path importedLucene = IndexingCoordinator.workspacePath(targetProject)
                .resolve("lucene").resolve("artifacts");
        assertThat(importedLucene.resolve("write.lock")).doesNotExist();

        // And the imported index opens cleanly (loadStoredIndex binds FRESH)
        RetrievalService svc = factory.create(targetProject);
        RetrievalStatus status = svc.loadStoredIndex(targetProject);
        assertThat(status.freshness()).isEqualTo("FRESH");
    }

    private static void injectWriteLock(Path source, Path dest) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(source));
             ZipOutputStream zos = new ZipOutputStream(out)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                byte[] content = zis.readAllBytes();
                ZipEntry outEntry = new ZipEntry(entry.getName());
                zos.putNextEntry(outEntry);
                zos.write(content);
                zos.closeEntry();
                zis.closeEntry();
            }
            // Add the write.lock
            ZipEntry lockEntry = new ZipEntry("lucene/artifacts/write.lock");
            zos.putNextEntry(lockEntry);
            zos.write("lock-content".getBytes());
            zos.closeEntry();
        }
        Files.write(dest, out.toByteArray());
    }

    private static List<String> listEntries(Path bundle) throws IOException {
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
}
