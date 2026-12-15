package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Workspace publication protocol. Readers only sample the live files and never adopt staged state. */
public final class GenerationPublication {
    private static final String FILE = "index-publication.json";
    private static final int VERSION = 1;
    private static final ObjectMapper JSON = new ObjectMapper();

    private GenerationPublication() {
    }

    enum Phase { CHECKING, PENDING, COMPLETE }

    record Receipt(int version, String attemptId, String targetGenerationId, String priorGenerationId,
                   Phase phase, Long cacheBytes, boolean degradedExtraction, Long graphBytes, String servingEpoch) {
        String readEpoch() {
            return servingEpoch == null ? attemptId : servingEpoch;
        }
    }

    public record State(String generation, boolean incomplete, boolean reusable, boolean degradedExtraction,
                        String epoch, String priorGeneration, boolean attributionEligible, boolean checking,
                        String servingEpoch) {
        public boolean allowsBootstrap() {
            return !incomplete && !checking && !degradedExtraction;
        }
    }

    public static State inspect(Path root) {
        return Files.isDirectory(root) ? inspectWorkspace(IndexingCoordinator.workspacePath(root)) : unindexed();
    }

    static State inspectWorkspace(Path workspace) {
        try {
            var manifest = new IndexingManifestStore().load(workspace.resolve(BundleDigest.INDEX_MANIFEST_ENTRY));
            return inspectWorkspace(workspace, manifest.map(IndexingManifest::generationId).orElse(null));
        } catch (IndexingException ex) {
            return incomplete(null, null);
        }
    }

    /**
     * Feature 451 (NEW-02): the served read's before/after inspection reads only the generation, streamed
     * ({@link IndexingManifestStore#generationId}), instead of binding the manifest twice per read. Scoped to
     * {@link #readVerified} on purpose (diff gate, Opus I1): the reader checks syntax and the generation, not
     * the rest of the schema. Most read bodies then bind the full manifest themselves (their status); some do
     * not (query_graph, explain_stack_trace), and those now serve the receipt-verified generation over a
     * schema-invalid manifest -- accepted in spec 451 (Opus I2). Every other caller --
     * indexing reuse, bootstrap, snapshot import -- keeps {@link #inspect(Path)}'s full bind, so a
     * schema-invalid manifest still reads as incomplete there and a non-forced re-index still rebuilds.
     */
    private static State inspectForRead(Path root) {
        if (!Files.isDirectory(root)) {
            return unindexed();
        }
        Path workspace = IndexingCoordinator.workspacePath(root);
        try {
            return inspectWorkspace(workspace,
                    new IndexingManifestStore().generationId(workspace.resolve(BundleDigest.INDEX_MANIFEST_ENTRY)));
        } catch (IndexingException ex) {
            return incomplete(null, null);
        }
    }

    public static State inspect(Path root, IndexingManifest manifest) {
        if (manifest == null && !Files.isDirectory(root)) {
            return unindexed();
        }
        return inspectWorkspace(IndexingCoordinator.workspacePath(root), manifest == null ? null : manifest.generationId());
    }

    /**
     * Feature 438: how inspection reads the receipt. Production passes {@link #load}; a test passes a
     * reader that performs a real receipt transition between reads. A parameter, not a static hook,
     * per feature 357 (no static mutable test state in production source).
     */
    @FunctionalInterface
    interface ReceiptReader {
        Receipt read(Path workspace) throws IOException;
    }

    private static State inspectWorkspace(Path workspace, String generation) {
        return inspectWorkspace(workspace, generation, GenerationPublication::load);
    }

    /**
     * Feature 438: rounds of evaluate-then-confirm. One in-flight no-op transition needs two; the third
     * absorbs a back-to-back COMPLETE→CHECKING→COMPLETE. A receipt still changing after that is treated as
     * genuinely unstable. No sleep, no wait: at most this many evaluations and one more receipt read.
     */
    static final int CONFIRMATION_ROUNDS = 3;

    /**
     * The verdict is derived wholly from ONE receipt: the candidate a following read confirms unchanged.
     * A change between the reads that is a no-op verification transition — both receipts present, neither
     * PENDING, same target generation, same serving epoch — cannot alter what readers are served, so the
     * newer receipt becomes the candidate and is evaluated afresh (its phase, attempt epoch, cache and
     * extents all re-checked). Any other change, or a budget exhausted by churn, is incomplete with the
     * pre-438 attribution. Before 438 a single change of any kind was incomplete, so a forced reindex's
     * {@code beginChecking} made an unchanged generation unreadable mid-inspection (the 427/429 flake).
     */
    static State inspectWorkspace(Path workspace, String generation, ReceiptReader reader) {
        try {
            Receipt candidate = reader.read(workspace);
            for (int round = 1; ; round++) {
                State verdict = evaluate(workspace, generation, candidate);
                if (verdict.incomplete() || verdict.generation() == null) {
                    return verdict;
                }
                Receipt confirmation = reader.read(workspace);
                if (Objects.equals(candidate, confirmation)) {
                    return verdict;
                }
                if (round == CONFIRMATION_ROUNDS || !noOpTransition(candidate, confirmation)) {
                    return incomplete(candidate == null ? null : candidate.attemptId(),
                            candidate == null ? generation : candidate.priorGenerationId());
                }
                candidate = confirmation;
            }
        } catch (IOException | RuntimeException ex) {
            return incomplete(null, generation);
        }
    }

    /** The pre-438 checks, against one receipt only. Incomplete and unindexed verdicts need no confirmation. */
    private static State evaluate(Path workspace, String generation, Receipt receipt) {
        if (receipt != null && receipt.phase() == Phase.PENDING) {
            return incomplete(receipt.attemptId(), receipt.priorGenerationId());
        }
        if (generation == null) {
            return receipt == null ? unindexed() : incomplete(receipt.attemptId(), receipt.targetGenerationId());
        }
        if (receipt != null && !graphExtentMatches(workspace, receipt.graphBytes())
                || !servingMatches(workspace, generation)
                || (receipt != null && !generation.equals(receipt.targetGenerationId()))) {
            return incomplete(receipt == null ? null : receipt.attemptId(),
                    receipt == null ? generation : receipt.priorGenerationId());
        }
        boolean degraded = receipt != null && receipt.degradedExtraction();
        boolean verifiedCache = receipt != null && receipt.cacheBytes() != null && !degraded
                && cacheMatches(workspace, generation, receipt.cacheBytes());
        return new State(generation, false, verifiedCache && receipt.phase() == Phase.COMPLETE, degraded,
                receipt == null ? generation : receipt.attemptId(), generation, verifiedCache,
                receipt != null && receipt.phase() == Phase.CHECKING,
                receipt == null ? generation : receipt.readEpoch());
    }

    /** beginChecking and completeCheck: what readers are served is unchanged (same target, same serving epoch). */
    private static boolean noOpTransition(Receipt from, Receipt to) {
        return from != null && to != null && from.phase() != Phase.PENDING && to.phase() != Phase.PENDING
                && from.targetGenerationId().equals(to.targetGenerationId())
                && Objects.equals(from.readEpoch(), to.readEpoch());
    }

    private static final ThreadLocal<Path> READING = new ThreadLocal<>();

    /** Feature 442: true while this thread is inside a verified read of {@code root}, whose load is not a commit. */
    public static boolean verifiedReadInFlight(Path root) {
        return root != null && root.equals(READING.get());
    }

    /** Reject a read if its live generation changed anywhere in the operation. */
    public static <T> T readVerified(Path root, java.util.function.Supplier<T> operation) {
        return readVerified(root, state -> {}, operation);
    }

    public static <T> T readVerified(Path root, java.util.function.Consumer<State> bind,
            java.util.function.Supplier<T> operation) {
        Path outer = READING.get();
        if (root == null || root.equals(outer)) {
            return operation.get();
        }
        State before = inspectForRead(root);
        if (before.incomplete() || before.generation() == null && hasReceipt(root)) {
            throw failure(before.priorGeneration(), "read", null);
        }
        READING.set(root);
        try {
            bind.accept(before);
            T result = operation.get();
            State after = inspectForRead(root);
            if (after.incomplete() || !Objects.equals(before.servingEpoch(), after.servingEpoch())
                    || !Objects.equals(before.generation(), after.generation())) {
                throw failure(before.generation(), "read_generation_changed", null);
            }
            return result;
        } finally {
            if (outer == null) {
                READING.remove();
            } else {
                READING.set(outer);
            }
        }
    }

    public static boolean readableSurvivors(io.effective.retrieval.core.api.model.RetrievalStatus status) {
        return status.artifactGenerationId() != null
                && status.artifactGenerationId().equals(status.graphGenerationId())
                && status.diagnostics().stream().anyMatch(d -> IndexDiagnosticCodes.ARTIFACT_EXTRACTION_INCOMPLETE.equals(d.code()));
    }

    public static boolean writeUncertain(Path root) {
        try {
            Receipt receipt = load(IndexingCoordinator.workspacePath(root));
            return receipt != null && receipt.phase() == Phase.PENDING;
        } catch (IOException | RuntimeException ex) {
            return true;
        }
    }

    /** Read-only snapshot barrier. Ordinary async index jobs keep their existing status vocabulary. */
    public static boolean snapshotRecoveryPending(Path root) {
        Path workspace = IndexingCoordinator.workspacePath(root);
        return Files.exists(workspace.resolve(SnapshotImportTransaction.DIRECTORY), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                && writeUncertain(root);
    }

    /** The prior ID in State is for failure attribution. Only the receipt records a real predecessor. */
    public static boolean hasPredecessor(Path root, String generation) {
        try {
            Receipt receipt = load(IndexingCoordinator.workspacePath(root));
            if (receipt != null && receipt.phase() == Phase.COMPLETE
                    && generation.equals(receipt.targetGenerationId()) && !receipt.degradedExtraction()) {
                return receipt.priorGenerationId() != null && !receipt.priorGenerationId().isBlank();
            }
        } catch (IOException ex) {
            throw failure(generation, "read", ex);
        }
        throw failure(generation, "read", null);
    }

    public static boolean hasReceipt(Path root) {
        return Files.isDirectory(root) && hasWorkspaceReceipt(IndexingCoordinator.workspacePath(root));
    }

    static boolean hasWorkspaceReceipt(Path workspace) {
        return !Files.notExists(receiptPath(workspace));
    }

    public static io.effective.retrieval.core.api.model.RetrievalStatus unavailable(Path root, State state) {
        return io.effective.retrieval.core.api.model.RetrievalStatus.async("FAILED", root.toString(), null,
                null, null, "STALE", java.time.Instant.now(), null, null, null, 0,
                List.of(failure(state.priorGeneration(), "read", null).diagnostic()), null);
    }

    private static State unindexed() {
        return new State(null, false, false, false, null, null, false, false, null);
    }

    private static State incomplete(String epoch, String prior) {
        return new State(null, true, false, false, epoch, prior, false, false, null);
    }

    static Receipt beginChecking(Path workspace, State prior) {
        if (!prior.reusable()) {
            return null;
        }
        try {
            Receipt complete = load(workspace);
            if (complete == null || !prior.epoch().equals(complete.attemptId())) {
                throw failure(prior.generation(), "checking", null);
            }
            Receipt checking = new Receipt(VERSION, UUID.randomUUID().toString(), prior.generation(),
                    prior.generation(), Phase.CHECKING, complete.cacheBytes(), false, complete.graphBytes(),
                    complete.readEpoch());
            write(workspace, checking);
            return checking;
        } catch (IOException ex) {
            throw failure(prior.generation(), "checking", ex);
        }
    }

    static void completeCheck(Path workspace, Receipt checking) {
        if (checking == null || !graphExtentMatches(workspace, checking.graphBytes())
                || !servingMatches(workspace, checking.targetGenerationId())
                || !cacheMatches(workspace, checking.targetGenerationId(), checking.cacheBytes())) {
            throw failure(checking == null ? null : checking.targetGenerationId(), "no_op_verification", null);
        }
        write(workspace, new Receipt(VERSION, checking.attemptId(), checking.targetGenerationId(),
                checking.priorGenerationId(), Phase.COMPLETE, checking.cacheBytes(), false, checking.graphBytes(),
                checking.readEpoch()));
    }

    static Receipt begin(Path workspace, String target, String prior) {
        return begin(workspace, target, prior, UUID.randomUUID().toString());
    }

    static Receipt begin(Path workspace, String target, String prior, String attempt) {
        Receipt receipt = new Receipt(VERSION, attempt, target, prior,
                Phase.PENDING, null, false, null, null);
        write(workspace, receipt);
        return receipt;
    }

    static void complete(Path workspace, Receipt pending, boolean degradedExtraction) {
        String target = pending.targetGenerationId();
        try {
            IndexingManifest manifest = new IndexingManifestStore().load(workspace.resolve("index-manifest.json"))
                    .orElseThrow();
            if (!target.equals(manifest.generationId()) || !servingMatches(workspace, target)) {
                throw failure(target, "verification", null);
            }
            Long bytes = degradedExtraction ? null : Files.size(FileFactCache.cachePath(workspace));
            if (bytes != null && !cacheMatches(workspace, target, bytes)) {
                throw failure(target, "cache", null);
            }
            write(workspace, new Receipt(VERSION, pending.attemptId(), target, pending.priorGenerationId(),
                    Phase.COMPLETE, bytes, degradedExtraction, Files.size(graphPath(workspace)), pending.attemptId()));
        } catch (IOException ex) {
            throw failure(target, "verification", ex);
        }
    }

    static void completeImport(Path workspace, Receipt pending, boolean degradedExtraction, long graphBytes)
            throws IOException {
        requirePendingImport(workspace, pending);
        verifyImportServing(workspace, pending.targetGenerationId(), graphBytes);
        write(workspace, new Receipt(VERSION, pending.attemptId(), pending.targetGenerationId(),
                pending.priorGenerationId(), Phase.COMPLETE, null, degradedExtraction, graphBytes, pending.attemptId()));
    }

    static void completeImportRollback(Path workspace, Receipt pending, String prior, String rollbackEpoch,
            long graphBytes, boolean degradedExtraction) throws IOException {
        requirePendingImport(workspace, pending);
        write(workspace, new Receipt(VERSION, rollbackEpoch, prior, prior,
                Phase.COMPLETE, null, degradedExtraction, graphBytes, rollbackEpoch));
    }

    static void verifyImportServing(Path workspace, String generation, Long graphBytes) throws IOException {
        verifySnapshotServing(workspace, generation, graphBytes, LuceneArtifactSearch.bundleCommitGeneration(workspace));
    }

    static void verifyRestoredServing(Path workspace, String generation, Long graphBytes) throws IOException {
        // The journal restores the prior files themselves. Re-attest with the same read proof that
        // admitted G1, including existing workspaces whose committed segments use local links.
        verifySnapshotServing(workspace, generation, graphBytes, LuceneArtifactSearch.liveCommitGeneration(workspace));
    }

    private static void verifySnapshotServing(Path workspace, String generation, Long graphBytes,
            java.util.Optional<String> liveCommit) throws IOException {
        var manifest = new IndexingManifestStore().load(workspace.resolve(BundleDigest.INDEX_MANIFEST_ENTRY));
        if (manifest.filter(index -> generation.equals(index.generationId())).isEmpty()
                || liveCommit.filter(generation::equals).isEmpty()
                || !servingGraphMatches(workspace, generation) || !graphExtentMatches(workspace, graphBytes)) {
            throw new IOException("Cannot attest restored or imported serving generation");
        }
    }

    static void restoreImportReceipt(Path workspace, Receipt pending, Path backup) throws IOException {
        requirePendingImport(workspace, pending);
        if (backup == null) {
            Files.deleteIfExists(receiptPath(workspace));
            return;
        }
        Path temporary = Files.createTempFile(backup.getParent(), "restored-receipt-", ".tmp");
        try {
            Files.copy(backup, temporary, StandardCopyOption.REPLACE_EXISTING);
            try (var file = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                file.force(true);
            }
            Files.move(temporary, receiptPath(workspace), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void requirePendingImport(Path workspace, Receipt pending) throws IOException {
        if (pending.phase() != Phase.PENDING || !pending.equals(load(workspace))) {
            throw new IOException("Snapshot import receipt no longer matches the pending attempt");
        }
    }

    static boolean servingMatches(Path workspace, String generation) {
        return generation != null && LuceneArtifactSearch.liveCommitGeneration(workspace).filter(generation::equals).isPresent()
                && servingGraphMatches(workspace, generation);
    }

    private static boolean servingGraphMatches(Path workspace, String generation) {
        return GraphSnapshotStore.peekGenerations(graphPath(workspace))
                .filter(ids -> generation.equals(ids.artifactGenerationId())
                        && generation.equals(ids.graphGenerationId())).isPresent();
    }

    private static Path graphPath(Path workspace) {
        return workspace.resolve("graph-snapshot.json");
    }

    private static boolean graphExtentMatches(Path workspace, Long bytes) {
        try {
            return bytes != null && bytes == Files.size(graphPath(workspace));
        } catch (IOException ex) {
            return false;
        }
    }

    private static boolean cacheMatches(Path workspace, String generation, long bytes) {
        try {
            return bytes == Files.size(FileFactCache.cachePath(workspace))
                    && FileFactCache.peekHeader(workspace).filter(h -> generation.equals(h.ownerGenerationId())).isPresent();
        } catch (IOException ex) {
            return false;
        }
    }

    static Path receiptPath(Path workspace) {
        return workspace.resolve(FILE);
    }

    static Receipt load(Path workspace) throws IOException {
        Path file = receiptPath(workspace);
        if (Files.notExists(file)) {
            return null;
        }
        Receipt receipt = JSON.readValue(file.toFile(), Receipt.class);
        if (receipt == null || receipt.version() != VERSION || receipt.attemptId() == null
                || receipt.targetGenerationId() == null || receipt.phase() == null) {
            throw new IOException("Invalid index publication receipt");
        }
        return receipt;
    }

    private static void write(Path workspace, Receipt receipt) {
        Path temporary = null;
        try {
            Files.createDirectories(workspace);
            temporary = Files.createTempFile(workspace, "index-publication-", ".tmp");
            JSON.writeValue(temporary.toFile(), receipt);
            try (var file = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                file.force(true);
            }
            Files.move(temporary, receiptPath(workspace), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            throw failure(receipt.targetGenerationId(), "receipt", ex);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException cleanupFailure) {
                    java.util.logging.Logger.getLogger(GenerationPublication.class.getName()).log(
                            java.util.logging.Level.FINE, "Unable to delete temporary publication receipt",
                            cleanupFailure);
                }
            }
        }
    }

    public static IndexAttemptFailure failure(String generation, String stage, Throwable cause) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("stage", stage);
        if ("read_generation_changed".equals(stage)) {
            details.put("reason", "generation_changed");
        }
        if (generation != null) {
            details.put("attemptedGenerationId", generation);
        }
        return new IndexAttemptFailure(new Diagnostic("index.publication_incomplete", DiagnosticSeverity.ERROR,
                "Cannot verify a complete index publication.", List.of(), null, List.of(),
                "Wait for the active writer or retry ordinary reindexing.",
                generation == null ? "not-indexed" : generation, "indexing-coordinator", details), cause);
    }
}
