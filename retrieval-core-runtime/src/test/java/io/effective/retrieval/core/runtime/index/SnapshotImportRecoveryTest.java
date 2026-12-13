package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static io.effective.retrieval.core.runtime.index.GenerationFixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnapshotImportRecoveryTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir Path testDirectory;

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"before-lucene", "after-lucene", "before-graph", "after-graph",
            "before-manifest", "after-manifest", "before-complete"})
    void realPromotionFaultsRestorePriorOrKeepCommittedTarget(String stage) throws Exception {
        var fixture = fixture(true);
        var store = store(boundary -> {
            if (boundary.equals(stage)) {
                throw new IOException("injected at " + stage);
            }
        });

        assertThatThrownBy(() -> store.importInto(fixture.bundle(), fixture.workspace(), true))
                .isExactlyInstanceOf(IOException.class).hasMessage("injected at " + stage);

        assertColdReadDoesNotMutate(fixture);
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        assertRestored(fixture, !stage.equals("before-lucene"));
    }

    @ParameterizedTest(name = "{0} at {1}")
    @CsvSource({"ACTIVE,after-lucene", "ACTIVE,after-manifest",
            "ACTIVE,before-retire-cluster-state", "ACTIVE,after-retire-cluster-state",
            "INVALIDATING,before-retire-cluster-state", "INVALIDATING,after-retire-cluster-state"})
    void killedImporterRestoresExactPriorGeneration(String mode, String stage) throws Exception {
        var fixture = fixture(true, mode);

        killImportChild(fixture, stage);

        if (stage.endsWith("retire-cluster-state")) {
            Path state = fixture.workspace().resolve("cluster-state");
            Path retained = fixture.workspace().resolve(SnapshotImportTransaction.DIRECTORY).resolve("cluster-state");
            if (stage.startsWith("after-")) {
                assertThat(state).doesNotExist();
                assertThat(SnapshotBundleTestFixtures.treeBytes(retained)).isEqualTo(fixture.priorCluster());
            } else {
                assertThat(retained).doesNotExist();
                assertThat(SnapshotBundleTestFixtures.treeBytes(state)).isEqualTo(fixture.priorCluster());
            }
        }
        assertColdReadDoesNotMutate(fixture);
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        assertRestored(fixture, true);
    }

    @Test
    void rollbackRetainsAReadablePriorCommitWithALinkedSegment() throws Exception {
        var fixture = fixture(true);
        Path segment;
        try (var members = Files.list(fixture.workspace().resolve("lucene/artifacts"))) {
            segment = members.filter(file -> file.getFileName().toString().endsWith(".cfs"))
                    .findFirst().orElseThrow();
        }
        Path retained = Files.move(segment, testDirectory.resolve("retained-compound-segment"));
        Files.createSymbolicLink(segment, retained);
        try (var reader = new GenerationFixture(fixture.target())) {
            var prior = reader.service.loadStoredIndex(fixture.target());
            assertThat(prior.freshness()).isEqualTo("FRESH");
            assertThat(prior.artifactGenerationId()).isEqualTo(fixture.prior());
        }
        assertThat(LuceneArtifactSearch.bundleCommitGeneration(fixture.workspace())).isEmpty();

        killImportChild(fixture, "after-lucene");
        assertColdReadDoesNotMutate(fixture);
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);

        assertRestored(fixture, true);
        assertThat(Files.readSymbolicLink(segment)).isEqualTo(retained);
    }

    @Test
    void killedFirstImportRestoresBlankTarget() throws Exception {
        var fixture = fixture(false);

        killImportChild(fixture, "after-lucene");

        assertColdReadDoesNotMutate(fixture);
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        var restored = GenerationPublication.inspect(fixture.target());
        assertThat(restored.generation()).isNull();
        assertThat(restored.incomplete()).isFalse();
        assertThat(GenerationPublication.hasReceipt(fixture.target())).isFalse();
        assertThat(liveInventory(fixture.workspace())).isEmpty();
        assertThat(fixture.workspace().resolve("lucene")).doesNotExist();
    }

    @Test
    void invalidAndNoOverwriteImportsDoNotRecoverPendingPublication() throws Exception {
        var fixture = fixture(true);
        killImportChild(fixture, "after-lucene");
        var interrupted = inventory(fixture.workspace(), name -> true);
        Path invalid = Files.writeString(testDirectory.resolve("invalid.bundle"), "not a ZIP");
        var store = new SnapshotBundleStore();

        assertThat(store.importInto(invalid, fixture.workspace(), true)).extracting(Diagnostic::code)
                .containsExactly("snapshot.bundle_incomplete");
        assertThat(inventory(fixture.workspace(), name -> true)).isEqualTo(interrupted);
        assertThat(store.importInto(fixture.bundle(), fixture.workspace(), false)).extracting(Diagnostic::code)
                .containsExactly("snapshot.index_exists");
        assertThat(inventory(fixture.workspace(), name -> true)).isEqualTo(interrupted);

        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        assertRestored(fixture, true);
    }

    @Test
    void interruptedSameIdAttemptRestoresPriorServingEpochAndSidecars() throws Exception {
        var fixture = fixture(true);
        Path sameId = testDirectory.resolve("same-id.bundle");
        new SnapshotBundleStore().export(fixture.workspace(), sameId, "same-id-profile");
        var store = store(stage -> {
            if ("before-complete".equals(stage)) {
                throw new IOException("interrupt exact attempt");
            }
        });

        assertThatThrownBy(() -> store.importInto(sameId, fixture.workspace(), true))
                .isExactlyInstanceOf(IOException.class).hasMessage("interrupt exact attempt");
        assertColdReadDoesNotMutate(fixture);
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        assertRestored(fixture, true);
    }

    @ParameterizedTest(name = "{0} at {1}")
    @CsvSource({"ACTIVE,after-retire-cluster-snapshot", "ACTIVE,after-retire-cluster-lineage",
            "ACTIVE,after-retire-cluster-state", "INVALIDATING,after-retire-cluster-snapshot",
            "INVALIDATING,after-retire-cluster-lineage", "INVALIDATING,after-retire-cluster-state"})
    void faultDuringClusterSidecarRetirementRestoresCleanly(String mode, String stage) throws Exception {
        var fixture = fixture(true, mode);
        var store = store(boundary -> {
            if (stage.equals(boundary)) {
                throw new IOException("sidecar retirement interrupted");
            }
        });

        assertThatThrownBy(() -> store.importInto(fixture.bundle(), fixture.workspace(), true))
                .isExactlyInstanceOf(IOException.class).hasMessage("sidecar retirement interrupted");
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        assertRestored(fixture, true);

        assertThat(new SnapshotBundleStore().importInto(fixture.bundle(), fixture.workspace(), true)).isEmpty();
        assertThat(GenerationPublication.inspect(fixture.target()).generation()).isEqualTo(fixture.incoming());
        assertClusterAbsent(fixture);
    }

    @Test
    void originallyUnattestedReceiptIsRestoredWithoutCertifyingIt() throws Exception {
        var fixture = fixture(true);
        Path receipt = fixture.workspace().resolve("index-publication.json");
        String unreadable = "{originally unreadable receipt";
        Files.writeString(receipt, unreadable);
        assertThat(GenerationPublication.inspect(fixture.target()).incomplete()).isTrue();

        killImportChild(fixture, "after-lucene");
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);

        assertThat(Files.readString(receipt)).isEqualTo(unreadable);
        var restored = GenerationPublication.inspect(fixture.target());
        assertThat(restored.generation()).isNull();
        assertThat(restored.incomplete()).isTrue();
        assertThat(liveInventory(fixture.workspace())).isEqualTo(fixture.priorLive());
    }

    @ParameterizedTest(name = "{0} at {1}")
    @CsvSource({"ACTIVE,after-restore-lucene", "ACTIVE,after-restore-cluster-snapshot",
            "ACTIVE,after-restore-cluster-lineage", "ACTIVE,after-restore-cluster-state",
            "ACTIVE,after-rollback-ready", "ACTIVE,after-restore-receipt",
            "INVALIDATING,after-restore-cluster-state", "INVALIDATING,after-rollback-ready",
            "INVALIDATING,after-restore-receipt"})
    void killedRestorationResumesWithoutManualCleanup(String mode, String stage) throws Exception {
        var fixture = fixture(true, mode);
        killImportChild(fixture, "after-manifest");

        killChild(fixture, stage, "recover");

        if (stage.equals("after-restore-cluster-state")) {
            assertThat(SnapshotBundleTestFixtures.treeBytes(fixture.workspace().resolve("cluster-state")))
                    .isEqualTo(fixture.priorCluster());
            assertThat(fixture.workspace().resolve(SnapshotImportTransaction.DIRECTORY).resolve("cluster-state"))
                    .doesNotExist();
        }
        assertColdReadDoesNotMutate(fixture);
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        assertRestored(fixture, true);
        assertThat(fixture.workspace().resolve(SnapshotImportTransaction.DIRECTORY)).doesNotExist();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"after-rollback-ready", "after-restore-receipt"})
    void interruptedBlankRestorationDistinguishesReceiptAbsenceFromPreparation(String stage) throws Exception {
        var fixture = fixture(false);
        killImportChild(fixture, "after-manifest");

        killChild(fixture, stage, "recover");
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);

        assertThat(GenerationPublication.hasReceipt(fixture.target())).isFalse();
        assertThat(GenerationPublication.inspect(fixture.target()).incomplete()).isFalse();
        assertThat(fixture.workspace().resolve(SnapshotImportTransaction.DIRECTORY)).doesNotExist();
        assertThat(fixture.workspace().resolve("lucene")).doesNotExist();
        assertThat(liveInventory(fixture.workspace())).isEmpty();
    }

    @Test
    void windowsDirectorySyncFallbackRequiresAnExistingDirectory() throws Exception {
        Path directory = Files.createDirectory(testDirectory.resolve("present"));
        SnapshotImportTransaction.forceDirectory(directory, true);
        assertThat(directory).isEmptyDirectory();
        assertThatThrownBy(() -> SnapshotImportTransaction.forceDirectory(testDirectory.resolve("missing"), true))
                .isExactlyInstanceOf(java.nio.file.NoSuchFileException.class);
        Path file = Files.writeString(testDirectory.resolve("regular"), "keep");
        assertThatThrownBy(() -> SnapshotImportTransaction.forceDirectory(file, true))
                .isExactlyInstanceOf(java.nio.file.NoSuchFileException.class);
        assertThat(file).hasContent("keep");
    }

    @Test
    void killedBlankPreparationWithoutPendingReceiptLeavesNoLiveMutation() throws Exception {
        var fixture = fixture(false);

        killImportChild(fixture, "after-journal");

        var prepared = inventory(fixture.workspace(), name -> true);
        assertThat(GenerationPublication.inspect(fixture.target()).incomplete()).isFalse();
        assertThat(GenerationPublication.hasReceipt(fixture.target())).isFalse();
        assertThat(inventory(fixture.workspace(), name -> true)).isEqualTo(prepared);
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        assertThat(fixture.workspace().resolve(SnapshotImportTransaction.DIRECTORY)).doesNotExist();
        assertThat(fixture.workspace().resolve("lucene")).doesNotExist();
        assertThat(liveInventory(fixture.workspace())).isEmpty();
    }

    @ParameterizedTest(name = "prior receipt unreadable = {0}, boundary = {1}")
    @CsvSource({"false,before-intent", "true,before-intent", "false,after-journal", "true,after-journal"})
    void killedPreparationDoesNotStrandAnUnattestedPriorPublication(boolean unreadable, String boundary)
            throws Exception {
        var fixture = fixture(true);
        Path receipt = GenerationPublication.receiptPath(fixture.workspace());
        if (unreadable) {
            Files.writeString(receipt, "{prior unreadable receipt");
        } else {
            GenerationPublication.begin(fixture.workspace(), "interrupted-ordinary-index", fixture.prior());
        }
        byte[] priorReceipt = Files.readAllBytes(receipt);

        killImportChild(fixture, boundary);

        assertColdReadDoesNotMutate(fixture);
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        assertThat(Files.readAllBytes(receipt)).isEqualTo(priorReceipt);
        assertThat(liveInventory(fixture.workspace())).isEqualTo(fixture.priorLive());
        assertThat(fixture.workspace().resolve(SnapshotImportTransaction.DIRECTORY)).doesNotExist();
        try (var paths = Files.list(fixture.workspace())) {
            assertThat(paths.map(Path::getFileName).map(Path::toString).filter(name -> name.startsWith("import-tmp-")))
                    .isEmpty();
        }
    }

    @Test
    void forcesCandidateAndPublicationEntriesBeforeRetiringRecoveryCopies() throws Exception {
        var fixture = fixture(true);
        var events = new java.util.ArrayList<String>();

        assertThat(store(events::add).importInto(fixture.bundle(), fixture.workspace(), true)).isEmpty();

        assertThat(events).containsSubsequence("after-sync-prior", "after-sync-candidate", "after-journal", "after-sync-pending",
                "before-retire-lucene", "before-retire-cluster-state", "after-retire-cluster-state",
                "after-sync-serving", "before-complete", "after-sync-complete",
                "after-complete", "after-sync-detach");
        assertThat(GenerationPublication.inspect(fixture.target()).generation()).isEqualTo(fixture.incoming());
    }

    @Test
    void forcesRestorationBeforeReadyAndReceiptBeforeDiscardingTheJournal() throws Exception {
        var fixture = fixture(true);
        killImportChild(fixture, "after-manifest");
        var events = new java.util.ArrayList<String>();

        try (var owner = new IndexWriterLock().tryAcquire(fixture.target()).orElseThrow()) {
            SnapshotImportTransaction.recover(fixture.workspace(), events::add);
        }

        assertThat(events).containsSubsequence("after-restore-lucene", "after-restore-manifest",
                "after-restore-cluster-state", "after-sync-restored", "after-rollback-ready", "after-sync-restored-receipt",
                "after-restore-receipt", "after-sync-detach");
        assertRestored(fixture, true);
    }

    @ParameterizedTest(name = "intent missing = {0}")
    @ValueSource(booleans = {false, true})
    void corruptJournalOnBlankTargetFailsClosedWithoutCreatingLiveComponents(boolean missingIntent) throws Exception {
        var fixture = fixture(false);
        killImportChild(fixture, "before-lucene");
        Path intent = fixture.workspace().resolve(SnapshotImportTransaction.DIRECTORY).resolve("intent.json");
        if (missingIntent) {
            Files.delete(intent);
        } else {
            Files.writeString(intent, "{truncated");
        }
        var interrupted = inventory(fixture.workspace(), name -> true);

        assertColdReadDoesNotMutate(fixture);
        try (var retry = new GenerationFixture(fixture.target())) {
            var result = retry.service.indexProject(fixture.target());
            assertThat(result.freshness()).isEqualTo("FAILED");
            assertThat(result.artifactGenerationId()).isNull();
            assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("index.publication_incomplete");
        }
        assertThat(inventory(fixture.workspace(), name -> true)).isEqualTo(interrupted);
        assertThat(liveInventory(fixture.workspace())).isEmpty();
        assertThat(fixture.workspace().resolve("lucene")).doesNotExist();
    }

    @Test
    void newImportIntentRecordsVersionTwoAndAllSixOwnedSlots() throws Exception {
        var fixture = fixture(true);
        interruptAfterLucene(fixture);
        ObjectNode intent = readIntent(fixture);

        assertThat(intent.path("version").intValue()).isEqualTo(2);
        assertThat(intent.path("priorSlots")).isEqualTo(JSON.valueToTree(Map.of(
                "LUCENE", true, "GRAPH", true, "MANIFEST", true,
                "CLUSTER_SNAPSHOT", true, "CLUSTER_LINEAGE", true, "CLUSTER_STATE", true)));
    }

    @ParameterizedTest(name = "v{0}, prior cluster-state present = {1}")
    @CsvSource({"1,false", "2,false", "2,true"})
    void exactSupportedIntentShapesResumeAcrossInterruptedRollback(int version, boolean clusterState)
            throws Exception {
        var fixture = fixture(true, clusterState ? "INVALIDATING" : null);
        interruptAfterLucene(fixture);
        ObjectNode intent = readIntent(fixture);
        intent.put("version", version);
        ObjectNode slots = (ObjectNode) intent.get("priorSlots");
        if (version == 1) {
            slots.remove("CLUSTER_STATE");
            assertThat(slots).isEqualTo(JSON.valueToTree(Map.of(
                    "LUCENE", true, "GRAPH", true, "MANIFEST", true,
                    "CLUSTER_SNAPSHOT", true, "CLUSTER_LINEAGE", true)));
        } else {
            slots.put("CLUSTER_STATE", clusterState);
            assertThat(slots.size()).isEqualTo(6);
        }
        JSON.writeValue(intentPath(fixture).toFile(), intent);

        // The real second process reads the old/new intent, restores the slots, and dies before
        // receipt publication. A third writer must still understand the normalized journal.
        killChild(fixture, "after-rollback-ready", "recover");
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);

        assertRestored(fixture, true);
        assertThat(fixture.workspace().resolve(SnapshotImportTransaction.DIRECTORY)).doesNotExist();
    }

    @ParameterizedTest(name = "reject {0}")
    @ValueSource(strings = {"unknown-version", "missing-version", "null-version", "string-version",
            "fractional-version", "v1-extra-slot", "v1-missing-old-slot", "v2-missing-new-slot",
            "unknown-slot", "null-slot", "string-slot", "numeric-slot", "missing-slots", "array-slots"})
    void malformedIntentVersionsAndSlotMapsNeverMutateRecoveryState(String damage) throws Exception {
        var fixture = fixture(true, "INVALIDATING");
        interruptAfterLucene(fixture);
        ObjectNode intent = readIntent(fixture);
        intent.put("version", 2);
        ObjectNode slots = (ObjectNode) intent.get("priorSlots");
        slots.put("CLUSTER_STATE", true);
        switch (damage) {
            case "unknown-version" -> intent.put("version", 3);
            case "missing-version" -> intent.remove("version");
            case "null-version" -> intent.putNull("version");
            case "string-version" -> intent.put("version", "2");
            case "fractional-version" -> intent.put("version", 2.5);
            case "v1-extra-slot" -> {
                intent.put("version", 1);
                slots.put("CLUSTER_STATE", false);
            }
            case "v1-missing-old-slot" -> {
                intent.put("version", 1);
                slots.remove("CLUSTER_STATE");
                slots.remove("GRAPH");
            }
            case "v2-missing-new-slot" -> slots.remove("CLUSTER_STATE");
            case "unknown-slot" -> {
                slots.remove("GRAPH");
                slots.put("UNOWNED_COMPONENT", true);
            }
            case "null-slot" -> slots.putNull("CLUSTER_STATE");
            case "string-slot" -> slots.put("CLUSTER_STATE", "true");
            case "numeric-slot" -> slots.put("CLUSTER_STATE", 1);
            case "missing-slots" -> intent.remove("priorSlots");
            case "array-slots" -> intent.putArray("priorSlots").add("CLUSTER_STATE");
            default -> throw new IllegalArgumentException(damage);
        }
        JSON.writeValue(intentPath(fixture).toFile(), intent);
        var interrupted = SnapshotBundleTestFixtures.treeBytes(fixture.workspace());

        try (var owner = new IndexWriterLock().tryAcquire(fixture.target()).orElseThrow()) {
            assertThatThrownBy(() -> SnapshotImportTransaction.recover(fixture.workspace()))
                    .isExactlyInstanceOf(IndexAttemptFailure.class).satisfies(error ->
                            assertThat(((IndexAttemptFailure) error).diagnostic().code())
                                    .isEqualTo("index.publication_incomplete"));
        }

        assertThat(SnapshotBundleTestFixtures.treeBytes(fixture.workspace())).isEqualTo(interrupted);
    }

    private static void interruptAfterLucene(TestWorkspace fixture) {
        var interrupted = store(stage -> {
            if (stage.equals("after-lucene")) {
                throw new IOException("retain real import journal for format recovery");
            }
        });
        assertThatThrownBy(() -> interrupted.importInto(fixture.bundle(), fixture.workspace(), true))
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("retain real import journal for format recovery");
    }

    private static Path intentPath(TestWorkspace fixture) {
        return fixture.workspace().resolve(SnapshotImportTransaction.DIRECTORY).resolve("intent.json");
    }

    private static ObjectNode readIntent(TestWorkspace fixture) throws IOException {
        return (ObjectNode) JSON.readTree(intentPath(fixture).toFile());
    }

    @Test
    void rollbackInvalidatesReadWindowEvenWhenPriorGenerationAndFilesMatch() throws Exception {
        var fixture = fixture(true);

        assertThatThrownBy(() -> GenerationPublication.readVerified(fixture.target(), () -> {
            try {
                var store = store(stage -> {
                    if ("after-lucene".equals(stage)) {
                        throw new IOException("pause read window after a real publication change");
                    }
                });
                assertThatThrownBy(() -> store.importInto(fixture.bundle(), fixture.workspace(), true))
                        .isExactlyInstanceOf(IOException.class);
                stopOrdinaryWriterBeforeItsOwnPublication(fixture);
                assertRestored(fixture, true);
                return "stale read result";
            } catch (IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        })).isExactlyInstanceOf(IndexAttemptFailure.class).satisfies(error -> {
            var failure = (IndexAttemptFailure) error;
            assertThat(failure.diagnostic().code()).isEqualTo("index.publication_incomplete");
            assertThat(failure.diagnostic().details()).containsEntry("reason", "generation_changed");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIVE", "INVALIDATING"})
    void committedImportRetiresAllClusterStateWithoutTouchingTheCache(String mode) throws Exception {
        var fixture = fixture(true, mode);

        assertThat(new SnapshotBundleStore().importInto(fixture.bundle(), fixture.workspace(), true)).isEmpty();

        assertThat(GenerationPublication.inspect(fixture.target()).generation()).isEqualTo(fixture.incoming());
        assertClusterAbsent(fixture);
        assertThat(liveInventory(fixture.workspace())).containsEntry(cacheName(fixture.workspace()),
                fixture.priorLive().get(cacheName(fixture.workspace())));
    }

    @ParameterizedTest(name = "same generation = {0}")
    @ValueSource(booleans = {false, true})
    void lostAcknowledgementKeepsTheExactCommittedAttempt(boolean sameGeneration) throws Exception {
        var fixture = fixture(true);
        String expected = sameGeneration ? fixture.prior() : fixture.incoming();
        Path bundle = fixture.bundle();
        if (sameGeneration) {
            bundle = testDirectory.resolve("same-id.bundle");
            new SnapshotBundleStore().export(fixture.workspace(), bundle, "same-id-profile");
        }
        Path source = bundle;
        var store = store(stage -> {
            if ("after-complete".equals(stage)) {
                throw new IOException("lost acknowledgement");
            }
        });

        assertThatThrownBy(() -> store.importInto(source, fixture.workspace(), true))
                .isExactlyInstanceOf(IOException.class).hasMessage("lost acknowledgement");

        var committed = GenerationPublication.inspect(fixture.target());
        assertThat(committed.generation()).isEqualTo(expected);
        assertThat(committed.servingEpoch()).isNotEqualTo(fixture.priorEpoch());
        assertThat(committed.reusable()).isFalse();
        assertThat(fixture.workspace().resolve("cluster-snapshot.json")).doesNotExist();
        assertThat(fixture.workspace().resolve("cluster-lineage.json")).doesNotExist();
        assertThat(fixture.workspace().resolve("cluster-state")).doesNotExist();
        var committedLive = liveInventory(fixture.workspace());
        stopOrdinaryWriterBeforeItsOwnPublication(fixture);
        assertThat(GenerationPublication.inspect(fixture.target()).servingEpoch())
                .isEqualTo(committed.servingEpoch());
        assertThat(liveInventory(fixture.workspace())).isEqualTo(committedLive);
    }

    private TestWorkspace fixture(boolean indexedTarget) throws IOException {
        return fixture(indexedTarget, "ACTIVE");
    }

    private TestWorkspace fixture(boolean indexedTarget, String clusterMode) throws IOException {
        Path target = testDirectory.resolve("target");
        Path workspace = IndexingCoordinator.workspacePath(target);
        String prior = null;
        try (var generation = new GenerationFixture(target)) {
            if (indexedTarget) {
                prior = generation.coordinator.index(target).generationId();
                if (clusterMode == null) {
                    SnapshotBundleTestFixtures.writeLegacyCluster(workspace, prior);
                } else {
                    SnapshotBundleTestFixtures.writeClusterState(workspace, prior, clusterMode);
                }
            }
        }
        Path source = testDirectory.resolve("source");
        Path bundle = testDirectory.resolve("incoming.bundle");
        String incoming;
        try (var generation = new GenerationFixture(source)) {
            generation.renameAlpha = true;
            generation.replacement = true;
            generation.editAlpha("incomingAlpha");
            Files.delete(source.resolve(BETA));
            incoming = generation.coordinator.index(source).generationId();
            assertThat(generation.graphIds()).containsExactlyInAnyOrder(A, C);
            new SnapshotBundleStore().export(generation.workspace(), bundle, "incoming-profile");
        }
        return new TestWorkspace(target, workspace, bundle, prior, incoming,
                GenerationPublication.inspect(target).servingEpoch(), liveInventory(workspace),
                SnapshotBundleTestFixtures.treeBytes(workspace.resolve("cluster-state")));
    }

    private static void assertColdReadDoesNotMutate(TestWorkspace fixture) throws IOException {
        var interrupted = inventory(fixture.workspace(), name -> true);
        try (var reader = new GenerationFixture(fixture.target())) {
            var status = reader.service.loadStoredIndex(fixture.target());
            if (fixture.prior() != null && fixture.prior().equals(status.artifactGenerationId())) {
                assertThat(status.graphGenerationId()).isEqualTo(fixture.prior());
                assertThat(status.freshness()).isEqualTo("FRESH");
                assertThat(liveInventory(fixture.workspace())).isEqualTo(fixture.priorLive());
            } else {
                assertThat(status.artifactGenerationId()).isNull();
                assertThat(status.graphGenerationId()).isNull();
                assertThat(status.diagnostics()).extracting(Diagnostic::code)
                        .contains("index.publication_incomplete");
            }
        }
        assertThat(inventory(fixture.workspace(), name -> true)).isEqualTo(interrupted);
    }

    /** Block the requested new index before it can publish, so only rollback can restore G1. */
    private static void stopOrdinaryWriterBeforeItsOwnPublication(TestWorkspace fixture) throws IOException {
        try (var retry = new GenerationFixture(fixture.target())) {
            retry.coordinator.withInputAccess(new ChangeDetector.InputAccess() {
                @Override
                public void visit(Path root, Predicate<Path> ignorableFailure, Consumer<Path> file)
                        throws IOException {
                    throw new IOException("stop ordinary writer before extraction");
                }
            });
            var result = retry.service.indexProject(fixture.target());
            assertThat(result.freshness()).isEqualTo("FAILED");
            assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("index.input_unreadable");
        }
    }

    private static void assertRestored(TestWorkspace fixture, boolean requireNewEpoch) throws IOException {
        var restored = GenerationPublication.inspect(fixture.target());
        assertThat(restored.generation()).as("ordinary writer restored G1 before its own failed input walk")
                .isEqualTo(fixture.prior());
        assertThat(restored.incomplete()).isFalse();
        assertThat(liveInventory(fixture.workspace())).isEqualTo(fixture.priorLive());
        assertThat(SnapshotBundleTestFixtures.treeBytes(fixture.workspace().resolve("cluster-state")))
                .as("control, current/prior/candidate slots and all staging bytes survive rollback exactly")
                .isEqualTo(fixture.priorCluster());
        if (requireNewEpoch) {
            assertThat(restored.servingEpoch()).isNotEqualTo(fixture.priorEpoch());
            assertThat(restored.reusable()).isFalse();
        }

        var search = new LuceneArtifactSearch();
        try {
            search.load(fixture.workspace());
            assertThat(search.getById(A).orElseThrow().summary()).isEqualTo("class Alpha { int originalAlpha; }");
            assertThat(search.getById(B)).isPresent();
            assertThat(search.getById(C)).isEmpty();
            var graph = new GraphSnapshotStore().load(fixture.workspace().resolve("graph-snapshot.json"));
            assertThat(graph.graphGenerationId()).isEqualTo(fixture.prior());
            assertThat(graph.linksFrom(A)).singleElement().satisfies(link -> {
                assertThat(link.id()).isEqualTo(LINK);
                assertThat(link.evidence()).extracting(Evidence::sourcePath).containsExactly(ALPHA);
            });
        } finally {
            search.close();
        }
    }

    private static void assertClusterAbsent(TestWorkspace fixture) throws IOException {
        assertThat(fixture.workspace().resolve("cluster-snapshot.json")).doesNotExist();
        assertThat(fixture.workspace().resolve("cluster-lineage.json")).doesNotExist();
        assertThat(fixture.workspace().resolve("cluster-state")).doesNotExist();
        try (var reader = new GenerationFixture(fixture.target())) {
            assertThat(reader.service.loadStoredIndex(fixture.target()).freshness()).isEqualTo("FRESH");
            assertThat(reader.service.listClusters(ListClustersRequest.defaults()).diagnostics())
                    .extracting(Diagnostic::code).containsExactly("clustering.not_indexed");
        }
    }

    private void killImportChild(TestWorkspace fixture, String stage) throws Exception {
        killChild(fixture, stage, "import");
    }

    private void killChild(TestWorkspace fixture, String stage, String operation) throws Exception {
        Path stderr = testDirectory.resolve(operation + "-child.err");
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                SnapshotImportRecoveryTest.class.getName(), fixture.bundle().toString(),
                fixture.workspace().toString(), stage, operation).redirectError(stderr.toFile()).start();
        var output = child.inputReader();
        try {
            String reached = CompletableFuture.supplyAsync(() -> {
                try {
                    String line;
                    while ((line = output.readLine()) != null) {
                        if (line.startsWith("READY ")) {
                            return line;
                        }
                    }
                    return null;
                } catch (IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }).get(30, TimeUnit.SECONDS);
            assertThat(reached).as("child stderr: %s", Files.readString(stderr)).isEqualTo("READY " + stage);
            child.destroyForcibly();
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).isNotZero();
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
            output.close();
        }
    }

    public static void main(String[] args) throws Exception {
        SnapshotBundleStore.ImportObserver observer = stage -> {
            if (stage.equals(args[2])) {
                System.out.println("READY " + stage);
                System.out.flush();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IOException(failure);
                }
            }
        };
        Path workspace = Path.of(args[1]);
        if ("recover".equals(args[3])) {
            try (var owner = new IndexWriterLock().tryAcquire(workspace.getParent()).orElseThrow()) {
                SnapshotImportTransaction.recover(workspace, observer);
            }
        } else {
            store(observer).importInto(Path.of(args[0]), workspace, true);
        }
    }

    private static SnapshotBundleStore store(SnapshotBundleStore.ImportObserver observer) {
        return new SnapshotBundleStore(Files::newInputStream, observer, BundleLimits.DEFAULT);
    }

    private static String cacheName(Path workspace) {
        return workspace.relativize(FileFactCache.cachePath(workspace)).toString();
    }

    private static Map<String, String> liveInventory(Path workspace) throws IOException {
        return inventory(workspace, name -> name.equals("graph-snapshot.json")
                || name.equals("index-manifest.json") || name.equals(cacheName(workspace))
                || name.equals("cluster-snapshot.json") || name.equals("cluster-lineage.json")
                || name.equals("cluster-state") || name.startsWith("cluster-state/")
                || name.startsWith("lucene/artifacts/") && !name.endsWith("/write.lock"));
    }

    private static Map<String, String> inventory(Path workspace, Predicate<String> includes) throws IOException {
        var result = new TreeMap<String, String>();
        if (Files.notExists(workspace)) {
            return result;
        }
        try (var paths = Files.walk(workspace)) {
            for (Path path : paths.toList()) {
                String name = workspace.relativize(path).toString();
                if (includes.test(name)) {
                    if (Files.isDirectory(path)) {
                        result.put(name, "<directory>");
                    } else {
                        try (var input = Files.newInputStream(path)) {
                            result.put(name, BundleDigest.sha256Hex(input));
                        }
                    }
                }
            }
        }
        return result;
    }

    private record TestWorkspace(Path target, Path workspace, Path bundle, String prior, String incoming,
                                 String priorEpoch, Map<String, String> priorLive,
                                 Map<String, String> priorCluster) {}
}
