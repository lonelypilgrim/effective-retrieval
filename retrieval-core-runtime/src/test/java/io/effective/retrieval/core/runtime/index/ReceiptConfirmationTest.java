package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.index.GenerationPublication.Phase;
import io.effective.retrieval.core.runtime.index.GenerationPublication.Receipt;
import io.effective.retrieval.core.runtime.index.GenerationPublication.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 438: publication inspection must confirm the receipt it reports. A no-op verification
 * transition (COMPLETE→CHECKING, CHECKING→COMPLETE: same target generation, same serving epoch) that
 * lands between an inspection's receipt reads must not make an unchanged generation look incomplete;
 * every genuine change must still do so. Each transition is a real receipt write performed by
 * {@link TransitionReader} immediately before the chosen read, against a real indexed generation.
 */
class ReceiptConfirmationTest {
    /** The plan's confirmation budget: 3 evaluations, so at most 4 receipt reads per inspection. */
    private static final int MAX_READS = 4;
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path root;

    // ---- US1: bounded no-op transitions are absorbed (RED before the fix) -------------------------

    @Test
    void completeToCheckingBetweenReadsReportsTheCheckingReceiptAsComplete() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, this::beginChecking);

            State state = inspect(fixture, reader);

            Receipt checking = reader.written.get(0);
            assertThat(checking.phase()).isEqualTo(Phase.CHECKING);
            assertThat(state.incomplete()).isFalse();
            assertThat(state.generation()).isEqualTo(complete.targetGenerationId());
            assertThat(state.checking()).isTrue();
            assertThat(state.reusable()).as("a CHECKING receipt is never reusable (FR-005)").isFalse();
            assertThat(state.epoch()).isEqualTo(checking.attemptId()).isNotEqualTo(complete.attemptId());
            assertThat(state.servingEpoch()).isEqualTo(complete.readEpoch());
            assertThat(reader.reads).isEqualTo(3);
        }
    }

    @Test
    void checkingToCompleteBetweenReadsReportsWhatTheResultingReceiptReports() throws Exception {
        try (var fixture = indexed()) {
            Receipt checking = beginChecking();
            var reader = new TransitionReader().on(2, () -> completeCheck(checking));

            State state = inspect(fixture, reader);

            assertThat(reader.written).singleElement().satisfies(r -> assertThat(r.phase()).isEqualTo(Phase.COMPLETE));
            assertThat(state.incomplete()).isFalse();
            assertThat(state).isEqualTo(inspect(fixture, new TransitionReader()));
            assertThat(state.reusable()).isTrue();
            assertThat(state.checking()).isFalse();
        }
    }

    @Test
    void twoNoOpTransitionsConfirmOnTheFinalRound() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, this::beginChecking)
                    .on(3, () -> completeCheck(lastChecking));

            State state = inspect(fixture, reader);

            assertThat(state.incomplete()).isFalse();
            assertThat(reader.fired).isEqualTo(2);
            assertThat(state.reusable()).isTrue();
            assertThat(state.servingEpoch()).isEqualTo(complete.readEpoch());
            assertThat(reader.reads).isEqualTo(MAX_READS);
        }
    }

    @Test
    void noOpChurnOnEveryReadExhaustsTheBudgetAsIncomplete() throws Exception {
        try (var fixture = indexed()) {
            var reader = churn(new TransitionReader());

            State state = inspect(fixture, reader);

            assertThat(state.incomplete()).as("a receipt that never settles is not confirmed (FR-004)").isTrue();
            assertThat(state.generation()).isNull();
            assertThat(state.reusable()).isFalse();
            // Reads: COMPLETE, CHECKING (adopted), COMPLETE' (adopted), CHECKING' -> budget spent while
            // confirming COMPLETE', so the attribution is that last adopted candidate's.
            Receipt lastAdopted = reader.written.get(1);
            assertThat(lastAdopted.phase()).isEqualTo(Phase.COMPLETE);
            assertThat(state.epoch()).isEqualTo(lastAdopted.attemptId());
            assertThat(state.priorGeneration()).isEqualTo(lastAdopted.priorGenerationId());
        }
    }

    @Test
    void exhaustionStopsAfterExactlyThreeEvaluationsAndFourReads() throws Exception {
        try (var fixture = indexed()) {
            var reader = churn(new TransitionReader());

            inspect(fixture, reader);

            assertThat(reader.reads).isEqualTo(MAX_READS);
            assertThat(reader.fired).isEqualTo(3);
        }
    }

    @Test
    void adoptedCandidateWithAMismatchedCacheIsReadableButNotReusable() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, () -> writeVariant(complete, complete.cacheBytes() + 1,
                    complete.degradedExtraction(), complete.graphBytes()));

            State state = inspect(fixture, reader);

            assertThat(state.incomplete()).as("a cache mismatch is not incompleteness (FR-003)").isFalse();
            assertThat(state.generation()).isEqualTo(complete.targetGenerationId());
            assertThat(state.reusable()).isFalse();
            assertThat(state.attributionEligible()).isFalse();
            assertThat(state.epoch()).isEqualTo(reader.written.get(0).attemptId());
        }
    }

    @Test
    void adoptedCandidateWithDegradedExtractionReportsDegraded() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, () -> writeVariant(complete, complete.cacheBytes(), true,
                    complete.graphBytes()));

            State state = inspect(fixture, reader);

            assertThat(state.incomplete()).isFalse();
            assertThat(state.degradedExtraction()).isTrue();
            assertThat(state.reusable()).isFalse();
            assertThat(state.allowsBootstrap()).isFalse();
        }
    }

    @Test
    void adoptedCandidateWithAMismatchedGraphExtentIsIncomplete() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, () -> writeVariant(complete, complete.cacheBytes(),
                    complete.degradedExtraction(), complete.graphBytes() + 1));

            State state = inspect(fixture, reader);

            assertThat(reader.fired).isEqualTo(1);
            assertThat(state.incomplete()).as("re-evaluation re-checks the stores against the adopted receipt")
                    .isTrue();
        }
    }

    // ---- US3: genuine changes stay incomplete (characterizations: pass before and after) ----------

    @Test
    void pendingWrittenBetweenReadsIsIncomplete() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, () -> GenerationPublication.begin(workspace(),
                    complete.targetGenerationId(), complete.targetGenerationId()));

            assertIncomplete(inspect(fixture, reader), reader, complete);
        }
    }

    @Test
    void aGenuineChangeAfterAnAdoptedCandidateIsAttributedToTheAdoptedCandidate() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, this::beginChecking)
                    .on(3, () -> GenerationPublication.begin(workspace(), complete.targetGenerationId(),
                            complete.targetGenerationId()));

            State state = inspect(fixture, reader);

            Receipt adopted = reader.written.get(0);
            assertThat(adopted.phase()).isEqualTo(Phase.CHECKING);
            assertThat(reader.written.get(1).phase()).isEqualTo(Phase.PENDING);
            assertThat(reader.fired).isEqualTo(2);
            assertThat(reader.reads).isEqualTo(3);
            assertThat(state.incomplete()).isTrue();
            assertThat(state.generation()).isNull();
            assertThat(state.reusable()).isFalse();
            assertThat(state.epoch()).isEqualTo(adopted.attemptId()).isNotEqualTo(complete.attemptId());
            assertThat(state.priorGeneration()).isEqualTo(adopted.priorGenerationId());
        }
    }

    /**
     * Every real {@code begin} mints a fresh attempt and no serving epoch, so the epoch comparison alone
     * already rejects it. FR-001 still excludes PENDING outright: a PENDING receipt that carries the prior
     * serving epoch for the same target (no writer produces one today) must not be adopted as a no-op.
     */
    @Test
    void aPendingReceiptCarryingThePriorServingEpochIsStillIncomplete() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, () -> write(new Receipt(1, UUID.randomUUID().toString(),
                    complete.targetGenerationId(), complete.targetGenerationId(), Phase.PENDING, null, false, null,
                    complete.readEpoch())));

            assertIncomplete(inspect(fixture, reader), reader, complete);
        }
    }

    @Test
    void aDifferentTargetGenerationBetweenReadsIsIncomplete() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, () -> write(new Receipt(1, UUID.randomUUID().toString(),
                    "another-generation", complete.priorGenerationId(), Phase.COMPLETE, complete.cacheBytes(),
                    false, complete.graphBytes(), complete.readEpoch())));

            assertIncomplete(inspect(fixture, reader), reader, complete);
        }
    }

    @Test
    void aCrossedSameGenerationPublicationChangesTheServingEpochAndIsIncomplete() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, () -> {
                Receipt pending = GenerationPublication.begin(workspace(), complete.targetGenerationId(),
                        complete.targetGenerationId());
                GenerationPublication.complete(workspace(), pending, false);
            });

            State state = inspect(fixture, reader);

            Receipt republished = GenerationPublication.load(workspace());
            assertThat(republished.phase()).isEqualTo(Phase.COMPLETE);
            assertThat(republished.targetGenerationId()).isEqualTo(complete.targetGenerationId());
            assertThat(republished.readEpoch()).isNotEqualTo(complete.readEpoch());
            assertIncomplete(state, reader, complete);
        }
    }

    @Test
    void aRemovedReceiptBetweenReadsIsIncomplete() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            var reader = new TransitionReader().on(2, () -> Files.delete(GenerationPublication.receiptPath(workspace())));

            assertIncomplete(inspect(fixture, reader), reader, complete);
        }
    }

    @Test
    void anUnreadableReceiptBetweenReadsIsIncomplete() throws Exception {
        try (var fixture = indexed()) {
            var reader = new TransitionReader().on(2, () -> Files.writeString(
                    GenerationPublication.receiptPath(workspace()), "{not json"));

            State state = inspect(fixture, reader);

            assertIncomplete(state, reader, null);
            assertThat(state.priorGeneration()).as("an unreadable receipt attributes the manifest generation")
                    .isEqualTo(receiptlessGeneration(fixture));
        }
    }

    @Test
    void aReceiptAppearingOverACoherentLegacyGenerationIsIncomplete() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            Files.delete(GenerationPublication.receiptPath(workspace()));
            assertThat(inspect(fixture, new TransitionReader()).incomplete())
                    .as("baseline: a coherent receipt-less generation is readable").isFalse();
            var reader = new TransitionReader().on(2, () -> write(complete));

            State state = inspect(fixture, reader);

            assertIncomplete(state, reader, null);
            assertThat(state.priorGeneration()).as("no candidate receipt: attributed to the manifest generation")
                    .isEqualTo(complete.targetGenerationId());
        }
    }

    @Test
    void aCacheMismatchWithoutATransitionStaysReadableAndNotReusable() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            writeVariant(complete, complete.cacheBytes() + 1, false, complete.graphBytes());
            var reader = new TransitionReader();

            State state = inspect(fixture, reader);

            assertThat(state.incomplete()).isFalse();
            assertThat(state.reusable()).isFalse();
            assertThat(reader.reads).isEqualTo(2);
        }
    }

    @Test
    void aPendingCandidateReturnsIncompleteWithoutAConfirmationRead() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            GenerationPublication.begin(workspace(), complete.targetGenerationId(), complete.targetGenerationId());
            var reader = new TransitionReader();

            assertThat(inspect(fixture, reader).incomplete()).isTrue();
            assertThat(reader.reads).isEqualTo(1);
        }
    }

    @Test
    void aMissingManifestWithAReceiptReturnsIncompleteWithoutAConfirmationRead() throws Exception {
        try (var fixture = indexed()) {
            var reader = new TransitionReader();

            State state = GenerationPublication.inspectWorkspace(workspace(), null, reader);

            assertThat(state.incomplete()).isTrue();
            assertThat(reader.reads).isEqualTo(1);
        }
    }

    @Test
    void aGraphExtentMismatchReturnsIncompleteWithoutAConfirmationRead() throws Exception {
        try (var fixture = indexed()) {
            Receipt complete = receipt(fixture);
            writeVariant(complete, complete.cacheBytes(), false, complete.graphBytes() + 1);
            var reader = new TransitionReader();

            assertThat(inspect(fixture, reader).incomplete()).isTrue();
            assertThat(reader.reads).isEqualTo(1);
        }
    }

    // ---- fixture -------------------------------------------------------------------------------

    private Receipt lastChecking;

    private GenerationFixture indexed() throws IOException {
        var fixture = new GenerationFixture(root);
        fixture.coordinator.index(root);
        Receipt receipt = GenerationPublication.load(workspace());
        assertThat(receipt.phase()).isEqualTo(Phase.COMPLETE);
        assertThat(GenerationPublication.inspect(root).reusable()).as("baseline COMPLETE is reusable").isTrue();
        return fixture;
    }

    private Path workspace() {
        return IndexingCoordinator.workspacePath(root);
    }

    private Receipt receipt(GenerationFixture fixture) throws IOException {
        return GenerationPublication.load(fixture.workspace());
    }

    private State inspect(GenerationFixture fixture, TransitionReader reader) {
        var manifest = fixture.manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow();
        return GenerationPublication.inspectWorkspace(workspace(), manifest.generationId(), reader);
    }

    private Receipt beginChecking() {
        Receipt checking = GenerationPublication.beginChecking(workspace(), GenerationPublication.inspect(root));
        assertThat(checking).as("beginChecking needs a reusable COMPLETE").isNotNull();
        lastChecking = checking;
        return checking;
    }

    private void completeCheck(Receipt checking) {
        GenerationPublication.completeCheck(workspace(), checking);
    }

    private TransitionReader churn(TransitionReader reader) {
        return reader.on(2, this::beginChecking).on(3, () -> completeCheck(lastChecking))
                .on(4, this::beginChecking);
    }

    private void writeVariant(Receipt base, Long cacheBytes, boolean degraded, Long graphBytes) throws IOException {
        write(new Receipt(1, UUID.randomUUID().toString(), base.targetGenerationId(), base.priorGenerationId(),
                Phase.COMPLETE, cacheBytes, degraded, graphBytes, base.readEpoch()));
    }

    private void write(Receipt receipt) throws IOException {
        Path temporary = Files.createTempFile(workspace(), "test-receipt-", ".tmp");
        JSON.writeValue(temporary.toFile(), receipt);
        Files.move(temporary, GenerationPublication.receiptPath(workspace()), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Incomplete with the pre-438 attribution (FR-003): the attempt epoch and prior generation of the
     * candidate receipt that was being confirmed (the first read, or the last adopted no-op receipt) — never of the receipt that replaced it. Re-evaluating a replacing
     * PENDING or wrong-target receipt would also be incomplete, but attributed to the wrong attempt; the
     * attribution is what tells those apart.
     */
    private static void assertIncomplete(State state, TransitionReader reader, Receipt confirming) {
        assertThat(reader.fired).as("the injected change must actually have happened").isEqualTo(1);
        assertThat(state.incomplete()).isTrue();
        assertThat(state.generation()).isNull();
        assertThat(state.reusable()).isFalse();
        if (confirming != null) {
            assertThat(state.epoch()).isEqualTo(confirming.attemptId());
            assertThat(state.priorGeneration()).isEqualTo(confirming.priorGenerationId());
        }
    }

    private String receiptlessGeneration(GenerationFixture fixture) {
        return fixture.manifests.load(IndexingCoordinator.manifestPath(root)).orElseThrow().generationId();
    }

    @FunctionalInterface
    interface Action {
        void run() throws Exception;
    }

    /**
     * Delegates to the real {@link GenerationPublication#load}; before the n-th read it performs the
     * registered real receipt write and asserts the receipt bytes on disk changed. Refuses more than
     * {@link #MAX_READS} reads, so an unbounded confirmation loop fails promptly instead of spinning.
     */
    final class TransitionReader implements GenerationPublication.ReceiptReader {
        private final Map<Integer, Action> actions = new HashMap<>();
        final List<Receipt> written = new ArrayList<>();
        final List<String> attemptIdsSeen = new ArrayList<>();
        int reads;
        int fired;

        TransitionReader on(int read, Action action) {
            actions.put(read, action);
            return this;
        }

        @Override
        public Receipt read(Path workspace) throws IOException {
            reads++;
            if (reads > MAX_READS) {
                throw new AssertionError("inspection read the receipt " + reads + " times; the budget allows "
                        + MAX_READS);
            }
            Action action = actions.get(reads);
            if (action != null) {
                Path file = GenerationPublication.receiptPath(workspace);
                byte[] before = Files.exists(file) ? Files.readAllBytes(file) : null;
                try {
                    action.run();
                } catch (Exception ex) {
                    throw new AssertionError("transition failed", ex);
                }
                byte[] after = Files.exists(file) ? Files.readAllBytes(file) : null;
                assertThat(java.util.Arrays.equals(before, after)).as("transition changed the receipt").isFalse();
                fired++;
                try {
                    written.add(GenerationPublication.load(workspace));
                } catch (IOException unreadable) {
                    written.add(null);
                }
            }
            Receipt receipt = GenerationPublication.load(workspace);
            if (receipt != null) {
                attemptIdsSeen.add(receipt.attemptId());
            }
            return receipt;
        }
    }
}
