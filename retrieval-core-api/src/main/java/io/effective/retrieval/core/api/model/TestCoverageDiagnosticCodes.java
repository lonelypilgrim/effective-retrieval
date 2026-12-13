package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 200 — closed diagnostic codes for the {@code get_test_coverage} read model's honest-empty
 * explanations. Mirrors {@link FlowDiagnosticCodes}: namespaced {@code namespace.name} constants validated
 * by the shared {@link NamespacedName} convention, surfaced through the existing structured
 * {@link Diagnostic} channel.
 *
 * <p>The two codes are emitted at the two real coverage seams (NOT by re-deriving a kind list):
 * {@link #NO_ENTRIES} when a resolved subject WITH a coverage direction yields zero entries, and
 * {@link #SUBJECT_NOT_COVERABLE} for a kind with NO coverage direction at all. The {@code not-indexed}
 * envelope stays diagnostic-free.
 */
public final class TestCoverageDiagnosticCodes {

    /** Producer string the coverage read model stamps on its diagnostics (matches the core-runtime owner). */
    public static final String PRODUCER = "core-runtime";

    /** A resolved coverable subject (has a covers/covered_by direction) returned zero entries. */
    public static final String NO_ENTRIES = "test_coverage.no_entries";

    /** The subject's kind has no coverage direction at all (e.g. a db.table or interface fallback). */
    public static final String SUBJECT_NOT_COVERABLE = "test_coverage.subject_not_coverable";

    /**
     * Feature 259 lane (caveat) — emitted when a subject has NO call-evidence {@code tests} coverage
     * (empty OR naming-only entries) AND a persisted, generic recall-incompleteness signal is present in
     * the indexed graph (FR-013/FR-018). It tells an agent that the absence of a link is a recall lower
     * bound — "no link found, NEVER no test" — and carries a concrete recovery action. The trigger keys
     * ONLY on link-absence + the GENERIC signal; NO framework name participates (Principle I).
     */
    public static final String RECALL_LOWER_BOUND = "test_coverage.recall_lower_bound";

    /**
     * Feature 345 (US4, FR-024/FR-025) — the subject could not be resolved because the BOUND generation
     * holds no artifacts at all. Distinct from {@link #NO_ENTRIES}, which is a resolved subject with no
     * coverage: here there was nothing to resolve against.
     *
     * <p>It exists because FR-024 stops routing a bound zero-artifact generation to the
     * {@code test_coverage.not_indexed} envelope. Without a reason code, the replacement would be an
     * {@code ok} answer with zero entries and no explanation — which reads as "this subject has no
     * tests" and is a worse lie than the one being removed.
     */
    public static final String GENERATION_EMPTY = "test_coverage.generation_empty";

    /**
     * Feature 259 lane (caveat) — the GENERIC suffix the core matches a recall-incompleteness signal by.
     * Any plugin may raise a diagnostic whose code ends with this suffix (e.g.
     * {@code tests.recall_incomplete}) WITHOUT a core change; the core never matches a framework name
     * (Principle I / FR-018). Exposed so the read model and its tests share ONE definition.
     */
    public static final String RECALL_INCOMPLETE_SUFFIX = ".recall_incomplete";

    /**
     * True when {@code diagnosticCode} is a generic recall-incompleteness signal (matches by
     * {@link #RECALL_INCOMPLETE_SUFFIX} only — never by a framework/plugin name).
     */
    public static boolean isRecallIncompleteSignal(String diagnosticCode) {
        return diagnosticCode != null && diagnosticCode.endsWith(RECALL_INCOMPLETE_SUFFIX);
    }

    private static final List<String> ALL = List.of(
            NO_ENTRIES,
            SUBJECT_NOT_COVERABLE,
            RECALL_LOWER_BOUND,
            GENERATION_EMPTY
    );

    private TestCoverageDiagnosticCodes() {
    }

    public static List<String> all() {
        return ALL;
    }
}
