package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;

/**
 * Feature 158 — namespaced {@code scheduling.*} diagnostic codes for the scheduling plugin.
 *
 * <p>Exactly three honesty codes (the v1 diagnostic set), each declared in the
 * {@link SchedulingRetrievalPlugin} descriptor and asserted == the emitted set by the descriptor
 * contract test:
 *
 * <ul>
 *   <li>{@link #TARGET_UNRESOLVED} (INFO) — 0 method + 0 class candidates → no {@code scheduling.runs}
 *       link rather than a guessed/HEURISTIC link.</li>
 *   <li>{@link #TARGET_AMBIGUOUS} (WARN) — ≥2 method candidates → deterministic lexicographically-smallest
 *       pick + this diagnostic.</li>
 *   <li>{@link #CRON_PLACEHOLDER_UNRESOLVED} (INFO) — a {@code ${...}} cron/rate or a {@code *String}
 *       member → the text is kept verbatim, the schedule confidence is INFERRED, and this diagnostic is
 *       emitted (covers BOTH cron and rate placeholders to keep the v1 set minimal).</li>
 * </ul>
 *
 * <p>All three are sampled to at most {@link #SAMPLE_LIMIT} (10) instances per run.
 */
final class SchedulingDiagnosticCodes {

    static final String PRODUCER = "scheduling";

    /** 0 method + 0 class candidates → no link emitted. Severity INFO. */
    static final String TARGET_UNRESOLVED = "scheduling.target_unresolved";

    /** ≥2 candidate methods → deterministic pick + this diagnostic. Severity WARN. */
    static final String TARGET_AMBIGUOUS = "scheduling.target_ambiguous";

    /** A {@code ${...}} cron/rate or a {@code *String} member → verbatim + INFERRED. Severity INFO. */
    static final String CRON_PLACEHOLDER_UNRESOLVED = "scheduling.cron_placeholder_unresolved";

    static final DiagnosticSeverity TARGET_UNRESOLVED_SEVERITY = DiagnosticSeverity.INFO;
    static final DiagnosticSeverity TARGET_AMBIGUOUS_SEVERITY = DiagnosticSeverity.WARN;
    static final DiagnosticSeverity CRON_PLACEHOLDER_UNRESOLVED_SEVERITY = DiagnosticSeverity.INFO;

    /** INFO/WARN sample limit for the three budgeted honesty diagnostics (150/154/155 convention). */
    static final int SAMPLE_LIMIT = 10;

    private SchedulingDiagnosticCodes() {
    }

    static List<String> all() {
        return List.of(
                TARGET_UNRESOLVED,
                TARGET_AMBIGUOUS,
                CRON_PLACEHOLDER_UNRESOLVED);
    }
}
