package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static io.effective.retrieval.core.runtime.index.BundleDigest.BUNDLE_MANIFEST_ENTRY;
import static io.effective.retrieval.core.runtime.index.BundleDigest.GRAPH_SNAPSHOT_ENTRY;
import static io.effective.retrieval.core.runtime.index.BundleDigest.INDEX_MANIFEST_ENTRY;

final class BundleExport {
    private static final Logger LOG = Logger.getLogger(BundleExport.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper().disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
    private static final Set<String> RESERVED = Set.of("lucene", GRAPH_SNAPSHOT_ENTRY, INDEX_MANIFEST_ENTRY,
            "index-writer.lock", "index-publication.json", "fact-cache.json.gz", "async-index-job.json",
            "cluster-snapshot.json", "cluster-lineage.json", "cluster-state", SnapshotImportTransaction.DIRECTORY,
            BundleArchive.RECEIPTS);

    private BundleExport() {}

    static Result export(Path workspace, Path target, String profileHash, BundleLimits limits)
            throws IOException {
        Path root = workspace.toRealPath();
        var receipt = readableReceipt(root);
        Path destination = destination(root, target);
        List<String> names = members(root, limits);
        IndexingManifest index = BundleArchive.validateServing(root, limits);
        if (BundleArchive.receiptsVerify(root, index)) { // Feature 533 (D11): the optional receipts member
            names = withReceipts(root, names, limits);
        }
        if (receipt != null && (!index.generationId().equals(receipt.targetGenerationId())
                || !Objects.equals(receipt.graphBytes(), Files.size(root.resolve(GRAPH_SNAPSHOT_ENTRY))))) {
            throw GenerationPublication.failure(null, "export", null);
        }

        Files.createDirectories(destination.getParent());
        Path temporary = Files.createTempFile(destination.getParent(), ".snapshot-export-", ".tmp");
        try {
            write(root, temporary, index.generationId(), profileHash, names, limits);
            BundleZipDirectory.checkWrittenFooter(temporary, limits);
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
                LOG.log(Level.FINE, "Unable to remove a failed snapshot export", cleanup);
            }
            throw failure;
        }
        return new Result(index, BundleArchive.degraded(index) || receipt != null && receipt.degradedExtraction());
    }

    private static GenerationPublication.Receipt readableReceipt(Path workspace) {
        GenerationPublication.Receipt receipt;
        try {
            receipt = GenerationPublication.load(workspace);
        } catch (IOException | RuntimeException failure) {
            throw GenerationPublication.failure(null, "export", failure);
        }
        if (receipt != null && receipt.phase() == GenerationPublication.Phase.PENDING) {
            throw GenerationPublication.failure(null, "export", null);
        }
        return receipt;
    }

    record Result(IndexingManifest index, boolean degraded) {}

    private static List<String> members(Path root, BundleLimits limits) throws IOException {
        Path lucene = root.resolve(BundleArchive.LUCENE);
        if (!Files.isDirectory(lucene.getParent(), LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(lucene, LinkOption.NOFOLLOW_LINKS)) {
            throw new BundleArchive.Failure(SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE, "Workspace has no Lucene index.");
        }

        var names = new ArrayList<String>();
        var destinations = new HashSet<String>();
        // Account for the two serving metadata files and the generated bundle manifest.
        long entries = 3;
        BundleArchive.limit("entry count", entries, limits.entries());
        try (var files = Files.list(lucene)) {
            var iterator = files.iterator();
            while (iterator.hasNext()) {
                String name = BundleArchive.LUCENE + iterator.next().getFileName();
                if (BundleArchive.FOREIGN_LOCK.equals(name)) {
                    continue;
                }
                BundleArchive.limit("entry count", ++entries, limits.entries());
                names.add(name);
            }
        }
        if (names.isEmpty()) {
            throw new BundleArchive.Failure(SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE, "Workspace has no Lucene files.");
        }
        names.sort(String::compareTo);
        names.add(GRAPH_SNAPSHOT_ENTRY);
        names.add(INDEX_MANIFEST_ENTRY);
        BundleArchive.checkName(BUNDLE_MANIFEST_ENTRY, limits);
        var total = new BundleArchive.Counter("total expanded bytes", limits.totalBytes());
        for (String name : names) {
            BundleArchive.checkName(name, limits);
            if (!destinations.add(BundleArchive.portable(name))) {
                throw BundleArchive.unsafe();
            }
            var attributes = Files.readAttributes(root.resolve(name), BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) {
                throw BundleArchive.unsafe();
            }
            BundleArchive.limit("member expanded bytes", attributes.size(), limits.memberBytes());
            total.add(attributes.size());
        }
        return names;
    }

    /**
     * Feature 533 (D11): the sidecar goes last, after the index manifest, and only when it verifies against the
     * manifest's census digest. A bundle without it is exactly a pre-feature bundle.
     */
    private static List<String> withReceipts(Path root, List<String> names, BundleLimits limits) throws IOException {
        BundleArchive.limit("entry count", names.size() + 2L, limits.entries());
        BundleArchive.checkName(BundleArchive.RECEIPTS, limits);
        var attributes = Files.readAttributes(root.resolve(BundleArchive.RECEIPTS), BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            throw BundleArchive.unsafe();
        }
        BundleArchive.limit("member expanded bytes", attributes.size(), limits.memberBytes());
        var withReceipts = new ArrayList<>(names);
        withReceipts.add(BundleArchive.RECEIPTS);
        return withReceipts;
    }

    private static void write(Path root, Path target, String generation, String profileHash, List<String> names,
                              BundleLimits limits) throws IOException {
        var digest = BundleDigest.newDigest();
        var total = new BundleArchive.Counter("total expanded bytes", limits.totalBytes());
        try (var raw = new ArchiveOutput(new BufferedOutputStream(Files.newOutputStream(target)), limits);
             var zip = new ZipOutputStream(raw)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                try (var in = Files.newInputStream(root.resolve(name))) {
                    BundleArchive.transfer(in, zip, digest,
                            new BundleArchive.Counter("member expanded bytes", limits.memberBytes()), total,
                            BundleArchive.metadataCounter(name, limits));
                }
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry(BUNDLE_MANIFEST_ENTRY));
            var member = new BundleArchive.Counter("member expanded bytes", limits.memberBytes());
            var metadata = BundleArchive.metadataCounter(BUNDLE_MANIFEST_ENTRY, limits);
            JSON.writeValue(new AccountedOutput(zip) {
                @Override void account(int size) throws IOException {
                    member.add(size);
                    total.add(size);
                    metadata.add(size);
                }
            }, new BundleManifest(BundleManifest.ENVELOPE_VERSION, generation, profileHash,
                    HexFormat.of().formatHex(digest.digest()), names));
            zip.closeEntry();
            raw.startDirectory();
            zip.finish();
        }
    }

    private static Path destination(Path workspace, Path requested) throws IOException {
        Path absolute = requested.toAbsolutePath();
        if (absolute.getParent() == null) {
            throw new IOException("Snapshot export requires a file destination.");
        }
        Path target = physical(absolute.getParent()).resolve(absolute.getFileName()).normalize();
        if (reserved(workspace, absolute.normalize()) || reserved(workspace, target)
                || reserved(workspace, physical(target))) {
            throw new IOException("Snapshot export destination is reserved by the workspace.");
        }
        return target;
    }

    private static Path physical(Path path) throws IOException {
        try {
            return path.toRealPath();
        } catch (NoSuchFileException missing) {
            if (path.getParent() == null || Files.isSymbolicLink(path)) {
                throw missing;
            }
            return physical(path.getParent()).resolve(path.getFileName()).normalize();
        }
    }

    private static boolean reserved(Path workspace, Path target) throws IOException {
        if (isWorkspace(workspace, target)) {
            return true;
        }
        for (Path child = target, parent = child.getParent(); parent != null; child = parent, parent = parent.getParent()) {
            if (isWorkspace(workspace, parent)) {
                String name = child.getFileName().toString().toLowerCase(Locale.ROOT);
                return RESERVED.contains(name) || name.startsWith("import-tmp-")
                        || name.startsWith("index-publication-") && name.endsWith(".tmp");
            }
        }
        return false;
    }

    private static boolean isWorkspace(Path workspace, Path candidate) throws IOException {
        Path name = candidate.getFileName();
        return name != null && ".effective-retrieval".equalsIgnoreCase(name.toString())
                || workspace.equals(candidate) || Files.isDirectory(candidate) && Files.isSameFile(workspace, candidate);
    }

    private abstract static class AccountedOutput extends FilterOutputStream {
        AccountedOutput(OutputStream out) {
            super(out);
        }

        abstract void account(int size) throws IOException;

        @Override public void write(int value) throws IOException {
            account(1);
            out.write(value);
        }

        @Override public void write(byte[] bytes, int from, int length) throws IOException {
            account(length);
            out.write(bytes, from, length);
        }
    }

    private static final class ArchiveOutput extends AccountedOutput {
        // A JDK writer without a ZIP comment can emit at most a ZIP64 end record, locator and EOCD.
        private static final int MAX_FOOTER_BYTES = 56 + 20 + 22;
        private final BundleArchive.Counter raw;
        private final long centralLimit;
        private long directoryStart = -1;

        ArchiveOutput(OutputStream out, BundleLimits limits) {
            super(out);
            raw = new BundleArchive.Counter("raw ZIP bytes", limits.rawBytes());
            centralLimit = limits.centralBytes();
        }

        void startDirectory() {
            directoryStart = raw.used();
        }

        @Override void account(int size) throws IOException {
            raw.add(size);
            if (directoryStart >= 0) {
                // Footer preflight checks the exact directory length after close.
                BundleArchive.limit("central directory bytes", raw.used() - directoryStart - MAX_FOOTER_BYTES,
                        centralLimit);
            }
        }
    }
}
