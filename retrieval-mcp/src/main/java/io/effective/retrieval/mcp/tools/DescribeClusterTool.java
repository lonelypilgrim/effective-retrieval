package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** MCP tool {@code describe_cluster} (Feature 059). */
public class DescribeClusterTool {

    private final McpRetrievalFacade facade;

    public DescribeClusterTool() { this.facade = null; }

    public DescribeClusterTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() { return "describe_cluster"; }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("describe_cluster",
                "Describe a cluster: bounded members, lineage neighbors, and a precomputed summary.",
                "mcp/tools/describe_cluster.schema.json",
                "mcp/tools/describe_cluster.schema.json",
                65536, "FAST", List.of(),
                List.of("clustering-retrieval", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public ClusterPacket handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("DescribeClusterTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        return facade.describeCluster(new DescribeClusterRequest(
                string(values, "clusterId"),
                intValue(values, "maxMembers"),
                intValue(values, "maxLineageNeighbors"),
                intValue(values, "maxResponseSize"),
                intValue(values, "membersOffset"),
                intValue(values, "lineageOffset")));
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value).trim();
    }

    private static int intValue(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value instanceof Number n) return n.intValue();
        return 0;
    }
}
