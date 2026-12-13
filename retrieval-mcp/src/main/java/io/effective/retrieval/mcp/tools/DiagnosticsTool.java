package io.effective.retrieval.mcp.tools;

import java.util.List;

public record DiagnosticsTool(String name) {
    public DiagnosticsTool() {
        this("diagnostics");
    }

    public List<String> recoveryHintTypes() {
        return List.of("narrow_query", "try_surface", "continue", "inspect_artifact",
                "inspect_docs", "refresh_index", "adjust_bounds");
    }
}
