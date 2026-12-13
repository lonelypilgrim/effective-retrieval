package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.Completeness;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 345 (T061/T062, FR-019 / FR-022 / FR-026) — the ONE projection of the completeness group that
 * both the MCP payload and the CLI operational payload render.
 *
 * <h2>Why it is shared</h2>
 *
 * <p>FR-026 requires identical key names on both surfaces, and A9 requires identical CHARACTERS in
 * {@code value}. Two independent map builders satisfy their own tests and drift on the first rename or
 * the first {@code String.format}. Building both from here makes the parity structural.
 *
 * <p>{@code value} is COPIED, never recomputed. The ratio is derived exactly once, in the core-api
 * factory; a surface that formatted its own {@code double} would emit {@code "0.4"} where the other
 * emits {@code "0.4000"}, and under a comma-decimal locale {@code String.format} would emit
 * {@code "0,4000"} — two processes on one machine disagreeing about one generation.
 *
 * <h2>Why {@link #of} never returns null</h2>
 *
 * <p>Both wires run the shared Rule-1 pass, which strips {@code null} / {@code ""} / {@code []} /
 * <code>{}</code> from the payload tree. So "write the key with a null value" is not representable: it
 * serializes to an omitted key, and an omitted field reads as "fine" — the inference SC-009 forbids and
 * the exact failure this feature exists to fix. Absence is therefore published as a PRESENT group whose
 * {@code value} is the literal {@link Completeness#UNKNOWN}, with both scalars published as {@code 0}
 * and the basis label still stated so a reader knows which basis the absent value would have used.
 *
 * @since 345
 */
public final class CompletenessPayload {

    private CompletenessPayload() {
    }

    /** The completeness group for {@code completeness}, or the UNKNOWN group when it is absent. */
    public static Map<String, Object> of(Completeness completeness) {
        Completeness group = completeness == null ? Completeness.unknown() : completeness;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("value", group.value());
        payload.put("numerator", group.numerator());
        payload.put("denominator", group.denominator());
        payload.put("basisLabel", group.basisLabel());
        payload.put("partialWalk", group.partialWalk());
        return Collections.unmodifiableMap(payload);
    }

    /**
     * The human one-liner both the CLI's plain render and any other prose surface use.
     *
     * <p>The pair rides the ratio here too: a bare {@code 0.4000} is a number an operator cannot check,
     * and FR-006 forbids publishing the ratio without the counts it came from.
     */
    public static String render(Completeness completeness) {
        Completeness group = completeness == null ? Completeness.unknown() : completeness;
        return group.value() + " (" + group.numerator() + "/" + group.denominator() + ")"
                + (group.partialWalk() ? " [partial walk]" : "");
    }
}
