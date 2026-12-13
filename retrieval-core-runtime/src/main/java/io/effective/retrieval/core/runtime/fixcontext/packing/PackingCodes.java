package io.effective.retrieval.core.runtime.fixcontext.packing;

import java.util.List;
import java.util.Set;

/**
 * Feature 156 — the CLOSED diagnostic-code vocabulary for the {@code pluginSettings.packing.*} config loader,
 * mirroring {@code ChangeRiskCodes} (constitution I/II: closed Java enums are forbidden in the cross-surface
 * contract; namespaced plain STRING constants instead). A malformed value (non-map, non-Number, negative,
 * NaN/Infinite, fractional/non-integral) falls back to the DEFAULT for that value and appends
 * {@link #MALFORMED_SETTINGS}; an unknown top-level key under {@code packing} appends {@link #UNKNOWN_KEY}.
 */
public final class PackingCodes {

    private PackingCodes() {
    }

    /** The {@code pluginSettings} sub-block the loader reads (the 153 {@code ChangeRiskWeights} mould). */
    public static final String SETTINGS_KEY = "packing";

    /** The role-weight table key under {@code packing}. */
    public static final String ROLE_WEIGHTS_KEY = "roleWeights";

    /** The confidence basis-point mapping key under {@code packing}. */
    public static final String CONFIDENCE_KEY = "confidence";

    /** The fixed known-key order — drives the deterministic warning order (validated before unknown keys). */
    public static final List<String> KNOWN_KEYS = List.of(ROLE_WEIGHTS_KEY, CONFIDENCE_KEY);

    /** A malformed config value fell back to the DEFAULT for that value. */
    public static final String MALFORMED_SETTINGS = "packing.malformed_settings";

    /** An unknown key appeared under {@code packing}. */
    public static final String UNKNOWN_KEY = "packing.unknown_key";

    /** The CLOSED configWarnings set (2 codes). */
    public static final Set<String> CONFIG_WARNING_CODES = Set.of(MALFORMED_SETTINGS, UNKNOWN_KEY);
}
