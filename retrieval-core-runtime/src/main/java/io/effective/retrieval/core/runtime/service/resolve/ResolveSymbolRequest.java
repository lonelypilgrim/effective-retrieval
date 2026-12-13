package io.effective.retrieval.core.runtime.service.resolve;

/** Feature 292 (FR-001) — parsed resolve_symbol request shared by MCP and CLI. */
public record ResolveSymbolRequest(String name, String kind, Integer limit) {

    public static final int DEFAULT_LIMIT = 10;
    public static final int MAX_LIMIT = 50;

    public ResolveSymbolRequest {
        // name validated at service boundary (blank → reject)
    }
}
