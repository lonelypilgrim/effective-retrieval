package contract;

import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ClusterForArtifactTool;
import io.effective.retrieval.mcp.tools.DescribeClusterTool;
import io.effective.retrieval.mcp.tools.ListClustersTool;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 059 — MCP contract for the three clustering-retrieval tools. Verifies
 * stable envelope fields, descriptor + schema-resource shape, and the
 * graceful-degradation contract (no cluster snapshot present in the lightweight
 * test harness → {@code clustering.not_indexed} envelope, no crash). Positive
 * paths are covered exhaustively at the service level
 * ({@code ClusterRetrievalServiceTest}, 20 cases).
 */
class ClusterContractTest {

    // ----- envelope shape via MCP tools (degradation path: no snapshot present) -----

    @Test
    void clusterForArtifactReturnsBoundedNotIndexedEnvelopeWhenNoSnapshot() {
        ClusterForArtifactTool tool = new ClusterForArtifactTool(facade());

        ClusterPacket packet = tool.handle(Map.of("artifactId", "spring.bean:OrderRepo"));

        assertEnvelopeShape(packet);
        assertThat(packet.cluster()).isNull();
        assertThat(packet.diagnostics()).extracting(d -> d.code()).contains("clustering.not_indexed");
    }

    @Test
    void describeClusterReturnsBoundedNotIndexedEnvelopeWhenNoSnapshot() {
        DescribeClusterTool tool = new DescribeClusterTool(facade());

        ClusterPacket packet = tool.handle(Map.of("clusterId", "c-anything"));

        assertEnvelopeShape(packet);
        assertThat(packet.diagnostics()).extracting(d -> d.code()).contains("clustering.not_indexed");
    }

    @Test
    void listClustersReturnsBoundedNotIndexedEnvelopeWhenNoSnapshot() {
        ListClustersTool tool = new ListClustersTool(facade());

        ClusterPacket packet = tool.handle(Map.of());

        assertEnvelopeShape(packet);
        assertThat(packet.diagnostics()).extracting(d -> d.code()).contains("clustering.not_indexed");
        assertThat(packet.clusters()).isEmpty();
    }

    /**
     * Feature 203 (T006, US1, RC-003) — the advanced-tier {@code get_cluster_info} wire surface carries
     * the canonicalized, actionable not-indexed recommendedAction naming
     * {@code pluginSettings.clustering.enabled} (byte-exact, single source of truth).
     */
    @Test
    void getClusterInfoSurfacesCanonicalNotIndexedRecommendedActionOverTheWire() {
        ClusterPacket packet = new ListClustersTool(facade()).handle(Map.of());

        var notIndexed = packet.diagnostics().stream()
                .filter(d -> "clustering.not_indexed".equals(d.code()))
                .findFirst()
                .orElseThrow();
        assertThat(notIndexed.recommendedAction())
                .isEqualTo("Enable clustering via pluginSettings.clustering.enabled=true and reindex.");
    }

    // ----- descriptor / schema resource stability -----

    @Test
    void descriptorsExposeStableNamesAndDocumentationTags() {
        assertThat(new ClusterForArtifactTool().name()).isEqualTo("cluster_for_artifact");
        assertThat(new DescribeClusterTool().name()).isEqualTo("describe_cluster");
        assertThat(new ListClustersTool().name()).isEqualTo("list_clusters");

        assertThat(new ClusterForArtifactTool().descriptor().documentationRefs())
                .containsExactly("clustering-retrieval", "mcp-bounded-response");
        assertThat(new DescribeClusterTool().descriptor().documentationRefs())
                .containsExactly("clustering-retrieval", "mcp-bounded-response");
        assertThat(new ListClustersTool().descriptor().documentationRefs())
                .containsExactly("clustering-retrieval", "mcp-bounded-response");
    }

    @Test
    void schemaResourcesAreLoadableFromClasspath() {
        // Feature 176: the three cluster tools merged into get_cluster_info (one canonical schema).
        assertThat(getClass().getClassLoader()
                .getResource("mcp/tools/get_cluster_info.schema.json")).isNotNull();
    }

    // ----- helpers -----

    private static McpRetrievalFacade facade() {
        return new McpRetrievalFacade(new RetrievalService());
    }

    private static void assertEnvelopeShape(ClusterPacket packet) {
        // Degradation path: documented "not-indexed" generation + INFERRED confidence + empty lists.
        assertThat(packet.generation()).isEqualTo("not-indexed");
        assertThat(packet.responseConfidence())
                .isEqualTo(io.effective.retrieval.core.api.model.Confidence.INFERRED);
        assertThat(packet.members()).isEmpty();
        assertThat(packet.lineage()).isEmpty();
        assertThat(packet.evidence()).isEmpty();
        assertThat(packet.truncation()).isEmpty();
        assertThat(packet.followupHandles()).isEmpty();
        // Non-null structural fields (lists/maps surface always present per the contract).
        assertThat(packet.clusters()).isNotNull();
        assertThat(packet.diagnostics()).isNotNull();
    }
}
