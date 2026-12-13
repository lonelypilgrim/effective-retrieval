package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the real graph projection, WCC, lineage and persistence pipeline. */
class ClusterIndexingRecoveryTest {
    private static final String GENERATION = "graph-generation-B";
    private static final String PRODUCER = "cluster-recovery-fixture";
    private static final String MALFORMED_SNAPSHOT = "{ prior cluster state was interrupted\n";
    private static final String PRIOR_LINEAGE = "{\"generationId\":\"generation-A\",\"entries\":[] }\n";
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void malformedHistoryReportsLoadErrorWithoutReplacementOrSuccessHook(@TempDir Path workspace) throws IOException {
        writeMalformedLegacyHistory(workspace);
        List<Diagnostic> diagnostics = new ArrayList<>();
        AtomicInteger hookCalls = new AtomicInteger();
        DefaultClusterIndexingStep step = step(hookCalls);

        assertDoesNotThrow(() -> step.buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add),
                "A real diagnostic sink may isolate a typed optional-cluster load failure");

        assertAll("Corrupt previous history must not be reinterpreted as a first run",
                () -> assertEquals(List.of("clustering.load_error"), diagnostics.stream().map(Diagnostic::code).toList()),
                () -> assertEquals(List.of(DiagnosticSeverity.WARN), diagnostics.stream().map(Diagnostic::severity).toList()),
                () -> assertEquals(List.of(GENERATION), diagnostics.stream().map(Diagnostic::generationId).toList()),
                () -> assertTrue(diagnostics.stream().anyMatch(d -> d.recommendedAction() != null
                        && !d.recommendedAction().isBlank()), "The unavailable history needs corrective guidance"),
                () -> assertMalformedHistoryUnchanged(workspace),
                () -> assertEquals(0, hookCalls.get(), "No new cluster commit means no API success hook"));
    }

    @Test
    void twoArgumentCallerReceivesTypedLoadFailure(@TempDir Path workspace) throws IOException {
        writeMalformedLegacyHistory(workspace);
        AtomicInteger hookCalls = new AtomicInteger();
        DefaultClusterIndexingStep step = step(hookCalls);
        assertAll("A caller without a diagnostic sink must observe the storage failure",
                () -> assertTypedLoadFailure(() -> step.buildAndPersist(connectedGraph(GENERATION), workspace)),
                () -> assertMalformedHistoryUnchanged(workspace),
                () -> assertEquals(0, hookCalls.get()));
    }

    @Test
    void fourArgumentNullSinkReceivesTypedLoadFailure(@TempDir Path workspace) throws IOException {
        writeMalformedLegacyHistory(workspace);
        AtomicInteger hookCalls = new AtomicInteger();
        DefaultClusterIndexingStep step = step(hookCalls);
        assertAll("A null sink must retain the two-argument failure contract",
                () -> assertTypedLoadFailure(() -> step.buildAndPersist(connectedGraph(GENERATION), workspace, null, null)),
                () -> assertMalformedHistoryUnchanged(workspace),
                () -> assertEquals(0, hookCalls.get()));
    }

    @Test
    void blankGenerationContextKeepsTypedFailureInsteadOfInvalidDiagnostic(@TempDir Path workspace) throws IOException {
        writeMalformedLegacyHistory(workspace);
        List<Diagnostic> diagnostics = new ArrayList<>();
        AtomicInteger hookCalls = new AtomicInteger();
        DefaultClusterIndexingStep step = step(hookCalls);
        GraphSnapshot graphWithoutContext = connectedGraph(" ");
        assertAll("Missing diagnostic context must not hide or change the storage failure type",
                () -> assertTypedLoadFailure(() -> step.buildAndPersist(graphWithoutContext, workspace, null, diagnostics::add)),
                () -> assertEquals(List.of(), diagnostics),
                () -> assertMalformedHistoryUnchanged(workspace),
                () -> assertEquals(0, hookCalls.get()));
    }

    @Test
    void absentHistoryStillProducesNewLineageAndRunsHookAfterPersistence(@TempDir Path workspace) throws IOException {
        List<Diagnostic> diagnostics = new ArrayList<>();
        AtomicInteger hookCalls = new AtomicInteger();
        DefaultClusterIndexingStep step = step(hookCalls);
        step.setPostPersistHook(clusters -> {
            assertEquals(clusters, new ClusterPersistence().load(workspace).clusters(),
                    "The API success hook must see an already readable committed result");
            hookCalls.incrementAndGet();
        });

        step.buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add);

        ClusterSnapshot stored = new ClusterPersistence().load(workspace);
        var lineage = mapper.readTree(workspace.resolve("cluster-lineage.json").toFile());
        assertAll("The healthy first-run control must produce a nonempty WCC cluster",
                () -> assertEquals(GENERATION, stored.generationId()),
                () -> assertEquals(1, stored.clusterCount()),
                () -> assertEquals(3, stored.artifactCount()),
                () -> assertEquals(3, stored.memberships().size()),
                () -> assertEquals(List.of("java.class:Billing", "java.class:Orders", "java.class:Stock"),
                        stored.clusters().getFirst().memberArtifactIds().stream().sorted().toList()),
                () -> assertEquals(GENERATION, lineage.path("generationId").asText()),
                () -> assertEquals(1, lineage.path("entries").size()),
                () -> assertEquals("NEW", lineage.path("entries").get(0).path("event").asText()),
                () -> assertEquals(stored.clusters().getFirst().id(),
                        lineage.path("entries").get(0).path("newIds").get(0).asText()),
                () -> assertEquals(1, hookCalls.get()),
                () -> assertEquals(List.of(), diagnostics));
    }

    @Test
    void emptyGraphProducesValidEmptyState(@TempDir Path workspace) throws IOException {
        List<Diagnostic> diagnostics = new ArrayList<>();
        AtomicInteger hookCalls = new AtomicInteger();
        GraphSnapshot graph = new GraphSnapshotStore().build(GENERATION, GENERATION, List.of(), List.of());

        step(hookCalls).buildAndPersist(graph, workspace, null, diagnostics::add);

        ClusterSnapshot stored = new ClusterPersistence().load(workspace);
        var lineage = mapper.readTree(workspace.resolve("cluster-lineage.json").toFile());
        assertAll("An empty but successful clustering remains available",
                () -> assertEquals(new ClusterSnapshot("cluster-snapshot.v1", GENERATION, 0, 0, List.of(), Map.of()), stored),
                () -> assertEquals(GENERATION, lineage.path("generationId").asText()),
                () -> assertTrue(lineage.path("entries").isArray()),
                () -> assertEquals(0, lineage.path("entries").size()),
                () -> assertEquals(1, hookCalls.get()),
                () -> assertEquals(List.of(), diagnostics));
    }

    @Test
    void realSinkKeepsPriorCommitOnCandidateFailure(@TempDir Path workspace) throws IOException {
        step(new AtomicInteger()).buildAndPersist(connectedGraph("generation-A"), workspace);
        ClusterSnapshot prior = new ClusterPersistence().load(workspace);
        byte[] control = Files.readAllBytes(workspace.resolve("cluster-state/control.json"));
        List<Diagnostic> diagnostics = new ArrayList<>();
        AtomicInteger hooks = new AtomicInteger();
        DefaultClusterIndexingStep failing = step(hooks, failingAt(ClusterStateStore.Phase.BEFORE_STAGE));

        assertDoesNotThrow(() -> failing.buildAndPersist(connectedGraph(GENERATION), workspace,
                null, diagnostics::add));

        assertAll(() -> assertEquals(prior, new ClusterPersistence().load(workspace)),
                () -> assertArrayEquals(control, Files.readAllBytes(workspace.resolve("cluster-state/control.json"))),
                () -> assertEquals(0, hooks.get()),
                () -> assertEquals(List.of("clustering.persist_error"), codes(diagnostics)),
                () -> assertEquals(GENERATION, diagnostics.getFirst().generationId()),
                () -> assertEquals(false, diagnostics.getFirst().details().get("committed")),
                () -> assertEquals("Resolve filesystem access or path obstructions and reindex. Any prior committed history was retained.",
                        diagnostics.getFirst().recommendedAction()),
                () -> assertTrue(!mapper.writeValueAsString(diagnostics).contains("fixture-sensitive-detail")));
    }

    @Test
    void nullSinkObservesTypedPublishFailure(@TempDir Path workspace) {
        AtomicInteger hooks = new AtomicInteger();
        DefaultClusterIndexingStep failing = step(hooks, failingAt(ClusterStateStore.Phase.BEFORE_STAGE));
        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> failing.buildAndPersist(connectedGraph(GENERATION), workspace, null, null));
        assertAll(() -> assertEquals(ClusterSnapshotLoadException.Operation.PUBLISH, failure.operation()),
                () -> assertEquals(ClusterSnapshotLoadException.Category.IO, failure.category()),
                () -> assertEquals(false, failure.committed()),
                () -> assertEquals(0, hooks.get()));
    }

    @Test
    void committedProjectionSignatureMatchesTheActualStepInput(@TempDir Path workspace) {
        DefaultClusterIndexingStep step = step(new AtomicInteger());
        var graph = connectedGraph(GENERATION);
        var overrides = new ClusteringRuntimeOverrides("wcc", 1.7, 4, 17L, false);
        step.buildAndPersist(graph, workspace, overrides, diagnostic -> { });
        var loaded = new ClusterPersistence().loadDetailed(workspace);
        assertAll(() -> assertEquals(ClusterStateStore.Availability.AVAILABLE, loaded.availability()),
                () -> assertEquals(step.projectionSignature(graph, overrides).orElseThrow(),
                        loaded.projectionSignature()),
                () -> assertTrue(loaded.reference() != null),
                () -> assertEquals(GENERATION, loaded.snapshot().generationId()));
    }

    @Test
    void recoveredMatchingProjectionIsRecomputedAndRepairIsDisclosed(@TempDir Path workspace) throws IOException {
        DefaultClusterIndexingStep step = step(new AtomicInteger());
        step.buildAndPersist(connectedGraph("generation-A"), workspace);
        var prior = new ClusterPersistence().loadDetailed(workspace);
        step.buildAndPersist(connectedGraph("generation-B"), workspace);
        var damaged = new ClusterPersistence().loadDetailed(workspace);
        Files.writeString(workspace.resolve("cluster-state/slot-" + damaged.reference().slot() + ".json"), "{");
        assertEquals(ClusterStateStore.Availability.RECOVERED,
                new ClusterPersistence().loadDetailed(workspace).availability());
        List<Diagnostic> diagnostics = new ArrayList<>();
        AtomicInteger hooks = new AtomicInteger();

        step(hooks).buildAndPersist(connectedGraph("generation-C"), workspace, null, diagnostics::add);

        var repaired = new ClusterPersistence().loadDetailed(workspace);
        var control = mapper.readTree(workspace.resolve("cluster-state/control.json").toFile());
        assertAll(() -> assertEquals(ClusterStateStore.Availability.AVAILABLE, repaired.availability()),
                () -> assertEquals("generation-C", repaired.snapshot().generationId()),
                () -> assertEquals(prior.projectionSignature(), repaired.projectionSignature()),
                () -> assertEquals(prior.reference().publicationId(), control.path("previous").path("publicationId").asText()),
                () -> assertEquals(List.of("clustering.recovered"), codes(diagnostics)),
                () -> assertEquals(DiagnosticSeverity.WARN, diagnostics.getFirst().severity()),
                () -> assertEquals(1, hooks.get()),
                () -> assertTrue(repaired.lineage().stream().noneMatch(entry -> entry.event().equals("NEW")),
                        "Recovered membership is real prior lineage, not a first run"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void cleanupWarningStillCallsHookAfterReadableCommit(boolean noSink, @TempDir Path workspace) throws IOException {
        DefaultClusterIndexingStep normal = step(new AtomicInteger());
        normal.buildAndPersist(connectedGraph("generation-A"), workspace);
        var first = new ClusterPersistence().loadDetailed(workspace);
        normal.buildAndPersist(connectedGraph("generation-B"), workspace);
        Path oldSlot = workspace.resolve("cluster-state/slot-" + first.reference().slot() + ".json");
        ClusterPersistence persistence = new ClusterPersistence(new ClusterStateStore((phase, path) -> {
            if (phase == ClusterStateStore.Phase.DELETE_FILE && path.equals(oldSlot)) {
                throw new IOException("old slot cleanup blocked");
            }
        }));
        AtomicInteger hooks = new AtomicInteger();
        DefaultClusterIndexingStep step = step(hooks, persistence);
        step.setPostPersistHook(clusters -> {
            assertEquals("generation-C", new ClusterPersistence().load(workspace).generationId());
            hooks.incrementAndGet();
        });
        List<Diagnostic> diagnostics = new ArrayList<>();

        if (noSink) {
            var failure = assertThrows(ClusterSnapshotLoadException.class,
                    () -> step.buildAndPersist(connectedGraph("generation-C"), workspace));
            assertEquals(ClusterSnapshotLoadException.Operation.CLEANUP, failure.operation());
            assertTrue(failure.committed());
        } else {
            step.buildAndPersist(connectedGraph("generation-C"), workspace, null, diagnostics::add);
            assertEquals(List.of("clustering.cleanup_error"), codes(diagnostics));
            assertEquals(true, diagnostics.getFirst().details().get("committed"));
        }

        assertAll(() -> assertEquals(1, hooks.get()),
                () -> assertEquals("generation-C", new ClusterPersistence().load(workspace).generationId()),
                () -> assertTrue(Files.exists(oldSlot), "The failed cleanup leaves only an ineligible remnant"));
    }

    @Test
    void throwingHookIsACommittedHookWarningNotPersistFailure(@TempDir Path workspace) {
        DefaultClusterIndexingStep step = step(new AtomicInteger());
        AtomicInteger calls = new AtomicInteger();
        step.setPostPersistHook(clusters -> {
            calls.incrementAndGet();
            throw new IllegalStateException("fixture-sensitive-detail");
        });
        List<Diagnostic> diagnostics = new ArrayList<>();

        assertDoesNotThrow(() -> step.buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add));

        assertAll(() -> assertEquals(List.of("clustering.hook_error"), codes(diagnostics)),
                () -> assertEquals(true, diagnostics.getFirst().details().get("committed")),
                () -> assertEquals("callback", diagnostics.getFirst().details().get("category")),
                () -> assertEquals(1, calls.get()),
                () -> assertEquals(GENERATION, new ClusterPersistence().load(workspace).generationId()));
    }

    @Test
    void noSinkHookFailureRemainsTypedAfterCommit(@TempDir Path workspace) {
        DefaultClusterIndexingStep step = step(new AtomicInteger());
        step.setPostPersistHook(clusters -> { throw new IllegalStateException("hook fault"); });
        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> step.buildAndPersist(connectedGraph(GENERATION), workspace));
        assertAll(() -> assertEquals(ClusterSnapshotLoadException.Operation.HOOK, failure.operation()),
                () -> assertEquals(true, failure.committed()),
                () -> assertEquals(GENERATION, new ClusterPersistence().load(workspace).generationId()));
    }

    @Test
    void retiredHistoryResetsOnlyAfterNewCommit(@TempDir Path workspace) throws IOException {
        step(new AtomicInteger()).buildAndPersist(connectedGraph("generation-A"), workspace);
        assertTrue(new ClusterPersistence().invalidate(workspace).retired());
        List<Diagnostic> diagnostics = new ArrayList<>();
        AtomicInteger hooks = new AtomicInteger();

        step(hooks).buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add);

        var loaded = new ClusterPersistence().loadDetailed(workspace);
        var control = mapper.readTree(workspace.resolve("cluster-state/control.json").toFile());
        assertAll(() -> assertEquals(List.of("clustering.lineage_reset"), codes(diagnostics)),
                () -> assertEquals(DiagnosticSeverity.INFO, diagnostics.getFirst().severity()),
                () -> assertEquals(true, diagnostics.getFirst().details().get("committed")),
                () -> assertEquals(ClusterStateStore.Availability.AVAILABLE, loaded.availability()),
                () -> assertTrue(control.path("previous").isNull() || control.path("previous").isMissingNode()),
                () -> assertEquals(List.of("NEW"), loaded.lineage().stream().map(ClusterLineageEntry::event).toList()),
                () -> assertEquals(1, hooks.get()));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void successfulResetNeedsNoDiagnosticSink(boolean fourArguments, @TempDir Path workspace) {
        step(new AtomicInteger()).buildAndPersist(connectedGraph("generation-A"), workspace);
        assertTrue(new ClusterPersistence().invalidate(workspace).retired());
        AtomicInteger hooks = new AtomicInteger();
        DefaultClusterIndexingStep step = step(hooks);
        assertDoesNotThrow(() -> {
            if (fourArguments) {
                step.buildAndPersist(connectedGraph(GENERATION), workspace, null, null);
            } else {
                step.buildAndPersist(connectedGraph(GENERATION), workspace);
            }
        });
        assertAll(() -> assertEquals(GENERATION, new ClusterPersistence().load(workspace).generationId()),
                () -> assertEquals(1, hooks.get()));
    }

    @Test
    void failedResetPreservesExactRetiredAuthorityAndEmitsNoReset(@TempDir Path workspace) throws IOException {
        step(new AtomicInteger()).buildAndPersist(connectedGraph("generation-A"), workspace);
        assertTrue(new ClusterPersistence().invalidate(workspace).retired());
        Path control = workspace.resolve("cluster-state/control.json");
        byte[] retired = Files.readAllBytes(control);
        AtomicInteger hooks = new AtomicInteger();
        List<Diagnostic> diagnostics = new ArrayList<>();

        step(hooks, failingAt(ClusterStateStore.Phase.BEFORE_STAGE))
                .buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add);

        var loaded = new ClusterPersistence().loadDetailed(workspace);
        assertAll(() -> assertArrayEquals(retired, Files.readAllBytes(control)),
                () -> assertEquals(ClusterStateStore.Availability.ABSENT, loaded.availability()),
                () -> assertTrue(loaded.intentionalReset()),
                () -> assertEquals(List.of("clustering.persist_error"), codes(diagnostics)),
                () -> assertEquals(0, hooks.get()));
    }

    @Test
    void blockedEnabledRetirementKeepsFenceAndNextRunResetsOnce(@TempDir Path workspace) throws IOException {
        step(new AtomicInteger()).buildAndPersist(connectedGraph("generation-A"), workspace);
        ClusterPersistence blocked = failingAt(ClusterStateStore.Phase.BEFORE_RETIRE);
        var retirement = blocked.invalidate(workspace);
        assertTrue(retirement.intentDurable());
        assertEquals(false, retirement.retired());
        var bytes = ownedBytes(workspace);
        AtomicInteger hooks = new AtomicInteger();
        List<Diagnostic> blockedDiagnostics = new ArrayList<>();

        step(hooks, blocked).buildAndPersist(connectedGraph(GENERATION), workspace, null, blockedDiagnostics::add);

        assertAll(() -> assertEquals(bytes, ownedBytes(workspace)),
                () -> assertEquals(List.of("clustering.invalidate_error"), codes(blockedDiagnostics)),
                () -> assertEquals(0, hooks.get()),
                () -> assertTrue(new ClusterPersistence().loadDetailed(workspace).pendingInvalidation()));
        List<Diagnostic> retried = new ArrayList<>();
        step(hooks).buildAndPersist(connectedGraph(GENERATION), workspace, null, retried::add);
        var loaded = new ClusterPersistence().loadDetailed(workspace);
        assertAll(() -> assertEquals(List.of("clustering.lineage_reset"), codes(retried)),
                () -> assertEquals(GENERATION, loaded.snapshot().generationId()),
                () -> assertEquals(List.of("NEW"), loaded.lineage().stream().map(ClusterLineageEntry::event).toList()),
                () -> assertEquals(1, hooks.get()),
                () -> assertEquals(false, loaded.pendingInvalidation()));
    }

    @Test
    void enabledRetryCannotHideFailureToForceVisibleIntent(@TempDir Path workspace) throws IOException {
        step(new AtomicInteger()).buildAndPersist(connectedGraph("generation-A"), workspace);
        var blocked = failingAt(ClusterStateStore.Phase.BEFORE_RETIRE).invalidate(workspace);
        assertTrue(blocked.intentDurable());
        var before = ownedBytes(workspace);
        AtomicInteger hooks = new AtomicInteger();
        List<Diagnostic> diagnostics = new ArrayList<>();
        var step = step(hooks, failingAt(ClusterStateStore.Phase.FORCE_DIRECTORY));

        var failure = assertThrows(ClusterSnapshotLoadException.class,
                () -> step.buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add));

        assertAll(() -> assertEquals(ClusterSnapshotLoadException.Operation.INVALIDATE, failure.operation()),
                () -> assertTrue(failure.intentVisible()),
                () -> assertEquals(false, failure.intentDurable()),
                () -> assertEquals(before, ownedBytes(workspace)),
                () -> assertEquals(0, hooks.get()),
                () -> assertEquals(List.of(), diagnostics),
                () -> assertTrue(new ClusterPersistence().loadDetailed(workspace).pendingInvalidation()));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"BEFORE_STAGE", "AFTER_SLOT_FORCE", "BEFORE_ACTIVE_CONTROL"})
    void failedPendingResetKeepsIntentUntilReplacementCommit(String boundary, @TempDir Path workspace) throws IOException {
        step(new AtomicInteger()).buildAndPersist(connectedGraph("generation-A"), workspace);
        var pending = failingAt(ClusterStateStore.Phase.BEFORE_RETIRE).invalidate(workspace);
        assertTrue(pending.intentDurable());
        Path control = workspace.resolve("cluster-state/control.json");
        byte[] intent = Files.readAllBytes(control);
        AtomicInteger hooks = new AtomicInteger();
        List<Diagnostic> diagnostics = new ArrayList<>();

        step(hooks, failingAt(ClusterStateStore.Phase.valueOf(boundary)))
                .buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add);

        var loaded = new ClusterPersistence().loadDetailed(workspace);
        assertAll(() -> assertArrayEquals(intent, Files.readAllBytes(control)),
                () -> assertEquals(ClusterStateStore.Availability.UNAVAILABLE, loaded.availability()),
                () -> assertTrue(loaded.pendingInvalidation()),
                () -> assertEquals(List.of("clustering.persist_error"), codes(diagnostics)),
                () -> assertEquals(true, diagnostics.getFirst().details().get("intentVisible")),
                () -> assertEquals(true, diagnostics.getFirst().details().get("intentDurable")),
                () -> assertEquals("Previous cluster history was intentionally retired; its replacement is still pending. Resolve filesystem access or path obstructions and reindex to complete the reset.",
                        diagnostics.getFirst().recommendedAction()),
                () -> assertEquals(0, hooks.get()));
        assertEquals(false, Files.exists(workspace.resolve("cluster-snapshot.json")), "old history was retired");
        diagnostics.clear();
        step(hooks).buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add);
        var repaired = new ClusterPersistence().loadDetailed(workspace);
        assertAll(() -> assertEquals(ClusterStateStore.Availability.AVAILABLE, repaired.availability()),
                () -> assertEquals(GENERATION, repaired.snapshot().generationId()),
                () -> assertEquals(List.of("clustering.lineage_reset"), codes(diagnostics)),
                () -> assertEquals(List.of("NEW"), repaired.lineage().stream().map(ClusterLineageEntry::event).toList()),
                () -> assertEquals(1, hooks.get()),
                () -> assertTrue(mapper.readTree(control.toFile()).path("previous").isNull()));
    }

    @Test
    void pendingResetPostcommitFailureStillRunsHookAndDisclosesReset(@TempDir Path workspace) throws IOException {
        step(new AtomicInteger()).buildAndPersist(connectedGraph("generation-A"), workspace);
        assertTrue(failingAt(ClusterStateStore.Phase.BEFORE_RETIRE).invalidate(workspace).intentDurable());
        AtomicInteger hooks = new AtomicInteger();
        List<Diagnostic> diagnostics = new ArrayList<>();

        step(hooks, failingAt(ClusterStateStore.Phase.AFTER_ACTIVE_CONTROL))
                .buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add);

        var state = new ClusterPersistence().loadDetailed(workspace);
        assertEquals(ClusterStateStore.Availability.AVAILABLE, state.availability());
        assertEquals(GENERATION, state.snapshot().generationId());
        assertEquals(List.of("clustering.lineage_reset", "clustering.cleanup_error"), codes(diagnostics));
        assertEquals(true, diagnostics.getLast().details().get("committed"));
        assertEquals(1, hooks.get());
    }

    @Test
    void pendingResetRetirementForceFailureIsOnlyInvalidateWarning(@TempDir Path workspace) throws IOException {
        step(new AtomicInteger()).buildAndPersist(connectedGraph("generation-A"), workspace);
        assertTrue(failingAt(ClusterStateStore.Phase.BEFORE_RETIRE).invalidate(workspace).intentDurable());
        byte[] intent = Files.readAllBytes(workspace.resolve("cluster-state/control.json"));
        var retiring = new java.util.concurrent.atomic.AtomicBoolean();
        var store = new ClusterStateStore((phase, path) -> {
            if (phase == ClusterStateStore.Phase.AFTER_INTENT_DURABLE) { retiring.set(true); }
            if (phase == ClusterStateStore.Phase.FORCE_DIRECTORY && retiring.get()) { throw new IOException("retire force"); }
            if (phase == ClusterStateStore.Phase.BEFORE_STAGE) { throw new AssertionError("must not stage after retirement error"); }
        });
        AtomicInteger hooks = new AtomicInteger();
        List<Diagnostic> diagnostics = new ArrayList<>();

        step(hooks, new ClusterPersistence(store)).buildAndPersist(connectedGraph(GENERATION), workspace, null, diagnostics::add);

        assertEquals(List.of("clustering.invalidate_error"), codes(diagnostics));
        assertEquals(true, diagnostics.getFirst().details().get("intentDurable"));
        assertEquals(false, diagnostics.getFirst().details().get("committed"));
        assertEquals(0, hooks.get());
        assertArrayEquals(intent, Files.readAllBytes(workspace.resolve("cluster-state/control.json")));
        assertTrue(new ClusterPersistence().loadDetailed(workspace).pendingInvalidation());
    }

    private static void assertTypedLoadFailure(org.junit.jupiter.api.function.Executable action) {
        var failure = assertThrows(ClusterSnapshotLoadException.class, action);
        assertAll(() -> assertEquals(ClusterSnapshotLoadException.Operation.LOAD, failure.operation()),
                () -> assertEquals(ClusterSnapshotLoadException.Category.CORRUPT, failure.category()),
                () -> assertEquals(false, failure.committed()));
    }

    private static ClusterPersistence failingAt(ClusterStateStore.Phase failurePhase) {
        return new ClusterPersistence(new ClusterStateStore((phase, path) -> {
            if (phase == failurePhase) {
                throw new IOException("fixture-sensitive-detail");
            }
        }));
    }

    private static List<String> codes(List<Diagnostic> diagnostics) {
        return diagnostics.stream().map(Diagnostic::code).toList();
    }

    private static Map<String, String> ownedBytes(Path workspace) throws IOException {
        Map<String, String> result = new java.util.TreeMap<>();
        try (var paths = Files.walk(workspace)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                result.put(workspace.relativize(path).toString(),
                        java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
            }
        }
        return result;
    }

    private static DefaultClusterIndexingStep step(AtomicInteger hooks, ClusterPersistence persistence) {
        var scope = new ClusteringLinkScope(Map.of("calls", LinkTypeTier.STRUCTURAL_STRONG),
                Map.of("java.class", "java-source"));
        var step = new DefaultClusterIndexingStep(scope, ClusteringConfig.defaults().withAlgorithm("wcc"), persistence);
        step.setPostPersistHook(clusters -> hooks.incrementAndGet());
        return step;
    }

    private static DefaultClusterIndexingStep step(AtomicInteger hookCalls) {
        var scope = new ClusteringLinkScope(Map.of("calls", LinkTypeTier.STRUCTURAL_STRONG),
                Map.of("java.class", "java-source"));
        var step = new DefaultClusterIndexingStep(scope, ClusteringConfig.defaults().withAlgorithm("wcc"));
        step.setPostPersistHook(clusters -> hookCalls.incrementAndGet());
        return step;
    }

    private static void writeMalformedLegacyHistory(Path workspace) throws IOException {
        // No call to the writer: there must be no newer authoritative state hiding this legacy damage.
        Files.writeString(workspace.resolve("cluster-snapshot.json"), MALFORMED_SNAPSHOT);
        Files.writeString(workspace.resolve("cluster-lineage.json"), PRIOR_LINEAGE);
    }

    private static void assertMalformedHistoryUnchanged(Path workspace) throws IOException {
        assertAll("Neither member of the malformed prior history may be replaced",
                () -> assertArrayEquals(MALFORMED_SNAPSHOT.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        Files.readAllBytes(workspace.resolve("cluster-snapshot.json"))),
                () -> assertArrayEquals(PRIOR_LINEAGE.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        Files.readAllBytes(workspace.resolve("cluster-lineage.json"))));
    }

    private static GraphSnapshot connectedGraph(String graphGeneration) {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        List<String> names = List.of("Orders", "Billing", "Stock");
        Evidence evidence = new Evidence(PRODUCER, "Orders.java", 1, 3, "", "fixture call", Confidence.EXACT);
        for (String name : names) {
            artifacts.add(new Artifact("java.class:" + name, "java.class", "shop", name, "shop." + name,
                    "Shop service " + name, "", name + ".java:1", Map.of(), PRODUCER, GENERATION, List.of(evidence)));
        }
        for (int source = 0; source < names.size(); source++) {
            for (int target = source + 1; target < names.size(); target++) {
                links.add(new Link("call-" + source + "-" + target, "java.class:" + names.get(source),
                        "java.class:" + names.get(target), "calls", Confidence.EXACT, "direct call", Map.of(),
                        PRODUCER, GENERATION, List.of(evidence)));
            }
        }
        return new GraphSnapshotStore().build(graphGeneration, graphGeneration, artifacts, links);
    }
}
