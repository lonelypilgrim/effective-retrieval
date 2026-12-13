package io.effective.retrieval.core.runtime.negative;

/**
 * Feature 166 — the closed, core-owned constraint actionability set. {@code DO_NOT} is a hard, certain hazard
 * (every supporting evidence row EXACT/MANUAL); {@code ADVISORY} is a warning derived from any uncertain
 * (INFERRED/HEURISTIC) evidence or a path heuristic — never a blocker (FR-003). {@code DO_NOT} sorts before
 * {@code ADVISORY} in the deterministic constraint order (R4/FR-012).
 */
public enum Severity {
    DO_NOT,
    ADVISORY
}
