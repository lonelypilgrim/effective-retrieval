package io.effective.retrieval.core.runtime.service.search;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 311 — the tie-break registry, and the single point where a rule name is resolved.
 *
 * <p>Deliberately the same shape as feature 310's {@code AppendixPlacements}, <b>including the two
 * defects its gates found and fixed</b>, because the two are sibling seams one stage apart and
 * configuring them differently would be the confusing outcome:
 *
 * <ul>
 *   <li><b>{@link #shipped()} is immutable.</b> 310's second {@code diff} round found its sibling
 *       returning a mutable singleton, so a test calling {@code register()} could poison production
 *       resolution for the life of the JVM. {@link #register} throws here and names the alternative.</li>
 *   <li><b>Resolution goes through an injected instance</b>, not a static call buried in the service.
 *       310's first {@code diff} round found that a statically-resolved registry made a test-only
 *       strategy unable to govern a <i>served</i> order, which turned the corresponding success
 *       criterion into decoration.</li>
 * </ul>
 *
 * <p><b>Why a String key and not an enum.</b> The constitution forbids closed enums in core for this
 * class of extension point, and a closed set would make a test-only rule unselectable — the defect
 * above. The cost is one resolution rule, kept here so that neither MCP, CLI nor
 * {@code RetrievalService} ever interprets a name.
 *
 * <p><b>Unknown names resolve, they do not fail</b> (FR-011). A misspelled rule is a degraded-ordering
 * problem, not a reason to fail an otherwise valid retrieval — and the {@code tie_break.applied}
 * diagnostic reports the rule that actually <i>ran</i>, so an agent is never misled about which
 * ordering produced the rows it is reading.
 */
public final class TieBreakRules {

    /** The default whenever an appendix is produced (FR-008). */
    public static final String DEFAULT_NAME = SubjectCouplingTieBreak.NAME;

    private static final TieBreakRules SHIPPED = defaults();

    private final Map<String, TieBreakRule> byName;
    private final boolean mutable;

    private TieBreakRules(Map<String, TieBreakRule> byName, boolean mutable) {
        this.byName = byName;
        this.mutable = mutable;
    }

    private static TieBreakRules defaults() {
        Map<String, TieBreakRule> rules = new LinkedHashMap<>();
        for (TieBreakRule rule : List.of(new SubjectCouplingTieBreak(), new AlphabeticalTieBreak())) {
            rules.put(rule.name(), rule);
        }
        return new TieBreakRules(rules, false);
    }

    /**
     * A fresh mutable registry seeded with the shipped rules — the extension path. Returning a COPY
     * rather than the shipped instance keeps a registration from leaking across tests; mutable global
     * state is how a suite starts depending on its own execution order.
     */
    public static TieBreakRules copyOfDefaults() {
        return new TieBreakRules(new LinkedHashMap<>(SHIPPED.byName), true);
    }

    /**
     * Register a rule under its {@link TieBreakRule#name()}.
     *
     * @throws UnsupportedOperationException on the shipped registry — see the class javadoc
     * @throws IllegalArgumentException      if the name is blank or already taken; a duplicate is a
     *                                       programming error, and failing at registration beats
     *                                       silently shadowing a rule and failing at request time
     */
    public void register(TieBreakRule rule) {
        Objects.requireNonNull(rule, "rule");
        if (!mutable) {
            throw new UnsupportedOperationException(
                    "the shipped tie-break registry is immutable; use TieBreakRules.copyOfDefaults() "
                            + "and inject it into RetrievalService to register '" + rule.name() + "'");
        }
        String name = rule.name();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("rule name is required");
        }
        if (byName.containsKey(name)) {
            throw new IllegalArgumentException("tie-break rule already registered: " + name);
        }
        byName.put(name, rule);
    }

    /** Resolve within THIS registry; unknown/blank/null falls back to the default (FR-011). */
    public TieBreakRule get(String name) {
        if (name == null || name.isBlank()) {
            return byName.get(DEFAULT_NAME);
        }
        return byName.getOrDefault(name.trim(), byName.get(DEFAULT_NAME));
    }

    /**
     * Resolve against the shipped registry — the production entry point. Null, blank and unknown all
     * yield {@link #DEFAULT_NAME}; this method never throws (FR-011).
     */
    public static TieBreakRule resolve(String name) {
        return SHIPPED.get(name);
    }

    /**
     * The production registry — what {@code RetrievalService} resolves against by default.
     *
     * <p>IMMUTABLE: {@link #register} throws on it. Registration goes through
     * {@link #copyOfDefaults()}, which is then injected into the service.
     */
    public static TieBreakRules shipped() {
        return SHIPPED;
    }

    /** The shipped rules, for the contract test that must cover every one of them (TQ-007). */
    public static List<TieBreakRule> all() {
        return List.copyOf(SHIPPED.byName.values());
    }
}
