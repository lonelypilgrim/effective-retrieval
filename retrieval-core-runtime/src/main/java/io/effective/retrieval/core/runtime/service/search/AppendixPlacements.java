package io.effective.retrieval.core.runtime.service.search;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 310 — the placement-strategy registry, and the single point where a strategy name is
 * resolved.
 *
 * <p><b>Why a String key and not an enum.</b> An enum in {@code retrieval-core-api} would make
 * SC-009 impossible: a strategy defined only in test sources could not be selected without editing
 * production code, which is exactly what that criterion proves has not happened. The constitution
 * also forbids closed enums in core for this class of extension point. The cost of a String is one
 * resolution rule, kept here so neither MCP, CLI, nor {@code RetrievalService} ever interprets a
 * name.
 *
 * <p><b>Unknown names resolve, they do not fail</b> (FR-018). A misspelled placement is a
 * degraded-ordering problem, not a reason to fail an otherwise valid retrieval — and the response
 * reports the strategy that actually ran, so the agent is never misled about what it received.
 */
public final class AppendixPlacements {

    /** The default whenever graph or inheritance expansion is on (FR-017). */
    public static final String DEFAULT_NAME = ReservedBudgetPlacement.NAME;

    private static final AppendixPlacements SHIPPED = defaults();

    private final Map<String, AppendixPlacementStrategy> byName;
    private final boolean mutable;

    private AppendixPlacements(Map<String, AppendixPlacementStrategy> byName, boolean mutable) {
        this.byName = byName;
        this.mutable = mutable;
    }

    private static AppendixPlacements defaults() {
        Map<String, AppendixPlacementStrategy> strategies = new LinkedHashMap<>();
        for (AppendixPlacementStrategy strategy :
                List.of(new ReservedBudgetPlacement(), new TrailingPlacement())) {
            strategies.put(strategy.name(), strategy);
        }
        return new AppendixPlacements(strategies, false);
    }

    /**
     * A fresh mutable registry seeded with the shipped strategies. The extension path (FR-016b): a
     * caller registers its own strategy without touching this class, the shipped strategies, or the
     * service. Returning a COPY rather than exposing the shipped instance keeps registration from
     * leaking across tests — mutable global state is how a suite starts depending on its own
     * execution order.
     */
    public static AppendixPlacements copyOfDefaults() {
        return new AppendixPlacements(new LinkedHashMap<>(SHIPPED.byName), true);
    }

    /**
     * Register a strategy under its {@link AppendixPlacementStrategy#name()}.
     *
     * @throws IllegalArgumentException if the name is already taken — a duplicate is a programming
     *                                  error, and failing at registration beats silently shadowing a
     *                                  strategy and failing at request time
     */
    public void register(AppendixPlacementStrategy strategy) {
        Objects.requireNonNull(strategy, "strategy");
        // The SHIPPED registry is the one production resolves against. Letting a caller mutate it
        // would make one test's registration leak into every later request in the JVM — the exact
        // global-mutable-state hazard `copyOfDefaults()` exists to avoid. Fail loudly and name the
        // alternative rather than silently accepting a write that changes production behaviour.
        if (!mutable) {
            throw new UnsupportedOperationException(
                    "the shipped placement registry is immutable; use AppendixPlacements.copyOfDefaults() "
                            + "and inject it into RetrievalService to register '" + strategy.name() + "'");
        }
        String name = strategy.name();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("strategy name is required");
        }
        if (byName.containsKey(name)) {
            throw new IllegalArgumentException("placement strategy already registered: " + name);
        }
        byName.put(name, strategy);
    }

    /** Resolve within THIS registry; unknown/blank/null falls back to the default (FR-018). */
    public AppendixPlacementStrategy get(String name) {
        if (name == null || name.isBlank()) {
            return byName.get(DEFAULT_NAME);
        }
        return byName.getOrDefault(name.trim(), byName.get(DEFAULT_NAME));
    }

    /**
     * Resolve against the shipped registry — the production entry point. Null, blank and unknown all
     * yield {@link #DEFAULT_NAME}; this method never throws (FR-018).
     */
    public static AppendixPlacementStrategy resolve(String name) {
        return SHIPPED.get(name);
    }

    /**
     * The production registry — what {@code RetrievalService} resolves against by default.
     *
     * <p>IMMUTABLE: {@link #register} throws on it. Registration goes through
     * {@link #copyOfDefaults()}, which is then injected into the service (FR-016b/SC-009).
     */
    public static AppendixPlacements shipped() {
        return SHIPPED;
    }

    /** The shipped strategies, for contract tests that must cover every one of them. */
    public static List<AppendixPlacementStrategy> all() {
        return List.copyOf(SHIPPED.byName.values());
    }
}
