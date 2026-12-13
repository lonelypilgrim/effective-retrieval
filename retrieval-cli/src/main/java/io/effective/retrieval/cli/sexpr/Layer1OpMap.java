package io.effective.retrieval.cli.sexpr;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Feature 184: the frozen Layer-1 vocabulary the parser/validator compile against — the 8 operations,
 * the 20 keys, and the per-operation allowed-key sets derived from the frozen grammar §4
 * ({@code docs/grammar/2026-06-09-layer1-operation-grammar.md}).
 *
 * <p>The per-op sets are the NARROW DSL surface a user writes (grammar §4), intentionally narrower than
 * the fixture tool-coverage union for {@code related}/{@code explain} (the fixture is keyed by MCP tool
 * name and unions keys across several tools per op). A CLI test
 * ({@code Layer1OpMapFixtureParityTest}) asserts these embedded sets stay consistent with the
 * authoritative {@code layer1-op-map.json} fixture so the embedded constant cannot silently drift.
 */
public final class Layer1OpMap {

    private Layer1OpMap() {
    }

    /** The 8 frozen operations (grammar §1). */
    public static final Set<String> OPS = Set.of(
            "find", "related", "change-packet", "trace", "validate", "tests-for", "risk", "explain");

    /** The 20 frozen keys (grammar §2). */
    public static final Set<String> KEYS = Set.of(
            "target", "to", "budget", "intent", "kind", "producer", "path", "module", "depth",
            "paths", "direction", "links", "entrypoint", "table", "action", "projectRoot",
            "force", "verbose", "format", "cursor");

    // Per-op allowed keys (grammar §4). `target` is the positional in the AST; it is included so the
    // frozen vocabulary stays complete, but the validator only checks the `:key` tokens against this set.
    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "find", orderedSet("target", "kind", "producer", "path", "module", "cursor", "format"),
            "related", orderedSet("target", "depth", "format"),
            "change-packet", orderedSet("target", "budget", "intent"),
            "trace", orderedSet("target", "to", "depth", "paths", "direction", "links",
                    "entrypoint", "table", "format"),
            "validate", orderedSet("target", "intent"),
            "tests-for", orderedSet("target"),
            "risk", orderedSet("target", "projectRoot"),
            "explain", orderedSet("target", "projectRoot", "action", "force", "verbose", "format"));

    /** The per-op allowed-key set (grammar §4). Empty if {@code op} is not a frozen operation. */
    public static Set<String> allowedKeys(String op) {
        return ALLOWED.getOrDefault(op, Set.of());
    }

    private static Set<String> orderedSet(String... keys) {
        return new LinkedHashSet<>(java.util.Arrays.asList(keys));
    }
}
