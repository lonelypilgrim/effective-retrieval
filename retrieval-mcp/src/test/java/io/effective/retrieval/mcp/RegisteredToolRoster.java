package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.Collections;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Feature 441 (SURF-01, FR-001) — the registered MCP tool roster, read from the gateway itself.
 *
 * <p>Consistency guards that mean "every live tool" range over this, never over a transcribed list. The
 * hand-maintained {@code McpServerMain.toolNames()} it replaces was 6 tools short of the 30 the full tier
 * registers, so those guards silently skipped {@code assemble_review_context}, {@code check_facts},
 * {@code get_tool_docs}, {@code query_graph}, {@code read_cached_result} and {@code resolve_symbol}.
 * The two tiers stay separate: a guard chooses {@link #full()} or {@link #core()} explicitly.
 */
public final class RegisteredToolRoster {
    private RegisteredToolRoster() { }

    /** Every tool the full (Advanced) tier registers. */
    public static SortedSet<String> full() {
        return namesOf(McpServerMain.gatewayForTier(true));
    }

    /** Every tool the Core tier registers. */
    public static SortedSet<String> core() {
        return namesOf(McpServerMain.gatewayForTier(false));
    }

    static SortedSet<String> namesOf(McpToolGateway gateway) {
        SortedSet<String> names = gateway.descriptors().stream().map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
        if (names.isEmpty()) {
            throw new IllegalStateException("the gateway registered no tools");
        }
        return Collections.unmodifiableSortedSet(names);
    }
}
