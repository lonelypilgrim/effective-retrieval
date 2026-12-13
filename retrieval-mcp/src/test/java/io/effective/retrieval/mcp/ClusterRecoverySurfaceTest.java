package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ClusterRecoveryFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ClusterRecoverySurfaceTest {
    @TempDir Path root;

    @Test
    void canonicalProducerIdentityNavigatesPersistedMembersThroughAFreshMcpReader() throws Exception {
        // SHA-256 of UTF-8 "java.class:Billing", the smallest member with no preferred entrypoint kind.
        String expectedId = "cluster:7a1079f93bc8fab4ddb3a7c0ae08c554c370c3cdc3ca021dacfbc153ff0c1a5d";
        try (var fixture = new ClusterRecoveryFixture(root, true, true)) {
            var stored = fixture.state();
            String generation = fixture.generation();
            assertThat(stored.available()).isTrue();
            assertThat(stored.reference()).isNotNull();
            assertThat(stored.snapshot().generationId()).isEqualTo(generation);
            assertThat(stored.snapshot().clusters()).hasSize(1);
            var cluster = stored.snapshot().clusters().getFirst();
            assertThat(cluster.id()).isEqualTo(expectedId);
            assertThat(cluster.entrypointArtifactIds()).containsExactly(FIRST);
            assertThat(cluster.memberArtifactIds()).containsExactlyElementsOf(FIRST_MEMBERS);
            assertThat(stored.snapshot().memberships().keySet()).containsExactlyInAnyOrderElementsOf(FIRST_MEMBERS);
            Map<String, String> committedBytes = fixture.ownedBytes();
            fixture.restartReader();

            JsonNode listed = fixture.cluster("list", expectedId);
            assertThat(listed.path("generation").asText()).isEqualTo(generation);
            assertThat(listed.path("totalClusterCount").intValue()).isEqualTo(1);
            assertThat(listed.path("clusters").size()).isEqualTo(1);
            String listedId = listed.path("clusters").get(0).path("clusterId").asText();
            assertThat(listedId).isEqualTo(expectedId);
            JsonNode detail = fixture.cluster("describe", listedId);
            List<String> members = new ArrayList<>();
            detail.path("members").forEach(member -> members.add(member.path("id").asText()));
            assertThat(members).containsExactlyElementsOf(FIRST_MEMBERS);
            assertThat(detail.path("cluster").path("id").asText()).isEqualTo(expectedId);
            assertThat(detail.path("cluster").path("generation").asText()).isEqualTo(generation);
            assertThat(detail.path("summary").path("entrypoints")).isEqualTo(JSON.valueToTree(List.of(FIRST)));
            for (String member : FIRST_MEMBERS) {
                var membership = stored.snapshot().memberships().get(member);
                assertThat(membership.primaryClusterId()).isEqualTo(expectedId);
                assertThat(membership.secondaryClusterIds()).isEmpty();
                JsonNode containing = fixture.call("get_cluster_info", Map.of("artifactId", member));
                assertThat(containing.path("generation").asText()).isEqualTo(generation);
                assertThat(containing.path("cluster")).isEqualTo(detail.path("cluster"));
                assertThat(containing.path("summary")).isEqualTo(detail.path("summary"));
            }
            for (JsonNode packet : List.of(listed, detail)) {
                assertThat(packet.path("generation").asText()).isEqualTo(generation);
                assertThat(packet.path("responseConfidence").asText()).isEqualTo("EXACT");
                assertThat(packet.path("truncation").size()).isZero();
                assertThat(codes(packet)).doesNotContain("clustering.load_error", "clustering.recovered",
                        "retrieval.stale_generation", "clustering.not_indexed");
            }
            assertThat(fixture.ownedBytes()).isEqualTo(committedBytes);
        }
    }

    @ParameterizedTest
    @CsvSource({"control,true", "slots,true", "missing-primary,false", "null-primary,false"})
    void unavailableNewFormatStateIsHonestAcrossAllMcpReads(String damaged, boolean hasPrior) throws Exception {
        try (var fixture = new ClusterRecoveryFixture(root, true, true)) {
            String clusterId = fixture.clusterId();
            if (hasPrior) fixture.nextGeneration();
            else assertThat(JSON.readTree(fixture.stateDirectory().resolve("control.json").toFile())
                    .path("previous").isNull()).isTrue();
            String generation = fixture.generation();
            JsonNode architectureBefore = fixture.architecture();
            JsonNode structureBefore = fixture.structure();
            assertThat(architectureBefore.path("totals").path("artifactCount").intValue()).isEqualTo(hasPrior ? 4 : 3);
            assertThat(architectureBefore.path("totals").path("graphLinkCount").intValue()).isEqualTo(hasPrior ? 3 : 2);
            assertThat(followups(structureBefore)).anyMatch(f -> f.path("kind").asText().equals("FETCH_CLUSTER"));
            fixture.damage(damaged);
            Map<String, String> corruptBytes = fixture.ownedBytes();
            fixture.restartReader();

            for (String mode : List.of("list", "describe", "for-artifact")) {
                JsonNode packet = fixture.cluster(mode, clusterId);
                assertUnavailable(packet, generation);
                for (String field : List.of("cluster", "summary", "members", "lineage", "clusters", "nextCursor",
                        "followupHandles")) {
                    assertThat(packet.has(field)).as("unavailable %s must omit %s", mode, field).isFalse();
                }
            }
            JsonNode architecture = fixture.architecture();
            assertThat(without(architecture, "clusters")).isEqualTo(without(architectureBefore, "clusters"));
            assertThat(architecture.path("clusters").path("note").asText()).isEqualTo("clustering.load_error");
            assertThat(architecture.path("clusters").path("recommendedAction").asText())
                    .isNotEqualTo(ENABLE_ADVICE).contains("Disable clustering", "discards old cluster lineage");
            JsonNode structure = fixture.structure();
            assertUnavailable(structure, generation);
            assertThat(without(structure, "diagnostics", "followupHandles"))
                    .isEqualTo(without(structureBefore, "diagnostics", "followupHandles"));
            assertThat(nonclusterDiagnostics(structure)).isEqualTo(nonclusterDiagnostics(structureBefore));
            assertThat(followups(structure)).containsExactlyElementsOf(followups(structureBefore).stream()
                    .filter(f -> !f.path("kind").asText().equals("FETCH_CLUSTER")).toList());
            assertThat(fixture.ownedBytes()).as("reads never repair or rewrite damaged history").isEqualTo(corruptBytes);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"current", "missing-primary", "null-primary"})
    void recoveredPriorStateKeepsItsRealGenerationAndStalenessOnEveryMcpSurface(String damaged) throws Exception {
        try (var fixture = new ClusterRecoveryFixture(root, true, true)) {
            String priorGeneration = fixture.generation();
            String clusterId = fixture.clusterId();
            JsonNode priorList = fixture.cluster("list", clusterId);
            fixture.nextGeneration();
            String currentGeneration = fixture.generation();
            assertThat(currentGeneration).isNotEqualTo(priorGeneration);
            JsonNode architectureBefore = fixture.architecture();
            JsonNode structureBefore = fixture.structure();
            fixture.damage(damaged);
            Map<String, String> corruptBytes = fixture.ownedBytes();
            fixture.restartReader();

            for (String mode : List.of("list", "describe", "for-artifact")) {
                JsonNode packet = fixture.cluster(mode, clusterId);
                assertRecoveredAndStale(packet, priorGeneration);
                assertThat(packet.path("generation").asText()).isEqualTo(priorGeneration);
                if (mode.equals("list")) {
                    assertThat(packet.path("clusters")).isEqualTo(priorList.path("clusters"));
                    assertThat(packet.path("totalClusterCount").intValue()).isEqualTo(1);
                } else {
                    assertThat(packet.path("cluster").path("id").asText()).isEqualTo(clusterId);
                    assertThat(packet.path("cluster").path("size").intValue()).isEqualTo(3);
                }
            }
            JsonNode architecture = fixture.architecture();
            assertThat(without(architecture, "clusters")).isEqualTo(without(architectureBefore, "clusters"));
            assertThat(architecture.path("generation").path("generationId").asText()).isEqualTo(currentGeneration);
            assertThat(architecture.path("clusters").path("note").asText()).isEqualTo("clustering.recovered");
            assertThat(architecture.path("clusters").path("recommendedAction").asText())
                    .contains("Reindex", "generation differs from the current graph generation");
            assertThat(architecture.path("clusters").path("top").get(0).path("memberCount").intValue()).isEqualTo(3);
            JsonNode structure = fixture.structure();
            assertRecoveredAndStale(structure, priorGeneration);
            assertThat(structure.path("generation").asText()).isEqualTo(currentGeneration);
            assertThat(without(structure, "diagnostics")).isEqualTo(without(structureBefore, "diagnostics"));
            assertThat(fixture.ownedBytes()).isEqualTo(corruptBytes);
        }
    }

    @Test
    void intactOlderCommittedStateReportsOnlyRealStalenessAfterFailedPublication() throws Exception {
        try (var fixture = new ClusterRecoveryFixture(root, true, true)) {
            String generation = fixture.generation();
            String id = fixture.clusterId();
            fixture.obstructCandidate();
            assertThat(fixture.nextGeneration().diagnostics()).anyMatch(d -> d.code().equals("clustering.persist_error"));
            fixture.restartReader();

            for (String mode : List.of("list", "describe", "for-artifact")) {
                JsonNode packet = fixture.cluster(mode, id);
                assertThat(codes(packet)).containsExactly("retrieval.stale_generation");
                assertThat(packet.path("generation").asText()).isEqualTo(generation);
            }
            JsonNode architecture = fixture.architecture();
            assertThat(architecture.path("clusters").path("note").asText()).isEqualTo("retrieval.stale_generation");
            assertThat(codes(fixture.structure())).contains("retrieval.stale_generation")
                    .doesNotContain("clustering.recovered", "clustering.load_error", "clustering.not_indexed");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"absent", "empty"})
    void trueAbsenceAndValidEmptyKeepTheirDifferentMcpContracts(String state) throws Exception {
        boolean empty = state.equals("empty");
        try (var fixture = new ClusterRecoveryFixture(root, empty, false)) {
            for (String mode : List.of("list", "describe", "for-artifact")) {
                JsonNode packet = fixture.cluster(mode, "cluster:unknown");
                String expected = !empty ? "clustering.not_indexed" : switch (mode) {
                    case "list" -> "clustering.no_clusters";
                    case "describe" -> "clustering.cluster_not_found";
                    default -> "clustering.artifact_not_clustered";
                };
                assertThat(codes(packet)).containsExactly(expected);
                assertThat(packet.has("cluster")).isFalse();
                assertThat(packet.has("clusters")).isFalse();
            }
            JsonNode architecture = fixture.architecture();
            assertThat(architecture.path("status").asText()).isEqualTo("ok");
            assertThat(architecture.path("totals").path("artifactCount").intValue()).isEqualTo(3);
            assertThat(architecture.path("clusters").path("clusterCount").intValue()).isZero();
            if (empty) {
                assertThat(architecture.path("clusters").has("note")).isFalse();
                assertThat(codes(fixture.structure())).doesNotContain("clustering.not_indexed", "clustering.load_error");
            } else {
                assertThat(architecture.path("clusters").path("note").asText()).isEqualTo("clustering.not_indexed");
                assertThat(architecture.path("clusters").path("recommendedAction").asText()).isEqualTo(ENABLE_ADVICE);
            }
            assertThat(followups(fixture.structure())).noneMatch(f -> f.path("kind").asText().equals("FETCH_CLUSTER"));
        }
    }

    private static void assertUnavailable(JsonNode packet, String generation) {
        assertThat(codes(packet)).doesNotContain("clustering.not_indexed", "clustering.no_clusters", "clustering.recovered");
        JsonNode error = diagnostic(packet, "clustering.load_error");
        assertThat(error.path("severity").asText()).isEqualTo("WARN");
        assertThat(error.path("producer").asText()).isEqualTo("core-runtime");
        assertThat(error.path("generationId").asText()).isEqualTo(generation);
        assertThat(error.path("recommendedAction").asText()).isNotEqualTo(ENABLE_ADVICE)
                .contains("Disable clustering", "discards old cluster lineage");
        assertThat(error.path("details")).isEqualTo(JSON.valueToTree(Map.of("category", "corrupt", "committed", false,
                "intentVisible", false, "intentDurable", false)));
        assertThat(packet.toString()).doesNotContain("DO_NOT_ECHO", "Exception", ENABLE_ADVICE);
    }

    private static void assertRecoveredAndStale(JsonNode packet, String priorGeneration) {
        assertThat(codes(packet)).contains("clustering.recovered", "retrieval.stale_generation")
                .doesNotContain("clustering.not_indexed", "clustering.no_clusters", "clustering.load_error");
        assertThat(packet.toString()).doesNotContain("Exception", ENABLE_ADVICE);
        for (String code : List.of("clustering.recovered", "retrieval.stale_generation")) {
            JsonNode warning = diagnostic(packet, code);
            assertThat(warning.path("severity").asText()).isEqualTo("WARN");
            assertThat(warning.path("generationId").asText()).isEqualTo(priorGeneration);
        }
    }

    private static List<JsonNode> followups(JsonNode payload) {
        List<JsonNode> result = new ArrayList<>();
        payload.path("followupHandles").forEach(result::add);
        return result;
    }

    private static List<JsonNode> nonclusterDiagnostics(JsonNode payload) {
        List<JsonNode> result = new ArrayList<>();
        payload.path("diagnostics").forEach(d -> {
            if (!d.path("code").asText().startsWith("clustering.")) result.add(d);
        });
        return result;
    }
}
