package io.effective.retrieval.cli.commands;

import java.util.List;

public record DiagnosticsCommand(String severity) {
    public List<String> recoveryHintTypes() {
        return List.of("narrow_query", "try_surface", "continue", "inspect_artifact",
                "inspect_docs", "refresh_index", "adjust_bounds");
    }
}
