package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 177 (US2, FR-006..FR-010): the {@code get_tool_docs} MCP tool. Given a {@code toolName} (required)
 * and an optional {@code section} (default {@code all}) it returns the FULL, un-slimmed documentation for
 * that tool — recovering exactly what the slimmed {@code tools/list} description + projected inputSchema drop.
 *
 * <p>It is the expansion mechanism for the slim surface and is registered in BOTH tiers (FR-007). Its doc
 * lookup is over the tier-INDEPENDENT {@link ToolDocsService} catalog, so it documents every registered tool
 * even when the server is in Core-only mode (FR-008). Unknown {@code toolName}/{@code section} →
 * structured {@code invalid_parameters} (FR-009), never an empty/null success. CLI {@code tool-docs} routes
 * through the same {@link ToolDocsService} so the two surfaces cannot diverge (Principle V, FR-019).
 */
public class GetToolDocsTool {

    /**
     * The served descriptor sentence. {@link ToolDocsService} starts the manual with this sentence and
     * adds the shared row reconstruction rule.
     */
    // Feature 177 (FR-001): one discriminating sentence carrying the keyword(s) documentation/docs/tool.
    static final String DESCRIPTION =
            "Return the full documentation (parameters, output schema, manual, examples) for any named "
                    + "tool, even one not in the active tier.";

    public String name() {
        return "get_tool_docs";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor(
                "get_tool_docs",
                DESCRIPTION,
                "mcp/tools/get_tool_docs.schema.json", "mcp/tools/get_tool_docs.schema.json",
                262_144, "FAST", List.of(), List.of("mcp-entrypoint"), "SUPPORTED", "");
    }

    /**
     * Resolve docs for {@code toolName}[{@code section}]. Shared with the CLI {@code tool-docs} command.
     * Returns either the requested doc payload (success) or a structured {@code invalid_parameters} envelope.
     */
    public Object handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        Object rawToolName = values.get("toolName");
        String toolName = rawToolName == null ? "" : String.valueOf(rawToolName).trim();
        Object rawSection = values.get("section");
        String section = rawSection == null || String.valueOf(rawSection).isBlank()
                ? "all"
                : String.valueOf(rawSection).trim();

        // Feature 269 (FR-006): DISPATCH ORDER MATTERS. The tool-independent routing sections
        // (catalog/workflows) are evaluated FIRST — before the toolName-required check — so they are
        // reachable with NO toolName, and any supplied toolName is IGNORED entirely (the payload is
        // byte-identical with or without it). Do NOT move this below the toolName validation: that would
        // break the "callable without toolName" contract. Unknown sections still fall through to the
        // per-tool error contract below (FR-014).
        if (ToolDocsService.isToolIndependentSection(section)) {
            return ToolDocsService.docs(null, section);
        }

        // All remaining sections (params/output/manual/examples/all + the per-tool routing section) require
        // a valid toolName (FR-007: routing inherits the established per-tool error contract exactly).
        if (toolName.isBlank()) {
            return invalidParameters("toolName is required; valid tools: " + sortedToolNames());
        }
        if (!ToolDocsService.isKnownTool(toolName)) {
            return invalidParameters("unknown tool '" + toolName + "'; valid tools: " + sortedToolNames());
        }
        if (!ToolDocsService.isKnownSection(section)) {
            return invalidParameters("unknown section '" + section + "' for " + toolName
                    + "; available: " + String.join("|", ToolDocsService.SECTIONS));
        }
        return ToolDocsService.docs(toolName, section);
    }

    private static String sortedToolNames() {
        List<String> names = new ArrayList<>(ToolDocsService.toolNames());
        java.util.Collections.sort(names);
        return String.join(", ", names);
    }

    private static Map<String, Object> invalidParameters(String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", "invalid_parameters");
        payload.put("message", message);
        payload.put("tool", "get_tool_docs");
        return payload;
    }
}
