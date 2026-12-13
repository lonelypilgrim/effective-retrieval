package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 107 US3: the {@code switch_project} MCP tool. Binds the active project to the named
 * {@code projectRoot} (a project previously indexed to disk) and returns the manifest-derived
 * {@code index_status} payload, so subsequent read tools operate against that project. Delegates to the
 * SHARED {@link McpRetrievalFacade#switchProject(Path)} method that the CLI {@code switch-project} command
 * also calls (MCP/CLI parity). Offline + least-privilege: reads only the named project's
 * {@code .effective-retrieval} workspace; a non-indexed root returns a bounded {@code NOT_INDEXED} status
 * carrying {@code index.switch_failed} (never throws), and the prior active binding is preserved.
 */
public class SwitchProjectTool {
    static final String SCHEMA_REF = "mcp/tools/switch_project.schema.json";
    private static final String DESCRIPTION =
            "Bind the active MCP project to a previously-indexed project root (its <root>/.effective-retrieval "
            + "workspace) so subsequent read tools (search_artifacts, describe_artifact_structure, "
            + "cluster_for_artifact, index_status) operate against it. Use for multi-project sessions or to "
            + "override the auto-bound default. Returns the manifest-derived index_status; a non-indexed root "
            + "returns a bounded NOT_INDEXED status with an index.switch_failed diagnostic and leaves the "
            + "prior binding unchanged.";

    private final McpRetrievalFacade facade;

    public SwitchProjectTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "switch_project";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("switch_project", DESCRIPTION, SCHEMA_REF, SCHEMA_REF,
                262_144, "FAST", List.of(), List.of("mcp-entrypoint"), "SUPPORTED", "");
    }

    public RetrievalStatus handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        Object raw = values.containsKey("projectRoot") ? values.get("projectRoot") : values.get("project_root");
        String projectRoot = raw == null ? "" : String.valueOf(raw);
        if (projectRoot.isBlank()) {
            throw new IllegalArgumentException("switch_project requires projectRoot");
        }
        return facade.switchProject(Path.of(projectRoot));
    }
}
