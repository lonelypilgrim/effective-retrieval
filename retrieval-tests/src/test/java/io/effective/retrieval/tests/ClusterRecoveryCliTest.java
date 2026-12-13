package io.effective.retrieval.tests;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.cluster.core.ClusterStateStore;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;

/** Real indexing -> authoritative cluster files -> actual CLI argument dispatch and JSON serialization. */
class ClusterRecoveryCliTest {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String RECOVERY_GUIDANCE =
            "Resolve filesystem access or path obstructions and back up any needed cluster metadata. "
                    + "Disable clustering and reindex to retire its history, then re-enable and reindex. "
                    + "This discards old cluster lineage; it does not reconstruct lost history.";
    private static final String ENABLE_GUIDANCE =
            "Enable clustering via pluginSettings.clustering.enabled=true and reindex.";
    private static final String DAMAGE_MARKER = "deliberate-cli-state-damage";
    private enum Damage { CONTROL, BOTH_REFERENCED_SLOTS, MISSING_PRIMARY_CLUSTER_ID, NULL_PRIMARY_CLUSTER_ID }
    private enum Control { ABSENT, VALID_EMPTY }

    @ParameterizedTest
    @EnumSource(Damage.class)
    void unreadableNewStateIsUnavailableAcrossActualCommands(Damage damage, @TempDir Path root) throws Exception {
        boolean hasPrior = damage == Damage.CONTROL || damage == Damage.BOTH_REFERENCED_SLOTS;
        Fixture fixture = clustered(root, hasPrior);
        if (!hasPrior) assertThat(JSON.readTree(fixture.workspace().resolve("cluster-state/control.json").toFile())
                .path("previous").isNull()).isTrue();
        JsonNode healthyArchitecture = cli(root, "architecture");
        JsonNode healthyStructure = cli(root, "describe-structure", fixture.artifactId());
        assertThat(followupKinds(healthyStructure)).contains("FETCH_CLUSTER");
        assertThat(healthyArchitecture.path("totals").path("artifactCount").asInt()).isPositive();
        assertThat(healthyStructure.path("artifact").path("id").asText()).isEqualTo(fixture.artifactId());
        assertThat(healthyStructure.path("sections").size()).isPositive();

        damage(fixture.workspace(), fixture.artifactId(), damage);
        Map<String, byte[]> damaged = clusterInventory(fixture.workspace());
        for (List<String> command : clusterCommands(fixture.clusterId(), fixture.artifactId())) {
            JsonNode packet = cli(root, command.toArray(String[]::new));
            JsonNode diagnostic = onlyDiagnostic(packet, "clustering.load_error");
            assertStorageFailure(diagnostic, fixture.currentGeneration());
            assertThat(packet.path("generation").asText()).isEqualTo(fixture.currentGeneration());
            assertThat(packet.path("responseConfidence").asText()).isEqualTo("INFERRED");
            assertThat(packet.path("cluster").isMissingNode()).isTrue();
            assertThat(packet.path("clusters").size()).isZero();
            assertNoFalseAbsence(packet);
        }

        JsonNode unavailableArchitecture = cli(root, "architecture");
        assertThat(without(unavailableArchitecture, "clusters")).isEqualTo(without(healthyArchitecture, "clusters"));
        assertThat(unavailableArchitecture.path("clusters").path("clusterCount").isIntegralNumber()).isTrue();
        assertThat(unavailableArchitecture.path("clusters").path("note").asText()).isEqualTo("clustering.load_error");
        assertThat(unavailableArchitecture.path("clusters").path("recommendedAction").asText()).isEqualTo(RECOVERY_GUIDANCE);
        assertNoFalseAbsence(unavailableArchitecture);

        JsonNode unavailableStructure = cli(root, "describe-structure", fixture.artifactId());
        assertStorageFailure(onlyDiagnostic(unavailableStructure, "clustering.load_error"), fixture.currentGeneration());
        assertThat(structuralFacts(unavailableStructure)).isEqualTo(structuralFacts(healthyStructure));
        assertThat(followupKinds(unavailableStructure)).doesNotContain("FETCH_CLUSTER");
        assertNoFalseAbsence(unavailableStructure);
        assertClusterInventory(damaged, fixture.workspace());
    }

    @ParameterizedTest
    @ValueSource(strings = {"current", "missing-primary", "null-primary"})
    void verifiedPriorIsServedWithRecoveryAndRealStaleness(String damaged, @TempDir Path root) throws Exception {
        Fixture fixture = clustered(root, true);
        JsonNode healthyArchitecture = cli(root, "architecture");
        JsonNode healthyStructure = cli(root, "describe-structure", fixture.artifactId());
        assertThat(fixture.currentGeneration()).isNotEqualTo(fixture.previous().generationId());
        if (damaged.equals("current")) Files.writeString(activeSlot(fixture.workspace()), "{" + DAMAGE_MARKER);
        else damagePrimaryMembership(fixture.workspace(), fixture.artifactId(), damaged.equals("null-primary"));
        Map<String, byte[]> damagedBytes = clusterInventory(fixture.workspace());

        for (List<String> command : clusterCommands(fixture.clusterId(), fixture.artifactId())) {
            JsonNode packet = cli(root, command.toArray(String[]::new));
            assertDiagnosticContext(packet, "clustering.recovered", fixture.previous().generationId(), "WARN");
            assertDiagnosticContext(packet, "retrieval.stale_generation", fixture.previous().generationId(), "WARN");
            assertThat(onlyDiagnostic(packet, "clustering.recovered").path("details").path("recovery").asText())
                    .isEqualTo("previous_committed");
            assertThat(packet.path("generation").asText()).isEqualTo(fixture.previous().generationId());
            assertServedCluster(packet, command, fixture.previous(), fixture.clusterId());
            assertNoFalseAbsence(packet);
            assertThat(diagnosticCodes(packet)).doesNotContain("clustering.load_error");
        }

        JsonNode architecture = cli(root, "architecture");
        assertThat(without(architecture, "clusters")).isEqualTo(without(healthyArchitecture, "clusters"));
        assertThat(architecture.path("clusters").path("clusterCount").asInt()).isEqualTo(fixture.previous().clusterCount());
        // Architecture has one note, not a diagnostics array: recovery is the note and stale context is guidance.
        assertThat(architecture.path("clusters").path("note").asText()).isEqualTo("clustering.recovered");
        assertThat(architecture.path("clusters").path("recommendedAction").asText())
                .contains("verified history", "differs from the current graph generation");
        assertThat(architecture.path("generation").path("generationId").asText()).isEqualTo(fixture.currentGeneration());

        JsonNode structure = cli(root, "describe-structure", fixture.artifactId());
        assertDiagnosticContext(structure, "clustering.recovered", fixture.previous().generationId(), "WARN");
        assertDiagnosticContext(structure, "retrieval.stale_generation", fixture.previous().generationId(), "WARN");
        assertThat(structure.path("generation").asText()).isEqualTo(fixture.currentGeneration());
        assertThat(structuralFacts(structure)).isEqualTo(structuralFacts(healthyStructure));
        assertThat(followupKinds(structure)).contains("FETCH_CLUSTER");
        assertNoFalseAbsence(structure);
        assertClusterInventory(damagedBytes, fixture.workspace());
    }

    @Test
    void failedRealPublicationServesOldGenerationAsStaleWithoutInventingRecovery(@TempDir Path root) throws Exception {
        Fixture fixture = clustered(root, false);
        Path blocked = fixture.workspace().resolve("cluster-state/slot.tmp");
        Files.createDirectory(blocked);
        Files.writeString(blocked.resolve("blocker"), "hold candidate staging");
        addThirdComponent(root);
        RetrievalStatus newCore = index(root);
        assertThat(newCore.graphGenerationId()).isNotEqualTo(fixture.currentGeneration());
        assertThat(newCore.diagnostics()).extracting(Diagnostic::code).contains("clustering.persist_error");
        assertThat(new ClusterPersistence().load(fixture.workspace())).isEqualTo(fixture.current());
        Map<String, byte[]> preserved = clusterInventory(fixture.workspace());

        for (List<String> command : clusterCommands(fixture.clusterId(), fixture.artifactId())) {
            JsonNode packet = cli(root, command.toArray(String[]::new));
            assertDiagnosticContext(packet, "retrieval.stale_generation", fixture.currentGeneration(), "WARN");
            assertThat(diagnosticCodes(packet)).doesNotContain("clustering.recovered", "clustering.load_error");
            assertThat(packet.path("generation").asText()).isEqualTo(fixture.currentGeneration());
            assertServedCluster(packet, command, fixture.current(), fixture.clusterId());
            assertNoFalseAbsence(packet);
        }
        JsonNode architecture = cli(root, "architecture");
        assertThat(architecture.path("generation").path("generationId").asText()).isEqualTo(newCore.graphGenerationId());
        assertThat(architecture.path("clusters").path("note").asText()).isEqualTo("retrieval.stale_generation");
        assertThat(architecture.path("clusters").path("clusterCount").asInt()).isEqualTo(fixture.current().clusterCount());
        JsonNode structure = cli(root, "describe-structure", fixture.artifactId());
        assertDiagnosticContext(structure, "retrieval.stale_generation", fixture.currentGeneration(), "WARN");
        assertThat(diagnosticCodes(structure)).doesNotContain("clustering.recovered", "clustering.load_error");
        assertThat(followupKinds(structure)).contains("FETCH_CLUSTER");
        assertClusterInventory(preserved, fixture.workspace());
    }

    @ParameterizedTest
    @EnumSource(Control.class)
    void absentAndValidEmptyRemainDistinctThroughActualCommands(Control control, @TempDir Path root) throws Exception {
        Path source = root.resolve("src/main/java/com/acme/Lonely.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "package com.acme; public class Lonely { public int value() { return 1; } }\n");
        profile(root, control == Control.VALID_EMPTY);
        RetrievalStatus indexed = index(root);
        Path workspace = IndexingCoordinator.workspacePath(root);
        var loaded = new ClusterPersistence().loadDetailed(workspace);
        if (control == Control.VALID_EMPTY) {
            assertThat(loaded.availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
            assertThat(loaded.snapshot().clusterCount()).isZero();
            assertThat(loaded.reference()).isNotNull();
        } else {
            assertThat(loaded.availability()).isEqualTo(ClusterStateStore.Availability.ABSENT);
            assertThat(Files.exists(workspace.resolve("cluster-state"))).isFalse();
        }
        String artifact = "java.class:com.acme.Lonely";
        for (List<String> command : clusterCommands("no-cluster", artifact)) {
            JsonNode packet = cli(root, command.toArray(String[]::new));
            assertThat(diagnosticCodes(packet)).doesNotContain("clustering.load_error", "clustering.recovered");
            if (control == Control.ABSENT) {
                JsonNode notIndexed = onlyDiagnostic(packet, "clustering.not_indexed");
                assertThat(notIndexed.path("severity").asText()).isEqualTo("WARN");
                assertThat(notIndexed.path("recommendedAction").asText()).isEqualTo(ENABLE_GUIDANCE);
                assertThat(packet.path("generation").asText()).isEqualTo("not-indexed");
            } else {
                assertThat(diagnosticCodes(packet)).doesNotContain("clustering.not_indexed");
                assertThat(packet.path("generation").asText()).isEqualTo(indexed.graphGenerationId());
                String expected = command.size() == 1 ? "clustering.no_clusters"
                        : command.contains("--cluster-id") ? "clustering.cluster_not_found" : "clustering.artifact_not_clustered";
                assertThat(diagnosticCodes(packet)).contains(expected);
                if (command.size() == 1) {
                    assertThat(packet.path("totalClusterCount").isIntegralNumber()).isTrue();
                    assertThat(packet.path("totalClusterCount").asInt()).isZero();
                    assertThat(onlyDiagnostic(packet, expected).path("severity").asText()).isEqualTo("INFO");
                }
            }
        }
        JsonNode architecture = cli(root, "architecture");
        assertThat(architecture.path("totals").path("artifactCount").asInt()).isPositive();
        assertThat(architecture.path("clusters").path("clusterCount").asInt()).isZero();
        JsonNode structure = cli(root, "describe-structure", artifact);
        assertThat(structure.path("artifact").path("id").asText()).isEqualTo(artifact);
        assertThat(followupKinds(structure)).doesNotContain("FETCH_CLUSTER");
        if (control == Control.ABSENT) {
            assertThat(architecture.path("clusters").path("note").asText()).isEqualTo("clustering.not_indexed");
            assertThat(architecture.path("clusters").path("recommendedAction").asText()).isEqualTo(ENABLE_GUIDANCE);
            assertThat(onlyDiagnostic(structure, "clustering.not_indexed").path("severity").asText()).isEqualTo("INFO");
        } else {
            // Historical architecture wire contract: valid empty is count=0 with no note; no_clusters belongs to list.
            assertThat(architecture.path("clusters").path("note").isMissingNode()).isTrue();
            assertThat(architecture.path("clusters").path("recommendedAction").isMissingNode()).isTrue();
            assertThat(diagnosticCodes(structure)).doesNotContain("clustering.not_indexed", "clustering.load_error");
        }
    }

    @Test
    void healthyProducerResultsSurviveAllCommandModesWithoutStorageWarnings(@TempDir Path root) throws Exception {
        Fixture fixture = clustered(root, false);
        // Each source component has only methods; its smallest method is the fallback anchor.
        // Fixed IDs are SHA-256 of those literal UTF-8 anchors, independent of ClusterIdGenerator.
        Map<String, List<String>> expected = Map.of(
                "cluster:84c195a9f68fee0aa1b3e12384219ba7d07269cd1c886faf2cdb95f3751d8ac9",
                List.of("java.method:com.acme.Alpha#a1()", "java.method:com.acme.Alpha#a2()",
                        "java.method:com.acme.Alpha#a3()"),
                "cluster:c9f1387c6c6dc15ba292f114d783e668b5007fdd9a1314be5bf0a1bd915b457a",
                List.of("java.method:com.acme.Beta#b1()", "java.method:com.acme.Beta#b2()",
                        "java.method:com.acme.Beta#b3()"));
        assertThat(fixture.current().clusters()).extracting(c -> c.id())
                .containsExactlyInAnyOrderElementsOf(expected.keySet());
        assertThat(fixture.current().memberships().keySet()).containsExactlyInAnyOrderElementsOf(
                expected.values().stream().flatMap(List::stream).toList());
        for (var cluster : fixture.current().clusters()) {
            assertThat(cluster.memberArtifactIds()).containsExactlyElementsOf(expected.get(cluster.id()));
            assertThat(cluster.entrypointArtifactIds()).containsExactly(expected.get(cluster.id()).getFirst());
        }
        Map<String, byte[]> committedBytes = clusterInventory(fixture.workspace());
        // Every cli call creates and releases a fresh service loading the real producer's stored index.
        JsonNode listed = cli(root, "cluster-info");
        assertServedCluster(listed, List.of("cluster-info"), fixture.current(), fixture.clusterId());
        assertThat(values(listed.path("clusters"), "clusterId"))
                .containsExactlyElementsOf(expected.keySet().stream().sorted().toList());
        assertHealthyClusterPacket(listed, fixture.currentGeneration());
        for (String listedId : values(listed.path("clusters"), "clusterId")) {
            List<String> members = expected.get(listedId);
            JsonNode detail = cli(root, "cluster-info", "--cluster-id", listedId);
            assertServedCluster(detail, List.of("cluster-info", "--cluster-id", listedId), fixture.current(), listedId);
            assertHealthyClusterPacket(detail, fixture.currentGeneration());
            assertThat(values(detail.path("members"), "id")).containsExactlyElementsOf(members);
            assertThat(detail.path("summary").path("entrypoints"))
                    .isEqualTo(JSON.valueToTree(List.of(members.getFirst())));
            for (String member : members) {
                var membership = fixture.current().memberships().get(member);
                assertThat(membership.primaryClusterId()).isEqualTo(listedId);
                assertThat(membership.secondaryClusterIds()).isEmpty();
                JsonNode containing = cli(root, "cluster-info", "--artifact-id", member);
                assertHealthyClusterPacket(containing, fixture.currentGeneration());
                assertThat(containing.path("cluster")).isEqualTo(detail.path("cluster"));
                assertThat(containing.path("summary")).isEqualTo(detail.path("summary"));
            }
        }
        assertThat(cli(root, "architecture").path("clusters").path("clusterCount").asInt())
                .isEqualTo(fixture.current().clusterCount());
        assertThat(followupKinds(cli(root, "describe-structure", fixture.artifactId()))).contains("FETCH_CLUSTER");
        assertClusterInventory(committedBytes, fixture.workspace());
    }

    private static void assertHealthyClusterPacket(JsonNode packet, String generation) {
        assertThat(packet.path("generation").asText()).isEqualTo(generation);
        assertThat(packet.path("responseConfidence").asText()).isEqualTo("EXACT");
        assertThat(packet.path("truncation").size()).isZero();
        assertThat(diagnosticCodes(packet)).doesNotContain("clustering.load_error", "clustering.recovered",
                "retrieval.stale_generation", "clustering.not_indexed", "clustering.no_clusters");
    }

    private static Fixture clustered(Path root, boolean secondGeneration) throws Exception {
        ClusterRegressionGateFixture.write(root);
        profile(root, true);
        RetrievalStatus firstStatus = index(root);
        Path workspace = IndexingCoordinator.workspacePath(root);
        var first = new ClusterPersistence().loadDetailed(workspace);
        assertThat(first.availability()).isEqualTo(ClusterStateStore.Availability.AVAILABLE);
        assertThat(first.reference()).isNotNull();
        assertThat(first.projectionSignature()).matches("cluster-policy[.]v2:sha256:[0-9a-f]{64}");
        assertThat(first.snapshot().clusterCount()).isEqualTo(2);
        assertThat(first.snapshot().generationId()).isEqualTo(firstStatus.graphGenerationId());
        String cluster = first.snapshot().clusters().getFirst().id();
        String artifact = first.snapshot().clusters().getFirst().memberArtifactIds().getFirst();
        ClusterSnapshot current = first.snapshot();
        String currentGeneration = firstStatus.graphGenerationId();
        if (secondGeneration) {
            addThirdComponent(root);
            RetrievalStatus secondStatus = index(root);
            current = new ClusterPersistence().load(workspace);
            currentGeneration = secondStatus.graphGenerationId();
            assertThat(current.generationId()).isEqualTo(currentGeneration).isNotEqualTo(first.snapshot().generationId());
            assertThat(current.clusterCount()).isEqualTo(3);
            assertThat(JSON.readTree(workspace.resolve("cluster-state/control.json").toFile()).path("previous").isObject()).isTrue();
        }
        return new Fixture(root, workspace, first.snapshot(), current, currentGeneration, cluster, artifact);
    }

    private static void profile(Path root, boolean enabled) throws Exception {
        Files.writeString(root.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: " + enabled + "\n    algorithm: wcc\n");
    }

    private static void addThirdComponent(Path root) throws Exception {
        Files.writeString(root.resolve("src/main/java/com/acme/Gamma.java"), """
                package com.acme;
                public class Gamma {
                    public int g1() { return g2(); }
                    public int g2() { return g3(); }
                    public int g3() { return g1(); }
                }
                """);
    }

    private static RetrievalStatus index(Path root) {
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        try { return service.indexProjectForced(root); }
        finally { service.release(); }
    }

    private static JsonNode cli(Path root, String... command) throws Exception {
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        try {
            service.loadStoredIndex(root);
            List<String> args = new ArrayList<>(Arrays.asList(command));
            args.addAll(List.of("--format", "json"));
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            try (PrintStream out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
                 PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
                int exit = JavaRetrievalCli.execute(args.toArray(String[]::new), new RetrievalCliFacade(service), out, err);
                assertThat(exit).as("CLI %s stderr=%s", args, stderr.toString(StandardCharsets.UTF_8)).isZero();
            }
            assertThat(stderr.toString(StandardCharsets.UTF_8)).isEmpty();
            String wire = stdout.toString(StandardCharsets.UTF_8);
            assertThat(wire).endsWith("\n").doesNotContain("\u001b", DAMAGE_MARKER);
            JsonNode parsed = JSON.readTree(wire);
            assertThat(parsed.isObject()).isTrue();
            return parsed;
        } finally { service.release(); }
    }

    private static List<List<String>> clusterCommands(String clusterId, String artifactId) {
        return List.of(List.of("cluster-info"), List.of("cluster-info", "--cluster-id", clusterId),
                List.of("cluster-info", "--artifact-id", artifactId));
    }

    private static void assertServedCluster(JsonNode packet, List<String> command, ClusterSnapshot expected, String clusterId) {
        if (command.size() == 1) {
            assertThat(packet.path("totalClusterCount").isIntegralNumber()).isTrue();
            assertThat(packet.path("totalClusterCount").asInt()).isEqualTo(expected.clusterCount());
            assertThat(values(packet.path("clusters"), "clusterId"))
                    .containsExactlyInAnyOrderElementsOf(expected.clusters().stream().map(c -> c.id()).toList());
        } else {
            assertThat(packet.path("cluster").path("id").asText()).isEqualTo(clusterId);
            assertThat(packet.path("cluster").path("generation").asText()).isEqualTo(expected.generationId());
            assertThat(packet.path("cluster").path("size").isIntegralNumber()).isTrue();
            assertThat(packet.path("summary").path("clusterSize").asInt()).isEqualTo(3);
        }
    }

    private static void assertStorageFailure(JsonNode diagnostic, String generation) {
        assertThat(diagnostic.path("severity").asText()).isEqualTo("WARN");
        assertThat(diagnostic.path("generationId").asText()).isEqualTo(generation);
        assertThat(diagnostic.path("producer").asText()).isEqualTo("core-runtime");
        assertThat(diagnostic.path("recommendedAction").asText()).isEqualTo(RECOVERY_GUIDANCE);
        assertThat(diagnostic.path("details").path("category").asText()).isEqualTo("corrupt");
        assertThat(diagnostic.path("details").path("committed").isBoolean()).isTrue();
        assertThat(diagnostic.path("details").path("committed").asBoolean()).isFalse();
    }

    private static void assertDiagnosticContext(JsonNode packet, String code, String generation, String severity) {
        JsonNode diagnostic = onlyDiagnostic(packet, code);
        assertThat(diagnostic.path("generationId").asText()).isEqualTo(generation);
        assertThat(diagnostic.path("severity").asText()).isEqualTo(severity);
        assertThat(diagnostic.path("message").isTextual()).isTrue();
    }

    private static JsonNode onlyDiagnostic(JsonNode packet, String code) {
        List<JsonNode> matches = StreamSupport.stream(packet.path("diagnostics").spliterator(), false)
                .filter(d -> d.path("code").asText().equals(code)).toList();
        assertThat(matches).as("exactly one %s in %s", code, packet).hasSize(1);
        return matches.getFirst();
    }

    private static void assertNoFalseAbsence(JsonNode packet) {
        assertThat(diagnosticCodes(packet)).doesNotContain("clustering.not_indexed", "clustering.no_clusters");
        assertThat(packet.toString()).doesNotContain(ENABLE_GUIDANCE, "\"note\":\"clustering.not_indexed\"");
    }

    private static List<String> diagnosticCodes(JsonNode packet) { return values(packet.path("diagnostics"), "code"); }
    private static List<String> followupKinds(JsonNode packet) { return values(packet.path("followupHandles"), "kind"); }
    private static List<String> values(JsonNode array, String field) {
        return StreamSupport.stream(array.spliterator(), false).map(value -> value.path(field).asText()).toList();
    }
    private static JsonNode without(JsonNode value, String... fields) {
        ObjectNode copy = value.deepCopy();
        copy.remove(Arrays.asList(fields));
        return copy;
    }
    private static JsonNode structuralFacts(JsonNode structure) {
        return without(structure, "diagnostics", "followupHandles", "responseConfidence");
    }

    private static Path activeSlot(Path workspace) throws Exception {
        JsonNode current = JSON.readTree(workspace.resolve("cluster-state/control.json").toFile()).path("current");
        return workspace.resolve("cluster-state/slot-" + current.path("slot").asInt() + ".json");
    }
    private static void damage(Path workspace, String artifactId, Damage damage) throws Exception {
        Path control = workspace.resolve("cluster-state/control.json");
        if (damage == Damage.CONTROL) {
            Files.writeString(control, "{" + DAMAGE_MARKER);
        } else if (damage == Damage.MISSING_PRIMARY_CLUSTER_ID || damage == Damage.NULL_PRIMARY_CLUSTER_ID) {
            damagePrimaryMembership(workspace, artifactId, damage == Damage.NULL_PRIMARY_CLUSTER_ID);
        } else {
            JsonNode references = JSON.readTree(control.toFile());
            for (String role : List.of("current", "previous")) {
                assertThat(references.path(role).isObject()).isTrue();
                Files.writeString(workspace.resolve("cluster-state/slot-" + references.path(role).path("slot").asInt() + ".json"),
                        "{" + DAMAGE_MARKER);
            }
        }
    }
    private static void damagePrimaryMembership(Path workspace, String artifactId, boolean explicitNull) throws Exception {
        Path slot = activeSlot(workspace);
        JsonNode state = JSON.readTree(slot.toFile());
        JsonNode member = state.path("snapshot").path("memberships").path(artifactId);
        assertThat(member.isObject()).as("real producer membership for %s", artifactId).isTrue();
        assertThat(member.path("primaryClusterId").asText()).isNotBlank();
        if (explicitNull) ((ObjectNode) member).putNull("primaryClusterId");
        else ((ObjectNode) member).remove("primaryClusterId");
        Files.write(slot, JSON.writeValueAsBytes(state));
    }
    private static Map<String, byte[]> clusterInventory(Path workspace) throws Exception {
        Map<String, byte[]> result = new TreeMap<>();
        try (var paths = Files.walk(workspace.resolve("cluster-state"))) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                result.put(workspace.relativize(path).toString(), Files.readAllBytes(path));
            }
        }
        for (String file : List.of("cluster-snapshot.json", "cluster-lineage.json")) {
            result.put(file, Files.readAllBytes(workspace.resolve(file)));
        }
        return result;
    }
    private static void assertClusterInventory(Map<String, byte[]> expected, Path workspace) throws Exception {
        Map<String, byte[]> actual = clusterInventory(workspace);
        assertThat(actual.keySet()).isEqualTo(expected.keySet());
        for (String file : expected.keySet()) { assertThat(actual.get(file)).as(file).containsExactly(expected.get(file)); }
    }
    private record Fixture(Path root, Path workspace, ClusterSnapshot previous, ClusterSnapshot current,
                           String currentGeneration, String clusterId, String artifactId) { }
}
