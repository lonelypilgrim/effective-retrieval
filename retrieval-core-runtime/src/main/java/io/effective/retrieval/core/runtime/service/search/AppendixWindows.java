package io.effective.retrieval.core.runtime.service.search;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 364 — the appendix-window registry, and the single point where a window name is resolved.
 *
 * <p>Deliberately isomorphic to {@link AppendixPlacements}: a String key rather than an enum (an enum
 * in {@code retrieval-core-api} would make a test-only window unselectable without editing production
 * code, and the constitution forbids closed enums in core for this class of extension point), an
 * immutable shipped registry, a mutable copy for the extension path, and a {@link #get} that resolves
 * unknown names to the default instead of throwing.
 *
 * <p><b>Unknown names resolve, they do not fail.</b> A misspelled window is a degraded-page problem,
 * not a reason to fail an otherwise valid retrieval — and the response reports the window that
 * actually ran, so the agent is never misled about what it received. This is also why the MCP schema
 * declares a described string rather than an enum: an enum would reject the typo at the transport,
 * before this rule could apply.
 */
public final class AppendixWindows {

    /**
     * The shipped default: the appendix is <b>added to</b> the requested size, so turning expansion on
     * cannot evict a row the expansion-off posture would have served.
     *
     * <p>Feature 365 (ROADMAP #243) moved this from {@link ReservedWindow#NAME} after feature 364's
     * per-depth cost measurement; {@code specs/365-additive-appendix-default/evidence/decision.md}
     * carries the SC-012 outcome and the cost table. {@code reserved} stays explicitly requestable and
     * serves exactly the pre-365 page (FR-017).
     *
     * <p><b>This constant is read at BOTH resolutions in {@link #get}</b> — the null-or-blank branch
     * and the {@code getOrDefault} fallback for an unrecognised name — deliberately, and that coupling
     * is a recorded decision rather than an accident of the code: FR-014 asked whether a typo should
     * follow the served default, and the answer, with its reason, is in the <i>FR-014</i> section of
     * that same {@code decision.md}. Splitting this constant in two is the change that would decline
     * it.
     */
    public static final String DEFAULT_NAME = AdditiveWindow.NAME;

    private static final AppendixWindows SHIPPED = defaults();

    private final Map<String, AppendixWindow> byName;
    private final boolean mutable;

    private AppendixWindows(Map<String, AppendixWindow> byName, boolean mutable) {
        this.byName = byName;
        this.mutable = mutable;
    }

    private static AppendixWindows defaults() {
        Map<String, AppendixWindow> windows = new LinkedHashMap<>();
        for (AppendixWindow window : List.of(new ReservedWindow(), new AdditiveWindow())) {
            windows.put(window.name(), window);
        }
        return new AppendixWindows(windows, false);
    }

    /**
     * A fresh mutable registry seeded with the shipped windows. Returning a COPY rather than exposing
     * the shipped instance keeps one test's registration from leaking into every later request in the
     * JVM.
     */
    public static AppendixWindows copyOfDefaults() {
        return new AppendixWindows(new LinkedHashMap<>(SHIPPED.byName), true);
    }

    /**
     * Register a window under its {@link AppendixWindow#name()}.
     *
     * @throws IllegalArgumentException if the name is blank or already taken — a duplicate is a
     *                                  programming error, and failing at registration beats silently
     *                                  shadowing a window and failing at request time
     */
    public void register(AppendixWindow window) {
        Objects.requireNonNull(window, "window");
        if (!mutable) {
            throw new UnsupportedOperationException(
                    "the shipped appendix-window registry is immutable; use AppendixWindows.copyOfDefaults() "
                            + "and inject it into RetrievalService to register '" + window.name() + "'");
        }
        String name = window.name();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("window name is required");
        }
        if (byName.containsKey(name)) {
            throw new IllegalArgumentException("appendix window already registered: " + name);
        }
        byName.put(name, window);
    }

    /** Resolve within THIS registry; unknown/blank/null falls back to the default. Never throws. */
    public AppendixWindow get(String name) {
        if (name == null || name.isBlank()) {
            return byName.get(DEFAULT_NAME);
        }
        return byName.getOrDefault(name.trim(), byName.get(DEFAULT_NAME));
    }

    /** Resolve against the shipped registry — the production entry point. Never throws. */
    public static AppendixWindow resolve(String name) {
        return SHIPPED.get(name);
    }

    /**
     * The production registry — what {@code RetrievalService} resolves against by default.
     *
     * <p>IMMUTABLE: {@link #register} throws on it.
     */
    public static AppendixWindows shipped() {
        return SHIPPED;
    }

    /** The shipped windows, for contract tests that must cover every one of them. */
    public static List<AppendixWindow> all() {
        return List.copyOf(SHIPPED.byName.values());
    }
}
