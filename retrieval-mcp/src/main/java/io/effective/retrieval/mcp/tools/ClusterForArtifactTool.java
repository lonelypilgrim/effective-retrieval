package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** MCP tool {@code cluster_for_artifact} (Feature 059). */
public class ClusterForArtifactTool {

    private final McpRetrievalFacade facade;

    public ClusterForArtifactTool() { this.facade = null; }

    public ClusterForArtifactTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() { return "cluster_for_artifact"; }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("cluster_for_artifact",
                "Return the cluster (id + summary) the given artifact belongs to.",
                "mcp/tools/cluster_for_artifact.schema.json",
                "mcp/tools/cluster_for_artifact.schema.json",
                65536, "FAST", List.of(),
                List.of("clustering-retrieval", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public ClusterPacket handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("ClusterForArtifactTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        return facade.clusterForArtifact(new ClusterForArtifactRequest(
                string(values, "artifactId"),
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
