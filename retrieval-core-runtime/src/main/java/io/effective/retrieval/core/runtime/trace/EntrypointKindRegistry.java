package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.NamespacedName;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 249 (FR-003, D3, INV-R1..R3) — the central, deterministic, plugin-contributed entrypoint-kind
 * registry. Built ONCE from the live {@link RetrievalPlugin} list's {@code entrypointKinds()} declarations
 * on the real boot path ({@code RetrievalRuntimeFactory}), it answers, per artifact kind, whether the kind
 * is an entrypoint and the ordered handler link-type chain to resolve its handler (EMPTY = SELF). It
 * replaces the hardcoded {@code ENTRYPOINT_KINDS} set + {@code resolveHandler} switch that used to live in
 * {@link EntrypointTraceReadModel}, removing the Principle I coupling (no framework kind/link literal in
 * core).
 *
 * <p>The build mirrors {@code EdgeTypeRegistry.build}: a {@link TreeMap} keyed by kind → deterministic
 * across JVMs (no {@code Map.copyOf}, the 173 hash-seed lesson); {@link NamespacedName#requireValid} on
 * each kind; a FORMAT-ONLY check on each chain link (non-blank + namespaced, contains a {@code .}) with NO
 * coupling to {@code EdgeTypeRegistry}/{@code SchemaRegistry} (H-3 — the byte-identical golden catches any
 * migrated-kind chain typo, and the {@code entrypoint.annotated} chain is empty/SELF); and a fail-fast
 * {@link IllegalStateException} ONLY when two plugins declare the SAME kind with a DIFFERENT chain
 * (identical re-declaration is legal, mirroring {@code EdgeTypeRegistry}'s permit-identical/throw-on-conflict
 * semantics — H-1). There are NO core-seeded defaults (D4): a kind exists exactly when an owner plugin
 * declares it.
 */
public final class EntrypointKindRegistry {

    private final Map<String, List<String>> byKind;
    // Feature 261 (D-1a-i): the set of kinds whose terminal hop may resolve to >1 handler (fan-out). A
    // kind absent from this set is single-hop collapse (the byte-identical pre-261 behavior).
    private final Set<String> fanOutKinds;

    private EntrypointKindRegistry(Map<String, List<String>> byKind, Set<String> fanOutKinds) {
        this.byKind = byKind;
        this.fanOutKinds = fanOutKinds;
    }

    /**
     * Build the registry from all loaded plugins' {@code entrypointKinds()} declarations. Deterministic;
     * throws {@link IllegalStateException} on a same-kind/different-chain conflict (H-1) or a malformed
     * chain link (H-3). NO core-seeded defaults (D4).
     */
    public static EntrypointKindRegistry build(List<RetrievalPlugin> plugins) {
        Map<String, List<String>> acc = new TreeMap<>();
        Set<String> fanOut = new TreeSet<>();
        List<RetrievalPlugin> safe = plugins == null ? List.of() : plugins;
        for (RetrievalPlugin plugin : safe) {
            for (EntrypointKindDeclaration declaration : plugin.entrypointKinds()) {
                String kind = NamespacedName.requireValid(declaration.entrypointKind(), "entrypoint kind");
                List<String> chain = validatedChain(kind, declaration.handlerLinkChain());
                List<String> existing = acc.get(kind);
                if (existing == null) {
                    acc.put(kind, chain);
                    if (declaration.terminalFanOut()) {
                        fanOut.add(kind);
                    }
                } else {
                    // Identical re-declaration is legal; conflicting chain OR conflicting fan-out is not
                    // (mirrors EdgeTypeRegistry permit-identical/throw-on-conflict semantics — H-1).
                    if (!existing.equals(chain)) {
                        throw new IllegalStateException("Entrypoint kind '" + kind
                                + "' is declared with CONFLICTING handler chains: " + existing + " vs "
                                + chain + " — two plugins declare the same kind with a different chain.");
                    }
                    if (fanOut.contains(kind) != declaration.terminalFanOut()) {
                        throw new IllegalStateException("Entrypoint kind '" + kind
                                + "' is declared with CONFLICTING terminalFanOut flags — two plugins declare "
                                + "the same kind with a different fan-out capability.");
                    }
                }
            }
        }
        return new EntrypointKindRegistry(acc, Set.copyOf(fanOut));
    }

    private static List<String> validatedChain(String kind, List<String> chain) {
        for (String link : chain) {
            if (link == null || link.isBlank()) {
                throw new IllegalStateException("Entrypoint kind '" + kind
                        + "' has a blank handler-chain link.");
            }
            if (!link.contains(".")) {
                throw new IllegalStateException("Entrypoint kind '" + kind
                        + "' has a non-namespaced handler-chain link '" + link
                        + "' (must contain a '.').");
            }
        }
        return List.copyOf(chain);
    }

    /** An EMPTY registry — the default {@code RetrievalService} field (honest "no entrypoint kinds"). */
    public static EntrypointKindRegistry empty() {
        return new EntrypointKindRegistry(Map.of(), Set.of());
    }

    /** True iff {@code kind} was declared as an entrypoint by some loaded plugin. */
    public boolean isEntrypointKind(String kind) {
        return kind != null && byKind.containsKey(kind);
    }

    /**
     * Feature 261 (D-1a-i): true iff {@code kind} declared {@code terminalFanOut=true} — its terminal hop
     * may resolve to &gt;1 handler, so the read model surfaces ALL terminal candidates and emits
     * {@code entrypoint.ambiguous_handler} when &gt;1. False for every pre-261 kind (single-hop collapse).
     */
    public boolean fansOut(String kind) {
        return kind != null && fanOutKinds.contains(kind);
    }

    /**
     * The ordered handler link-type chain for {@code kind} (EMPTY = SELF; EMPTY also for an unknown kind —
     * callers must gate on {@link #isEntrypointKind} first to distinguish SELF from unknown).
     */
    public List<String> handlerChain(String kind) {
        return byKind.getOrDefault(kind, List.of());
    }

    /** All registered entrypoint kinds, sorted (deterministic). */
    public Set<String> kinds() {
        return byKind.keySet();
    }
}
