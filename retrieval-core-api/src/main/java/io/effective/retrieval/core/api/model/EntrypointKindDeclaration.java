package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Objects;

/**
 * Feature 249 (D1) — the per-kind SDK declaration a plugin contributes through the additive
 * {@code RetrievalPlugin.entrypointKinds()} hook, by which the core {@code EntrypointKindRegistry} learns
 * which artifact kind is an entrypoint and how to resolve its handler.
 *
 * <p>The handler resolution is an ORDERED list of link types to walk from the entrypoint artifact to its
 * handler. An EMPTY {@code handlerLinkChain} encodes SELF: the entrypoint IS its own handler (no link to
 * walk — the forward {@code calls}* walk runs from the entrypoint artifact itself). A one-element chain is
 * a single hop (e.g. {@code [spring.endpoint.handled_by]}, {@code [scheduling.runs]}); a two-element chain
 * is the verified web case ({@code [web.routes_to, web.handled_by]}). There is no separate SELF sentinel
 * string — the empty list is unambiguous.
 *
 * <p>This record validates only null-safety (INV-D1): the {@code entrypointKind} is non-null/non-blank and
 * the chain is a null-safe immutable copy with no null elements. The NAMESPACED-syntax check on the kind
 * and the format-only (non-blank + contains {@code .}) check on each chain link run at registry build time
 * ({@code EntrypointKindRegistry.build}), NOT here, and there is intentionally NO check that a chain link
 * is a <em>registered</em> link type (no {@code EdgeTypeRegistry}/{@code SchemaRegistry} coupling — H-3).
 *
 * <p>Feature 261 (D-1a-i): an additive {@code terminalFanOut} flag declares that the kind's TERMINAL hop
 * MAY resolve to more than one handler (e.g. an XML route whose named handler is an overloaded Java method
 * → one {@code handled_by} link per overload). When {@code true} the core read model surfaces ALL terminal
 * candidates (one row each, ordered by target id) and emits {@code entrypoint.ambiguous_handler} when &gt;1;
 * when {@code false} (the default, every pre-261 kind) the read model keeps the byte-identical single-hop
 * MIN(targetId) collapse <em>regardless of how many terminal links the snapshot happens to carry</em>, so
 * the four existing kinds are pinned to singleton by the flag, not by link cardinality (the 249 golden is
 * impossible to regress). The backward-compatible 2-arg constructor defaults {@code terminalFanOut=false}
 * so every existing declaration compiles and behaves byte-unchanged.
 *
 * @param entrypointKind   the artifact {@code kind()} treated as an entrypoint (namespaced)
 * @param handlerLinkChain the ordered link-type chain from the entrypoint to its handler; EMPTY = SELF
 * @param terminalFanOut   whether the terminal hop may resolve to &gt;1 handler (default {@code false})
 */
public record EntrypointKindDeclaration(String entrypointKind, List<String> handlerLinkChain,
                                        boolean terminalFanOut) {

    public EntrypointKindDeclaration {
        Objects.requireNonNull(entrypointKind, "entrypointKind");
        if (entrypointKind.isBlank()) {
            throw new IllegalArgumentException("entrypointKind must not be blank");
        }
        entrypointKind = entrypointKind.trim();
        List<String> chain = handlerLinkChain == null ? List.of() : handlerLinkChain;
        for (String link : chain) {
            Objects.requireNonNull(link, "handlerLinkChain element");
        }
        handlerLinkChain = List.copyOf(chain);
    }

    /**
     * Backward-compatible 2-arg constructor (pre-261 call shape): {@code terminalFanOut} defaults to
     * {@code false} so every existing declaration (the four kinds + annotation-entrypoint) is byte-unchanged.
     */
    public EntrypointKindDeclaration(String entrypointKind, List<String> handlerLinkChain) {
        this(entrypointKind, handlerLinkChain, false);
    }

    /** True iff this declares a SELF handler (empty chain — the entrypoint is its own handler). */
    public boolean isSelf() {
        return handlerLinkChain.isEmpty();
    }
}
