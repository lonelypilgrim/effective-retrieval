package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import static io.effective.retrieval.core.runtime.index.BundleDigest.GRAPH_SNAPSHOT_ENTRY;
import static io.effective.retrieval.core.runtime.index.BundleDigest.INDEX_MANIFEST_ENTRY;

/** Retains prior live components until the exact snapshot import attempt is attested. */
final class SnapshotImportTransaction {

    private static final Logger LOG = Logger.getLogger(SnapshotImportTransaction.class.getName());
    static final String DIRECTORY = "snapshot-import";
    private static final String INTENT = "intent.json";
    private static final String PRIOR_RECEIPT = "prior-receipt.json";
    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");
    private static final long MAX_INTENT_BYTES = 64 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    private SnapshotImportTransaction() {}

    static void publish(Path workspace, Path candidate, String generation, boolean degraded, long graphBytes,
            SnapshotBundleStore.ImportObserver observer) throws IOException {
        var prior = GenerationPublication.inspectWorkspace(workspace);
        var slots = new EnumMap<Slot, Boolean>(Slot.class);
        for (Slot slot : Slot.values()) {
            slots.put(slot, exists(workspace.resolve(slot.path)));
        }
        boolean priorLuceneParent = exists(workspace.resolve("lucene"));
        if (priorLuceneParent && !Files.isDirectory(workspace.resolve("lucene"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Live Lucene parent is not a directory");
        }
        Long priorGraphBytes = prior.generation() == null ? null : Files.size(workspace.resolve(GRAPH_SNAPSHOT_ENTRY));

        forcePriorSlots(workspace, priorLuceneParent);
        observer.at("after-sync-prior");
        forceCandidate(candidate);
        observer.at("after-sync-candidate");
        Path transaction = workspace.resolve(DIRECTORY);
        var intent = new Intent(2, UUID.randomUUID().toString(), generation, UUID.randomUUID().toString(),
                prior.generation(), priorGraphBytes, prior.degradedExtraction(), null,
                priorLuceneParent, Map.copyOf(slots), Phase.PREPARED);
        prepare(workspace, transaction, intent, observer);
        observer.at("after-journal");
        var pending = GenerationPublication.begin(workspace, generation, prior.generation(), intent.attempt());
        forceDirectory(workspace);
        observer.at("after-sync-pending");
        observer.at("after-pending");

        for (Slot slot : Slot.values()) {
            if (slots.get(slot)) {
                observer.at("before-retire-" + slot.name);
                moveDurably(workspace.resolve(slot.path), transaction.resolve(slot.name));
                observer.at("after-retire-" + slot.name);
            }
        }
        for (Slot slot : new Slot[] {Slot.LUCENE, Slot.GRAPH, Slot.MANIFEST}) {
            observer.at("before-" + slot.name);
            Path live = workspace.resolve(slot.path);
            Files.createDirectories(live.getParent());
            moveDurably(candidate.resolve(slot.path), live);
            observer.at("after-" + slot.name);
        }
        forceDirectory(workspace);
        observer.at("after-sync-serving");
        observer.at("before-complete");
        GenerationPublication.completeImport(workspace, pending, degraded, graphBytes);
        forceDirectory(workspace);
        observer.at("after-sync-complete");
        installReceipts(workspace, candidate);
        observer.at("after-complete");
        discard(workspace, transaction, observer);
    }

    /**
     * Feature 533 (D11): the receipts sidecar is installed after the serving swap, outside the slot journal. It is
     * bound to the census by digest, so every window a crash or failure can leave (the prior generation's sidecar
     * beside the new manifest, or none) reads as "unavailable", never as another generation's receipts. A bundle
     * without the member, or with one the new census does not name, leaves no sidecar.
     */
    private static void installReceipts(Path workspace, Path candidate) {
        Path live = io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar.path(workspace);
        Path staged = candidate.resolve(BundleArchive.RECEIPTS);
        try {
            Files.deleteIfExists(live);
            if (Files.isRegularFile(staged, LinkOption.NOFOLLOW_LINKS)) {
                moveDurably(staged, live);
                var index = new IndexingManifestStore().load(workspace.resolve(INDEX_MANIFEST_ENTRY));
                if (index.isEmpty() || !BundleArchive.receiptsVerify(workspace, index.get())) {
                    Files.deleteIfExists(live);
                }
            }
        } catch (IOException | RuntimeException failure) {
            LOG.log(Level.WARNING, "could not install the imported receipts sidecar; receipts read as unavailable",
                    failure);
            try {
                Files.deleteIfExists(live);
            } catch (IOException cleanup) {
                // The digest check still reads a stray file as unavailable.
                LOG.log(Level.FINE, "could not remove a stray receipts sidecar " + live, cleanup);
            }
        }
    }

    private static void prepare(Path workspace, Path transaction, Intent intent,
            SnapshotBundleStore.ImportObserver observer) throws IOException {
        Path preparation = Files.createTempDirectory(workspace, "import-tmp-journal-");
        try {
            Path liveReceipt = GenerationPublication.receiptPath(workspace);
            if (exists(liveReceipt)) {
                if (!Files.isRegularFile(liveReceipt, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Publication receipt is not a regular file");
                }
                Path priorReceipt = preparation.resolve(PRIOR_RECEIPT);
                Files.copy(liveReceipt, priorReceipt);
                force(priorReceipt);
                intent = intent.withPriorReceiptDigest(digest(priorReceipt));
            }
            observer.at("before-intent");
            persist(preparation, intent);
            moveDurably(preparation, transaction);
        } catch (IOException | RuntimeException failure) {
            try {
                SnapshotBundleStore.deleteRecursive(preparation);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    static boolean hasPriorServingSlots(Path workspace) {
        Path transaction = workspace.resolve(DIRECTORY);
        try {
            if (!exists(transaction)) {
                return false;
            }
            var intent = read(transaction);
            return matches(currentReceipt(workspace), intent.attempt(), intent.target(),
                    GenerationPublication.Phase.PENDING)
                    && intent.priorSlots().get(Slot.LUCENE) && intent.priorSlots().get(Slot.GRAPH)
                    && intent.priorSlots().get(Slot.MANIFEST);
        } catch (IOException | RuntimeException failure) {
            throw GenerationPublication.failure(null, "snapshot_recovery", failure);
        }
    }

    static void recover(Path workspace) {
        recover(workspace, ignored -> {});
    }

    static void recover(Path workspace, SnapshotBundleStore.ImportObserver observer) {
        Path transaction = workspace.resolve(DIRECTORY);
        try {
            if (!exists(transaction)) {
                return;
            }
            recover(workspace, transaction, observer);
        } catch (IOException | RuntimeException failure) {
            throw GenerationPublication.failure(null, "snapshot_recovery", failure);
        }
    }

    private static void recover(Path workspace, Path transaction, SnapshotBundleStore.ImportObserver observer)
            throws IOException {
        Intent intent = read(transaction);
        var current = currentReceipt(workspace);
        Path liveReceipt = GenerationPublication.receiptPath(workspace);
        if (matches(current, intent.attempt(), intent.target(), GenerationPublication.Phase.COMPLETE)) {
            GenerationPublication.verifyImportServing(workspace, intent.target(), current.graphBytes());
        } else if (intent.phase() == Phase.ROLLBACK_READY && intent.priorGeneration() != null
                && matches(current, intent.rollbackEpoch(), intent.priorGeneration(), GenerationPublication.Phase.COMPLETE)) {
            checkRestored(workspace, transaction, intent);
        } else if (matches(current, intent.attempt(), intent.target(), GenerationPublication.Phase.PENDING)) {
            restore(workspace, transaction, intent, current, observer);
        } else if (matchesPriorReceipt(liveReceipt, intent.priorReceiptDigest())) {
            if (intent.phase() == Phase.ROLLBACK_READY && intent.priorGeneration() == null) {
                checkRestored(workspace, transaction, intent);
            } else if (intent.phase() != Phase.PREPARED || hasRetiredSlots(transaction)) {
                throw new IOException("Prior publication does not match snapshot import state");
            }
        } else {
            throw new IOException("Snapshot import intent does not match the publication receipt");
        }
        // A previous writer could have stopped after renaming the resolved receipt but before its directory sync.
        forceDirectory(workspace);
        discard(workspace, transaction, observer);
    }

    private static void restore(Path workspace, Path transaction, Intent intent, GenerationPublication.Receipt pending,
            SnapshotBundleStore.ImportObserver observer) throws IOException {
        if (intent.phase() == Phase.PREPARED) {
            for (Slot slot : Slot.values()) {
                Path live = workspace.resolve(slot.path);
                Path backup = transaction.resolve(slot.name);
                if (intent.priorSlots().get(slot)) {
                    if (exists(backup)) {
                        observer.at("before-restore-" + slot.name);
                        SnapshotBundleStore.deleteRecursive(live);
                        moveDurably(backup, live);
                        observer.at("after-restore-" + slot.name);
                    }
                } else {
                    SnapshotBundleStore.deleteRecursive(live);
                }
            }
            if (!intent.priorLuceneParent()) {
                Files.deleteIfExists(workspace.resolve("lucene"));
            } else {
                forceDirectory(workspace.resolve("lucene"));
            }
            checkRestored(workspace, transaction, intent);
            forceDirectory(workspace);
            observer.at("after-sync-restored");
            persist(transaction, intent.rollbackReady());
            observer.at("after-rollback-ready");
        } else {
            checkRestored(workspace, transaction, intent);
            forceDirectory(transaction);
        }

        if (intent.priorGeneration() != null) {
            GenerationPublication.completeImportRollback(workspace, pending, intent.priorGeneration(),
                    intent.rollbackEpoch(), intent.priorGraphBytes(), intent.priorDegraded());
        } else {
            Path priorReceipt = transaction.resolve(PRIOR_RECEIPT);
            if (!matchesPriorReceipt(priorReceipt, intent.priorReceiptDigest())) {
                throw new IOException("Original publication receipt backup does not match the intent");
            }
            GenerationPublication.restoreImportReceipt(workspace, pending,
                    intent.priorReceiptDigest() == null ? null : priorReceipt);
        }
        forceDirectory(workspace);
        observer.at("after-sync-restored-receipt");
        observer.at("after-restore-receipt");
    }

    private static void checkRestored(Path workspace, Path transaction, Intent intent) throws IOException {
        for (Slot slot : Slot.values()) {
            if (exists(workspace.resolve(slot.path)) != intent.priorSlots().get(slot)
                    || exists(transaction.resolve(slot.name))) {
                throw new IOException("Unable to prove restoration of snapshot component " + slot.name);
            }
        }
        if (exists(workspace.resolve("lucene")) != intent.priorLuceneParent()) {
            throw new IOException("Unable to prove restoration of prior Lucene parent");
        }
        if (intent.priorGeneration() != null) {
            GenerationPublication.verifyRestoredServing(workspace, intent.priorGeneration(), intent.priorGraphBytes());
        }
    }

    private static GenerationPublication.Receipt currentReceipt(Path workspace) {
        try {
            return GenerationPublication.load(workspace);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    private static boolean matches(GenerationPublication.Receipt receipt, String attempt, String generation,
            GenerationPublication.Phase phase) {
        return receipt != null && receipt.phase() == phase && attempt.equals(receipt.attemptId())
                && generation.equals(receipt.targetGenerationId());
    }

    private static boolean hasRetiredSlots(Path transaction) throws IOException {
        for (Slot slot : Slot.values()) {
            if (exists(transaction.resolve(slot.name))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesPriorReceipt(Path receipt, String expected) throws IOException {
        return exists(receipt) ? expected != null && Files.isRegularFile(receipt, LinkOption.NOFOLLOW_LINKS)
                && expected.equals(digest(receipt)) : expected == null;
    }

    private static String digest(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            return BundleDigest.sha256Hex(input);
        }
    }

    private static Intent read(Path transaction) throws IOException {
        if (!Files.isDirectory(transaction, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Snapshot transaction path is not a directory");
        }
        Path file = transaction.resolve(INTENT);
        if (!exists(file)) {
            throw new IOException("Snapshot import intent is missing");
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_INTENT_BYTES) {
            throw new IOException("Invalid snapshot import intent");
        }
        JsonNode raw = JSON.readTree(file.toFile());
        if (raw == null || !raw.isObject() || !raw.path("version").isIntegralNumber()
                || !raw.path("version").canConvertToInt()) {
            throw new IOException("Invalid snapshot import intent version");
        }
        int version = raw.path("version").intValue();
        JsonNode priorSlots = raw.path("priorSlots");
        if ((version != 1 && version != 2) || !priorSlots.isObject()
                || priorSlots.size() != (version == 1 ? Slot.values().length - 1 : Slot.values().length)) {
            throw new IOException("Invalid snapshot import intent slots");
        }
        for (Slot slot : Slot.values()) {
            if (version == 1 && slot == Slot.CLUSTER_STATE) {
                continue;
            }
            if (!priorSlots.path(slot.name()).isBoolean()) {
                throw new IOException("Missing or invalid prior snapshot slot");
            }
        }
        if (version == 1) {
            // Upgrade the in-memory intent before any rollback rewrite, so a second crash can resume it.
            ((ObjectNode) priorSlots).put(Slot.CLUSTER_STATE.name(), false);
            ((ObjectNode) raw).put("version", 2);
        }
        Intent intent = JSON.treeToValue(raw, Intent.class);
        if (intent == null || intent.version() != 2 || intent.phase() == null || intent.attempt() == null
                || intent.rollbackEpoch() == null || intent.rollbackEpoch().equals(intent.attempt())
                || intent.target() == null || intent.target().isBlank() || intent.priorSlots() == null
                || intent.priorSlots().size() != Slot.values().length
                || (intent.priorGeneration() == null) != (intent.priorGraphBytes() == null)
                || intent.priorGraphBytes() != null && intent.priorGraphBytes() < 0
                || intent.priorReceiptDigest() != null && !intent.priorReceiptDigest().matches("[0-9a-f]{64}")) {
            throw new IOException("Invalid snapshot import intent");
        }
        for (Slot slot : Slot.values()) {
            if (intent.priorSlots().get(slot) == null) {
                throw new IOException("Missing prior snapshot slot");
            }
        }
        return intent;
    }

    private static void persist(Path transaction, Intent intent) throws IOException {
        Path temporary = Files.createTempFile(transaction, "intent-", ".tmp");
        try {
            JSON.writeValue(temporary.toFile(), intent);
            if (Files.size(temporary) > MAX_INTENT_BYTES) {
                throw new IOException("Snapshot import intent exceeds its supported size");
            }
            force(temporary);
            Files.move(temporary, transaction.resolve(INTENT), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            forceDirectory(transaction);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void discard(Path workspace, Path transaction, SnapshotBundleStore.ImportObserver observer)
            throws IOException {
        // Detach the whole journal only after resolving the receipt, so interruption during cleanup
        // cannot leave an active journal without its proof or backups.
        Path garbage = workspace.resolve("import-tmp-clean-" + UUID.randomUUID());
        moveDurably(transaction, garbage);
        observer.at("after-sync-detach");
        SnapshotBundleStore.deleteRecursive(garbage);
    }

    private static void forceCandidate(Path candidate) throws IOException {
        Files.walkFileTree(candidate, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                force(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                if (failure != null) {
                    throw failure;
                }
                forceDirectory(directory);
                return FileVisitResult.CONTINUE;
            }
        });
        forceDirectory(candidate.getParent());
    }

    private static void forcePriorSlots(Path workspace, boolean priorLuceneParent) throws IOException {
        // Ordinary snapshot and manifest writers do not necessarily force their newly replaced files.
        // Force local prior files before retiring them without following links in a legacy workspace.
        for (Slot slot : Slot.values()) {
            Path live = workspace.resolve(slot.path);
            if (slot == Slot.CLUSTER_STATE && exists(live)) {
                forceClusterState(live);
            } else if (Files.isRegularFile(live, LinkOption.NOFOLLOW_LINKS)) {
                force(live, WINDOWS ? StandardOpenOption.WRITE : StandardOpenOption.READ);
            }
        }
        Path lucene = workspace.resolve(Slot.LUCENE.path);
        if (Files.isDirectory(lucene, LinkOption.NOFOLLOW_LINKS)) {
            forceDirectory(lucene);
        }
        if (priorLuceneParent) {
            forceDirectory(lucene.getParent());
        }
    }

    private static void forceClusterState(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Cluster state must be an owned directory");
        }
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                if (!attributes.isRegularFile()) {
                    throw new IOException("Cluster state contains a nonregular file");
                }
                force(file, WINDOWS ? StandardOpenOption.WRITE : StandardOpenOption.READ);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path path, IOException failure) throws IOException {
                if (failure != null) {
                    throw failure;
                }
                forceDirectory(path);
                return FileVisitResult.CONTINUE;
            }
        });
        forceDirectory(directory.getParent());
    }

    private static void force(Path path) throws IOException {
        force(path, StandardOpenOption.WRITE);
    }

    private static void forceDirectory(Path directory) throws IOException {
        forceDirectory(directory, WINDOWS);
    }

    static void forceDirectory(Path directory, boolean windows) throws IOException {
        // Match Lucene's Windows directory-sync policy. Java cannot open directory channels there.
        if (!windows) {
            force(directory, StandardOpenOption.READ);
        } else if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new NoSuchFileException(directory.toString());
        }
    }

    private static void force(Path path, StandardOpenOption mode) throws IOException {
        try (var channel = FileChannel.open(path, mode, LinkOption.NOFOLLOW_LINKS)) {
            channel.force(true);
        }
    }

    private static void moveDurably(Path source, Path target) throws IOException {
        if (exists(target)) {
            throw new IOException("Snapshot move target is already occupied");
        }
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        forceDirectory(target.getParent());
        if (!source.getParent().equals(target.getParent())) {
            forceDirectory(source.getParent());
        }
    }

    private static boolean exists(Path path) throws IOException {
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Unable to determine snapshot path state");
        }
        return true;
    }

    private enum Slot {
        LUCENE("lucene/artifacts", "lucene"),
        GRAPH(GRAPH_SNAPSHOT_ENTRY, "graph"),
        MANIFEST(INDEX_MANIFEST_ENTRY, "manifest"),
        CLUSTER_SNAPSHOT("cluster-snapshot.json", "cluster-snapshot"),
        CLUSTER_LINEAGE("cluster-lineage.json", "cluster-lineage"),
        CLUSTER_STATE("cluster-state", "cluster-state");

        final String path;
        final String name;

        Slot(String path, String name) {
            this.path = path;
            this.name = name;
        }
    }

    private enum Phase { PREPARED, ROLLBACK_READY }

    private record Intent(int version, String attempt, String target, String rollbackEpoch,
                          String priorGeneration, Long priorGraphBytes, boolean priorDegraded,
                          String priorReceiptDigest, boolean priorLuceneParent, Map<Slot, Boolean> priorSlots,
                          Phase phase) {
        Intent withPriorReceiptDigest(String digest) {
            return new Intent(version, attempt, target, rollbackEpoch, priorGeneration, priorGraphBytes,
                    priorDegraded, digest, priorLuceneParent, priorSlots, phase);
        }

        Intent rollbackReady() {
            return new Intent(version, attempt, target, rollbackEpoch, priorGeneration, priorGraphBytes,
                    priorDegraded, priorReceiptDigest, priorLuceneParent, priorSlots, Phase.ROLLBACK_READY);
        }
    }
}
