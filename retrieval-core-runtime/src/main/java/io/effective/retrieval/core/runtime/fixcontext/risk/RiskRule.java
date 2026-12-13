package io.effective.retrieval.core.runtime.fixcontext.risk;

import java.util.List;

/**
 * Feature 181 — a single declarative risk rule. SELECTS/COMPARES the engine-derived {@link RiskFacts} via an
 * AND-ed list of {@link Condition}s and, on fire, maps to exactly one {@link Outcome}
 * (a {@link Score} | {@link Bucket} | {@link ScoreDelta}) plus a {@code reasonCode} and an optional
 * {@code missingEvidenceCode}. NON-arithmetic: a rule selects derived facts and emits scores/codes; it never
 * computes facts (FR-003). Immutable; defensive copies; canonical (declaration) order preserved.
 *
 * @param id                  stable; merge-by-id key (FR-010)
 * @param axis                one of the four default axes OR a project-declared axis name
 * @param conditions          AND-ed conditions; may be empty (always-evaluated)
 * @param outcome             the single outcome emitted on fire
 * @param reasonCode          CLOSED 153 code (default rules) | {@code project.<id>} (project rules) | null (the
 *                            dataRisk combo rule contributes no code; R4)
 * @param missingEvidenceCode optional CLOSED missingEvidence code (FR-007); may be null
 * @param enabled             the reserved boundary rule ships {@code false} (FR-014)
 */
public record RiskRule(
        String id,
        String axis,
        List<Condition> conditions,
        Outcome outcome,
        String reasonCode,
        List<String> missingEvidenceCodes,
        boolean enabled
) {
    public RiskRule {
        conditions = conditions == null ? List.of() : List.copyOf(conditions);
        missingEvidenceCodes = missingEvidenceCodes == null ? List.of() : List.copyOf(missingEvidenceCodes);
    }

    /**
     * One {@code {fact, op, operand}} triple (FR-004). {@code operand} is an Integer or Boolean literal.
     * {@code edgeType} is the parameter of the {@code edgeCount("<edgeType>")} fact (null for every other
     * fact); it is validated against {@code EdgeTypeRegistry.isKnownType} at load (FR-005).
     */
    public record Condition(String fact, String edgeType, Op op, Object operand) {
    }

    /** The five comparison operators (FR-004). */
    public enum Op {
        GT(">"), GE(">="), EQ("=="), LT("<"), LE("<=");

        private final String token;

        Op(String token) {
            this.token = token;
        }

        public String token() {
            return token;
        }

        /** Parse a YAML op token; null if not one of the five. */
        public static Op fromToken(String token) {
            if (token == null) {
                return null;
            }
            for (Op op : values()) {
                if (op.token.equals(token)) {
                    return op;
                }
            }
            return null;
        }
    }

    /** The single outcome a rule emits on fire: exactly one of {@link Score}/{@link Bucket}/{@link ScoreDelta}. */
    public sealed interface Outcome permits Score, Bucket, ScoreDelta {
    }

    /** Absolute 0..100 score, max-composed within the axis. */
    public record Score(int value) implements Outcome {
    }

    /** Ordered step curve on ONE fact; the highest matching {@code ge} threshold wins (the 153 cascade). */
    public record Bucket(String fact, List<Step> steps) implements Outcome {
        public Bucket {
            steps = steps == null ? List.of() : List.copyOf(steps);
        }
    }

    /** An additive modifier, summed onto the axis max then capped at 100. */
    public record ScoreDelta(int delta) implements Outcome {
    }

    /** One bucket step: {@code fact >= thresholdInclusive} contributes {@code score} (highest match wins). */
    public record Step(int thresholdInclusive, int score) {
    }
}
