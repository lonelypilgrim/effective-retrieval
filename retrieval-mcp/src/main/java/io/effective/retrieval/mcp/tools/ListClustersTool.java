package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** MCP tool {@code list_clusters} (Feature 059). */
public class ListClustersTool {

    private final McpRetrievalFacade facade;

    public ListClustersTool() { this.facade = null; }

    public ListClustersTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() { return "list_clusters"; }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("list_clusters",
                "List clusters bounded by maxResults; deterministic ordering and continuation cursor.",
                "mcp/tools/list_clusters.schema.json",
                "mcp/tools/list_clusters.schema.json",
                65536, "FAST", List.of(),
                List.of("clustering-retrieval", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public ClusterPacket handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("ListClustersTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        return facade.listClusters(new ListClustersRequest(
                string(values, "cursor"),
                intValue(values, "maxResults"),
                intValue(values, "maxResponseSize")));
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
