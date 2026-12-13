package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.cluster.ClusterIdentity;
import io.effective.retrieval.core.api.model.cluster.ClusterMemberItem;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.cluster.ClusterSummary;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.render.ClusterPacketRenderer;
import io.effective.retrieval.mcp.render.TracePathRenderer;
import io.effective.retrieval.mcp.render.TraverseRenderer;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 (T036, US4): the CLI {@code traverse}, {@code describe-cluster}, and
 * {@code cluster-for-artifact} commands route JSON mode through the SAME shared
 * {@link TraverseRenderer#toPayload}/{@link ClusterPacketRenderer#toPayload} Maps as their MCP
 * counterparts, so the two surfaces are byte-identical (FR-016) and members serialize through the
 * uniform compact {@link io.effective.retrieval.core.api.output.ArtifactRefFactory} reference
 * (FR-011). Verified against populated fixtures (a multi-hop path; a described cluster with members,
 * an artifact-less member, and a diagnostic) — not just the empty stubs.
 */
class TraverseClusterJsonParityTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void traverseCliJsonIsByteIdenticalToSharedPayload() throws Exception {
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult(
                "FRESH",
                List.of(new RetrievalService.TraversePath(
                                List.of("java.method:com.example.A#a()", "java.method:com.example.B#b()"),
                                List.of("calls"), 1, 0.91),
                        new RetrievalService.TraversePath(
                                List.of("java.method:com.example.A#a()", "java.method:com.example.C#c()"),
                                List.of("calls"), 1, 0.74)),
                true,
                List.of("traverse.truncated"));

        String expected = ResponseJson.toJson(TraverseRenderer.toPayload(result));

        CliTestFixture.Invocation inv = CliTestFixture.run(traverseFacade(result),
                "traverse", "java.method:com.example.A#a()", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI traverse JSON must be byte-identical to the shared MCP payload")
                .isEqualTo(expected);

        // Field-shape: `data` (renamed from `paths`), self-measured size, and Rule-1 omission.
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.has("paths")).as("old record field `paths` is gone").isFalse();
        assertThat(tree.get("data").size()).isEqualTo(2);
        assertThat(tree.get("truncated").asBoolean()).isTrue();
        assertThat(tree.get("responseSizeBytes").asInt())
                .isEqualTo(inv.stdout().strip().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }

    @Test
    void traceCliJsonIsByteIdenticalAndHopsAreCompactRefs() throws Exception {
        RetrievalService.TracePathResult result = new RetrievalService.TracePathResult(
                "FRESH",
                List.of(List.of("java.method:com.example.A#a()", "java.method:com.example.B#b()")),
                List.of(
                        new RetrievalService.TraceHop("java.method:com.example.A#a()", "", "", ""),
                        new RetrievalService.TraceHop("java.method:com.example.B#b()",
                                "src/main/java/com/example/B.java:L5-L9", "calls", "direct call")),
                List.of());

        // CLI passes facade.status(); the stub status carries a generation, so both sides must match it.
        CliTestFixture.StubFacade facade = traceFacade(result);
        String expected = ResponseJson.toJson(TracePathRenderer.toPayload(result, facade.status()));

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "trace", "java.method:com.example.A#a()", "java.method:com.example.B#b()", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI trace JSON must be byte-identical to the shared MCP payload")
                .isEqualTo(expected);

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        JsonNode hops = tree.get("hops");
        assertThat(hops.size()).isEqualTo(2);
        // The second hop is the uniform compact ArtifactRef: id present, no artifactId/sourceLocation string.
        JsonNode second = hops.get(1);
        assertThat(second.get("id").asText()).isEqualTo("java.method:com.example.B#b()");
        assertThat(second.has("artifactId")).as("Rule 2 drops artifactId on trace hops").isFalse();
        assertThat(second.has("sourceLocation")).as("Rule 2 drops the sourceLocation string").isFalse();
        assertThat(second.get("location").get("path").asText()).isEqualTo("src/main/java/com/example/B.java");
        assertThat(second.get("linkType").asText()).isEqualTo("calls");
        // The first hop's empty linkType/linkReason and empty sourceLocation are omitted (Rule 1).
        JsonNode first = hops.get(0);
        assertThat(first.has("linkType")).as("empty linkType omitted").isFalse();
        assertThat(first.get("location").get("rangePrecision").asText()).isEqualTo("UNKNOWN");
    }

    @Test
    void describeClusterCliJsonIsByteIdenticalAndMembersAreCompactRefs() throws Exception {
        ClusterPacket packet = describedCluster();

        String expected = ResponseJson.toJson(ClusterPacketRenderer.toPayload(packet));

        CliTestFixture.Invocation inv = CliTestFixture.run(clusterFacade(packet),
                "describe-cluster", "cluster-7", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI describe-cluster JSON must be byte-identical to the shared MCP payload")
                .isEqualTo(expected);

        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        JsonNode members = tree.get("members");
        assertThat(members.size()).isEqualTo(2);
        // The uniform ArtifactRef: id present, artifactId/sourceLocation string absent, structured location.
        JsonNode first = members.get(0);
        assertThat(first.get("id").asText()).isEqualTo("java.class:com.example.OrderService");
        assertThat(first.has("artifactId")).as("Rule 2 drops artifactId").isFalse();
        assertThat(first.has("sourceLocation")).as("Rule 2 drops the sourceLocation string").isFalse();
        assertThat(first.get("location").get("path").asText())
                .isEqualTo("src/main/java/com/example/OrderService.java");
        // The artifact-less member keeps its id but reports an UNKNOWN location (no leaked nulls).
        JsonNode second = members.get(1);
        assertThat(second.get("id").asText()).isEqualTo("java.class:com.example.Unresolved");
        assertThat(second.has("name")).as("a null name is omitted (Rule 1)").isFalse();
        assertThat(second.get("location").get("rangePrecision").asText()).isEqualTo("UNKNOWN");
        // The diagnostic is a compacted Map: its null/empty record fields are stripped.
        JsonNode diag = tree.get("diagnostics").get(0);
        assertThat(diag.get("code").asText()).isEqualTo("cluster.partial");
        assertThat(diag.has("affectedArtifactIds")).as("empty list dropped").isFalse();
        assertThat(diag.has("recommendedAction")).as("null field dropped").isFalse();
        assertThat(diag.has("details")).as("empty map dropped").isFalse();
    }

    // ====== fixtures ======

    private static ClusterPacket describedCluster() {
        ClusterIdentity identity = new ClusterIdentity(
                "cluster-7", "louvain", 2, "java.class", "OrderService", "gen-1");
        ClusterSummary summary = new ClusterSummary(
                2, "louvain", "OrderService", List.of(), List.of("order"), List.of(), List.of(),
                List.of(), List.of(), List.of());
        ClusterMemberItem resolved = new ClusterMemberItem(
                "java.class:com.example.OrderService", "java.class", "OrderService",
                "src/main/java/com/example/OrderService.java:L10-L42", Confidence.EXACT, null);
        ClusterMemberItem unresolved = new ClusterMemberItem(
                "java.class:com.example.Unresolved", null, null, null, null, null);
        Diagnostic diagnostic = new Diagnostic(
                "cluster.partial", DiagnosticSeverity.WARN, "One member did not resolve in the index",
                List.of(), null, List.of(), null, "gen-1", "cluster-plugin", java.util.Map.of());
        return new ClusterPacket(
                "gen-1", identity, summary, List.of(resolved, unresolved), List.of(), List.of(),
                null, null, List.of(), List.of(diagnostic), List.of(), List.of(), Confidence.INFERRED);
    }

    private static CliTestFixture.StubFacade traceFacade(RetrievalService.TracePathResult result) {
        return new CliTestFixture.StubFacade() {
            @Override
            public RetrievalService.TracePathResult trace(String fromArtifactId, String toArtifactId) {
                return result;
            }
        };
    }

    private static CliTestFixture.StubFacade traverseFacade(RetrievalService.TraverseResult result) {
        return new CliTestFixture.StubFacade() {
            @Override
            public RetrievalService.TraverseResult traverse(RetrievalService.TraverseQuery query) {
                return result;
            }
        };
    }

    private static CliTestFixture.StubFacade clusterFacade(ClusterPacket packet) {
        return new CliTestFixture.StubFacade() {
            @Override
            public ClusterPacket describeCluster(DescribeClusterRequest request) {
                return packet;
            }

            @Override
            public ClusterPacket clusterForArtifact(ClusterForArtifactRequest request) {
                return packet;
            }
        };
    }
}
