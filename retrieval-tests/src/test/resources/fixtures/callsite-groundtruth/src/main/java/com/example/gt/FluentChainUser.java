package com.example.gt;

/**
 * FLUENT_CHAIN (feature 304): a THREE-hop chain across three distinct types.
 *
 * <p>Deeper than feature 210's two-hop {@code make().describe()}: resolving {@code finish()} requires
 * typing two successive intermediate results, {@code ChainStart -> ChainMiddle -> ChainTail}. A
 * resolver that types only the first hop stops one link short.
 *
 * <p>Note for the scorer: this source method necessarily contains THREE method calls, so its
 * precision is diluted to at most 1/3 even when the ideal target is hit. That is inherent to the
 * shape, not a defect — Axis A reads recall and the ideal-target hit count, not precision.
 */
public class FluentChainUser {

    private final ChainStart start = new ChainStart();

    /** Ideal target of the labeled call: {@code ChainTail#finish()}. */
    public String viaFluentChain() {
        return start.begin().next().finish();
    }
}
