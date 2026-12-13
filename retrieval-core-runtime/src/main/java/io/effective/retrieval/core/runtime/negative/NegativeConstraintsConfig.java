package io.effective.retrieval.core.runtime.negative;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Feature 166 — profile-driven configuration for the {@code negativeConstraints} block, loaded via
 * {@link #fromProfile(Map, Consumer)} mirroring the 153 {@code ChangeRiskWeights.fromProfile} pattern: absent
 * or valid config → all rules ON; malformed/unknown input → a CLOSED {@code configWarnings} code, never a hard
 * failure (FR-015).
 *
 * <p>Supports: {@code disabledRules} (suppress a rule code entirely), {@code downgradeToAdvisory} (a rule's
 * DO_NOT becomes ADVISORY), and {@code generatedPathGlobs} (the path-heuristic ADVISORY source for
 * DO_NOT_EDIT_GENERATED). Framework rules also auto-suppress when the producing plugin emitted no facts (no
 * config needed — a corpus with no MyBatis facts simply finds no {@code class.implements_statement} links).
 */
public final class NegativeConstraintsConfig {

    static final String SETTINGS_KEY = "negativeConstraints";
    static final String DISABLED_RULES_KEY = "disabledRules";
    static final String DOWNGRADE_KEY = "downgradeToAdvisory";
    static final String GLOBS_KEY = "generatedPathGlobs";

    /** Hard cap on {@code generatedPathGlobs} entries (O2-glob); overflow dropped + warning. */
    static final int MAX_GLOBS = 64;

    /** The zero-config default: every rule ON, no downgrades, no globs. */
    public static final NegativeConstraintsConfig DEFAULT =
            new NegativeConstraintsConfig(Set.of(), Set.of(), List.of());

    private final Set<String> disabledRules;
    private final Set<String> downgradeToAdvisory;
    private final List<String> generatedPathGlobs;

    NegativeConstraintsConfig(Set<String> disabledRules, Set<String> downgradeToAdvisory,
                              List<String> generatedPathGlobs) {
        this.disabledRules = Set.copyOf(disabledRules);
        this.downgradeToAdvisory = Set.copyOf(downgradeToAdvisory);
        this.generatedPathGlobs = List.copyOf(generatedPathGlobs);
    }

    /** True when rule {@code code} is suppressed entirely (no constraint emitted). */
    public boolean isDisabled(String code) {
        return disabledRules.contains(code);
    }

    /** True when rule {@code code}'s DO_NOT should be downgraded to ADVISORY. */
    public boolean isDowngraded(String code) {
        return downgradeToAdvisory.contains(code);
    }

    /** The validated generated-sources path globs (ADVISORY heuristic for DO_NOT_EDIT_GENERATED). */
    public List<String> generatedPathGlobs() {
        return generatedPathGlobs;
    }

    /**
     * Load {@code pluginSettings.negativeConstraints.*}. Absent profile/block → {@link #DEFAULT} + empty sink.
     * A non-map block → {@link NegativeConstraintCodes#CONFIG_MALFORMED_SETTINGS} + DEFAULT. An unknown rule
     * code in {@code disabledRules}/{@code downgradeToAdvisory} → {@link NegativeConstraintCodes#CONFIG_UNKNOWN_RULE}
     * (the known codes still apply). A malformed/empty/blank glob entry →
     * {@link NegativeConstraintCodes#CONFIG_MALFORMED_GLOB} + drop; the glob list is capped at
     * {@link #MAX_GLOBS}, overflow dropped + {@link NegativeConstraintCodes#CONFIG_TOO_MANY_GLOBS}. Never throws.
     *
     * @param pluginSettings the {@code pluginSettings} map (may be null/empty)
     * @param warningSink    appends CLOSED configWarnings codes (may be null to discard)
     */
    public static NegativeConstraintsConfig fromProfile(Map<String, Object> pluginSettings,
                                                        Consumer<String> warningSink) {
        if (pluginSettings == null || pluginSettings.isEmpty()) {
            return DEFAULT;
        }
        Object raw = pluginSettings.get(SETTINGS_KEY);
        if (raw == null) {
            return DEFAULT;
        }
        if (!(raw instanceof Map<?, ?> block)) {
            emit(warningSink, NegativeConstraintCodes.CONFIG_MALFORMED_SETTINGS);
            return DEFAULT;
        }
        Set<String> disabled = ruleCodeList(block.get(DISABLED_RULES_KEY), warningSink);
        Set<String> downgrade = ruleCodeList(block.get(DOWNGRADE_KEY), warningSink);
        List<String> globs = globList(block.get(GLOBS_KEY), warningSink);
        return new NegativeConstraintsConfig(disabled, downgrade, globs);
    }

    /** Parse a rule-code list, dropping (with a warning) any code not in the CLOSED rule set. */
    private static Set<String> ruleCodeList(Object raw, Consumer<String> sink) {
        if (raw == null) {
            return Set.of();
        }
        if (!(raw instanceof List<?> list)) {
            emit(sink, NegativeConstraintCodes.CONFIG_MALFORMED_SETTINGS);
            return Set.of();
        }
        Set<String> known = new LinkedHashSet<>();
        boolean unknownSeen = false;
        for (Object entry : list) {
            String code = entry == null ? null : String.valueOf(entry).trim();
            if (code == null || code.isBlank()) {
                emit(sink, NegativeConstraintCodes.CONFIG_MALFORMED_SETTINGS);
                continue;
            }
            if (NegativeConstraintCodes.RULE_CODES.contains(code)) {
                known.add(code);
            } else {
                unknownSeen = true;
            }
        }
        if (unknownSeen) {
            emit(sink, NegativeConstraintCodes.CONFIG_UNKNOWN_RULE);
        }
        return known;
    }

    /** Parse + per-entry-validate the glob list (O2-glob): malformed/empty dropped + warning; cap at MAX_GLOBS. */
    private static List<String> globList(Object raw, Consumer<String> sink) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            emit(sink, NegativeConstraintCodes.CONFIG_MALFORMED_SETTINGS);
            return List.of();
        }
        List<String> globs = new ArrayList<>();
        boolean overflowed = false;
        for (Object entry : list) {
            String glob = entry == null ? null : String.valueOf(entry).trim();
            if (glob == null || glob.isBlank() || !isValidGlob(glob)) {
                emit(sink, NegativeConstraintCodes.CONFIG_MALFORMED_GLOB);
                continue;
            }
            if (globs.size() >= MAX_GLOBS) {
                overflowed = true;
                continue;
            }
            globs.add(glob);
        }
        if (overflowed) {
            emit(sink, NegativeConstraintCodes.CONFIG_TOO_MANY_GLOBS);
        }
        return globs;
    }

    /** A glob is valid when it compiles as a glob {@code PathMatcher} (rejects malformed syntax). */
    private static boolean isValidGlob(String glob) {
        try {
            java.nio.file.FileSystems.getDefault().getPathMatcher("glob:" + glob);
            return true;
        } catch (IllegalArgumentException | UnsupportedOperationException ex) {
            return false;
        }
    }

    private static void emit(Consumer<String> sink, String code) {
        if (sink != null) {
            sink.accept(code);
        }
    }

    /** Deterministically-sorted distinct configWarnings codes from a collected list. */
    public static List<String> sortedDistinct(List<String> warnings) {
        return new ArrayList<>(new TreeSet<>(warnings == null ? List.of() : warnings));
    }
}
