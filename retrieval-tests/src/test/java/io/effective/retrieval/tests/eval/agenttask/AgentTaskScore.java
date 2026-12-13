package io.effective.retrieval.tests.eval.agenttask;

import java.util.List;

/**
 * Feature 170 — the structured result of one agent-task benchmark row (spec Key Entities "Agent-Task
 * Score"; FR-004). A pure value: a pass/fail flag, a numeric score (completeness fraction / P@k /
 * recall; 1.0 for a boolean-PASS row, 0.0 for a boolean-FAIL), the concrete artifact ids/fields the
 * scorer checked ({@code evidence}), and the expected-but-missing items ({@code missing}).
 *
 * <p><b>Invariants</b> (canonical ctor, deterministic rendering — FR-011):
 * <ul>
 *   <li>{@code row} non-blank; {@code score} ∈ {@code [0.0, 1.0]}.</li>
 *   <li>{@code evidence}/{@code missing} are copied immutably and SORTED with {@code String::compareTo}
 *       so render + signature are byte-stable (the 169 hash-seed lesson).</li>
 *   <li>FR-012 — a {@code passed==true} score MUST carry non-empty {@code evidence} (a row never
 *       reports PASS without naming the ground-truth signal it verified).</li>
 *   <li>data-model invariant — a {@code passed==true} score MUST carry EMPTY {@code missing} (a full
 *       PASS cannot have outstanding missing facets; this forces the {@code packet.completeness}
 *       "wrong expected facet id" negative control to FLIP {@code passed} rather than report PASS with
 *       a populated {@code missing}).</li>
 * </ul>
 */
public record AgentTaskScore(
        String row,
        boolean passed,
        double score,
        List<String> evidence,
        List<String> missing
) {
    public AgentTaskScore {
        if (row == null || row.isBlank()) {
            throw new IllegalArgumentException("row must be non-blank");
        }
        if (!(score >= 0.0) || !(score <= 1.0)) {
            throw new IllegalArgumentException("score must be in [0.0, 1.0]; was " + score);
        }
        evidence = sortedCopy(evidence);
        missing = sortedCopy(missing);
        if (passed && evidence.isEmpty()) {
            throw new IllegalArgumentException(
                    "a passing row must cite non-empty evidence (FR-012): " + row);
        }
        if (passed && !missing.isEmpty()) {
            throw new IllegalArgumentException(
                    "a passing row must have empty missing (a full PASS has no outstanding facets): "
                            + row + " missing=" + missing);
        }
    }

    private static List<String> sortedCopy(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> copy = new java.util.ArrayList<>(values);
        copy.sort(String::compareTo);
        return List.copyOf(copy);
    }
}
