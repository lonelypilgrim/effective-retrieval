package io.effective.retrieval.core.runtime.service.resolve;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Feature 292 (FR-001) — parsed resolve_symbol request shared by MCP and CLI. */
public record ResolveSymbolRequest(String name, String kind, Integer limit,
        @JsonInclude(JsonInclude.Include.NON_NULL) String callerPage) {

    public ResolveSymbolRequest(String name, String kind, Integer limit) {
        this(name, kind, limit, null);
    }

    /** Syntactic eligibility only. Binding is checked inside each verified read. */
    public static boolean validCallerPage(String value) {
        return CallerPages.validSelector(value);
    }

    public static final int DEFAULT_LIMIT = 10;
    public static final int MAX_LIMIT = 50;

    public ResolveSymbolRequest {
        // name validated at service boundary (blank → reject)
    }
}
