package io.effective.retrieval.tests.receipts;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.BundleManifest;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.tests.fixtures.ReceiptFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 533 (T022, research D11, FR-016): snapshot bundles carry the receipts sidecar as an optional last member.
 * Export then import round-trips it byte for byte; a bundle without it imports exactly as before and reads as
 * unavailable; a tampered member is refused by the bundle digest, or, when the digest is recomputed over it, is not
 * installed because the census does not name it. The envelope version does not move.
 */
class ReceiptsBundleTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String RECEIPTS = SkipReceiptSidecar.FILE_NAME;

    @TempDir
    Path dir;

    private Path exported() {
        Path source = ReceiptFixtures.tree(dir.resolve("source"));
        ReceiptFixtures.index(source, true);
        Path bundle = dir.resolve("snapshot.bundle");
        RetrievalService exporter = ReceiptFixtures.factory().create(source);
        try {
            exporter.loadStoredIndex(source);
            assertThat(exporter.exportSnapshot(bundle).freshness()).isNotEqualTo("FAILED");
        } finally {
            exporter.release();
        }
        return bundle;
    }

    /** A target project that already has a generation, and so a sidecar, of its own. */
    private Path indexedTarget() {
        Path target = ReceiptFixtures.tree(dir.resolve("target"));
        ReceiptFixtures.index(target, true);
        assertThat(ReceiptFixtures.receipts(target)).isPresent();
        return target;
    }

    private static RetrievalStatus importInto(Path target, Path bundle) {
        RetrievalService importer = ReceiptFixtures.factory().create(target);
        try {
            return importer.importSnapshot(bundle, true);
        } finally {
            importer.release();
        }
    }

    private static Map<String, byte[]> entries(Path bundle) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(bundle))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        return entries;
    }

    private static BundleManifest manifest(Map<String, byte[]> entries) throws IOException {
        return JSON.readValue(entries.get(BundleManifest.ENTRY_NAME), BundleManifest.class);
    }

    /** Rewrites the bundle with {@code edit} applied to its entries; {@code redigest} recomputes the manifest. */
    private static Path rewritten(Path bundle, Path out, UnaryOperator<Map<String, byte[]>> edit, boolean redigest)
            throws Exception {
        Map<String, byte[]> entries = edit.apply(entries(bundle));
        BundleManifest old = manifest(entries);
        List<String> members = old.members().stream().filter(entries::containsKey).toList();
        String sha = old.sha256();
        if (redigest) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            members.forEach(name -> digest.update(entries.get(name)));
            sha = HexFormat.of().formatHex(digest.digest());
        }
        entries.put(BundleManifest.ENTRY_NAME, JSON.writeValueAsBytes(new BundleManifest(old.envelopeVersion(),
                old.generationId(), old.profileHash(), sha, members)));
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(out))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return out;
    }

    @Test
    void exportThenImportRoundTripsTheSidecarByteForByte() throws IOException {
        Path bundle = exported();
        Map<String, byte[]> entries = entries(bundle);
        BundleManifest manifest = manifest(entries);
        assertThat(manifest.envelopeVersion()).as("the envelope version is unchanged")
                .isEqualTo(BundleManifest.ENVELOPE_VERSION).isEqualTo("graph-snapshot.v1");
        assertThat(manifest.members()).as("declared last, after the index manifest")
                .endsWith("index-manifest.json", RECEIPTS);
        byte[] sourceSidecar = Files.readAllBytes(
                SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(dir.resolve("source"))));
        assertThat(entries.get(RECEIPTS)).isEqualTo(sourceSidecar);

        Path target = ReceiptFixtures.tree(dir.resolve("target"));
        assertThat(importInto(target, bundle).freshness()).isNotEqualTo("FAILED");
        assertThat(Files.readAllBytes(SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(target))))
                .isEqualTo(sourceSidecar);
        assertThat(ReceiptFixtures.receipts(target)).isPresent()
                .get().extracting(ReceiptsFullRunTest::rows).isEqualTo(ReceiptsFullRunTest.EXPECTED);
    }

    @Test
    void aBundleWithoutTheMemberImportsAsBeforeAndReadsUnavailable() throws Exception {
        Path bundle = rewritten(exported(), dir.resolve("pre-feature.bundle"), entries -> {
            entries.remove(RECEIPTS);
            return entries;
        }, true);
        assertThat(manifest(entries(bundle)).members()).doesNotContain(RECEIPTS);
        Path target = indexedTarget();

        RetrievalStatus status = importInto(target, bundle);
        assertThat(status.freshness()).isNotEqualTo("FAILED");
        assertThat(Files.exists(SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(target))))
                .as("the target's own earlier sidecar does not survive beside another generation's census").isFalse();
        assertThat(ReceiptFixtures.summary(target).available()).as("the census still names a digest").isTrue();
        assertThat(ReceiptFixtures.receipts(target)).as("which nothing on disk matches").isEmpty();
    }

    @Test
    void aTamperedMemberIsRefusedByTheBundleDigest() throws Exception {
        Path bundle = rewritten(exported(), dir.resolve("tampered.bundle"), entries -> {
            byte[] receipts = entries.get(RECEIPTS).clone();
            receipts[receipts.length / 2] ^= 0x01;
            entries.put(RECEIPTS, receipts);
            return entries;
        }, false);
        Path target = indexedTarget();
        byte[] before = Files.readAllBytes(SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(target)));

        assertThat(importInto(target, bundle).freshness()).isEqualTo("FAILED");
        assertThat(Files.readAllBytes(SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(target))))
                .as("the prior generation keeps serving with its own receipts").isEqualTo(before);
        assertThat(ReceiptFixtures.receipts(target)).isPresent();
    }

    @Test
    void aMemberTheCensusDoesNotNameIsNotInstalled() throws Exception {
        Path bundle = rewritten(exported(), dir.resolve("redigested.bundle"), entries -> {
            byte[] receipts = entries.get(RECEIPTS).clone();
            receipts[receipts.length / 2] ^= 0x01;
            entries.put(RECEIPTS, receipts);
            return entries;
        }, true);
        Path target = indexedTarget();

        assertThat(importInto(target, bundle).freshness()).isNotEqualTo("FAILED");
        assertThat(Files.exists(SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(target)))).isFalse();
        assertThat(ReceiptFixtures.receipts(target)).isEmpty();
    }

    @Test
    void anImportedGenerationsNextIncrementalRunRebuildsReceipts() throws IOException {
        Path target = ReceiptFixtures.tree(dir.resolve("target"));
        importInto(target, exported());
        ReceiptFixtures.write(target, "src/ok1.alpha", "OK edited");
        ReceiptFixtures.index(target, false); // no fact cache after an import: a full rebuild (no_cache)
        assertThat(ReceiptFixtures.receipts(target)).isPresent()
                .get().extracting(ReceiptsFullRunTest::rows).isEqualTo(ReceiptsFullRunTest.EXPECTED);
    }

    @Test
    void anUnavailableSummaryCannotExportOrReviveOldBytesOnEitherEnd() throws IOException {
        Path root = ReceiptFixtures.tree(dir.resolve("source"));
        ReceiptFixtures.index(root, true);
        io.effective.retrieval.core.runtime.index.ReceiptWriteFault.publish(root);
        assertThat(SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(root))).isRegularFile();
        Path bundle = dir.resolve("unavailable.bundle");
        var exporter = ReceiptFixtures.factory().create(root);
        try {
            exporter.loadStoredIndex(root);
            assertThat(exporter.exportSnapshot(bundle).freshness()).isNotEqualTo("FAILED");
        } finally {
            exporter.release();
        }
        assertThat(entries(bundle)).doesNotContainKey(RECEIPTS);
        Path target = indexedTarget();
        assertThat(importInto(target, bundle).freshness()).isNotEqualTo("FAILED");
        assertThat(ReceiptFixtures.summary(target).unavailableReason()).isEqualTo("sidecar_write_failed");
        assertThat(ReceiptFixtures.receipts(target)).isEmpty();
        assertThat(SkipReceiptSidecar.path(IndexingCoordinator.workspacePath(target))).doesNotExist();
    }
}
