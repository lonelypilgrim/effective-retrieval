package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 215 (RC2b): the deterministic fact-check of one architecture {@link ClaimInput} against the graph.
 * Lives in the deterministic zone (Zone 1) — produced with NO model running.
 *
 * @param type    the claim family token (e.g. {@code depends-only-on})
 * @param subject the claim subject's resolved artifact id (or the input ref when unresolved)
 * @param value   the asserted value (allowed dependency / layer name; empty for no-cycle)
 * @param verdict {@code CONFIRMED | REFUTED | UNVERIFIABLE}
 * @param evidence supporting artifact ids / module-path cycle / module+role (may be empty)
 * @param reason  a short explanation (always present for REFUTED/UNVERIFIABLE; may be empty for CONFIRMED)
 */
public record ClaimCheck(
        String type,
        String subject,
        String value,
        ClaimVerdict verdict,
        List<String> evidence,
        String reason) {

    public ClaimCheck {
        type = type == null ? "" : type;
        subject = subject == null ? "" : subject;
        value = value == null ? "" : value;
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        reason = reason == null ? "" : reason;
    }
}
