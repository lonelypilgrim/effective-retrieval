package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.runtime.context.MetamorphicMeasure.MeasureRecord;
import io.effective.retrieval.core.runtime.context.MetamorphicMeasure.RelationRecord;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 340 (ROADMAP #171) — the rule half of the instrument.
 *
 * <p>A pure function from a {@link MeasureRecord} to an outcome token. It reads <b>only</b> the
 * record it is handed: no clock, no environment, no network, no file, and — the part that matters —
 * no quantity it also computes. Admissibility is decided from the flippability fields the measure
 * published, never recomputed from the fixtures, because a rule that recomputed its own input would
 * be scoring itself ({@code docs/tests/moat_power_rule.py:16-19}).
 *
 * <p><b>What the outcome means.</b> {@code LIVE} is <i>instrument calibration</i> — "this instrument
 * can detect a regression" — and never a verdict on the ranker. A measure with {@code MR-MONO}
 * predicate (a) true and predicate (b) false is still {@code LIVE}: the instrument worked and
 * published a real finding. Wiring (b) into {@code LIVE} would freeze current packing behaviour,
 * which the spec's SC-001 refutation record forbids. Consumers gate on the published per-relation
 * fields; the token only says whether those fields are worth reading.
 */
final class MetamorphicRule {

    private MetamorphicRule() {
    }

    static final String SCHEMA = "er.metamorphic-ranking-rule/1";

    /** All three must be present; SC-001 does not accept a measure that dropped one. */
    private static final java.util.List<String> REQUIRED_ASSEMBLER_RELATIONS =
            java.util.List.of("MR-SEED-PERM", "MR-NOISE", "MR-MONO");

    enum Outcome {
        /** A required leg is {@code absent}, or the schema is wrong. Cannot read it. */
        NOT_EVALUABLE,
        /** A sabotage arm ran and did not move the compared sets. Instrument proven blind. */
        SABOTAGE_GREEN,
        /** A relation ran on a surface that cannot fail. */
        VACUOUS,
        /** Legs present, every relation admissible, every sabotage RED. */
        LIVE
    }

    record RuleRecord(String schema, Outcome outcome, String reason, Map<String, String> perRelation) {
    }

    /**
     * Applies the precedence {@code NOT_EVALUABLE → SABOTAGE_GREEN → VACUOUS → LIVE}. The order is
     * explicit because the conditions overlap and an unstated precedence is a decision nobody made.
     */
    static RuleRecord evaluate(MeasureRecord measure) {
        Map<String, String> perRelation = new LinkedHashMap<>();

        if (measure == null || !MetamorphicMeasure.SCHEMA.equals(measure.schema())
                || measure.relations() == null || measure.relations().isEmpty()) {
            return new RuleRecord(SCHEMA, Outcome.NOT_EVALUABLE, "schema-or-relations-missing", perRelation);
        }

        // 0. NOT_EVALUABLE — a shipped assembler relation is missing entirely. SC-001 requires all
        // three; without this a measure that simply omits MR-MONO would read LIVE, which is the
        // "drop the deliverable and still pass" hole the spec's clarification Q2 closed.
        for (String required : REQUIRED_ASSEMBLER_RELATIONS) {
            boolean present = measure.relations().stream().anyMatch(r -> required.equals(r.id()));
            if (!present) {
                perRelation.put(required, "absent:relation");
                return new RuleRecord(SCHEMA, Outcome.NOT_EVALUABLE,
                        "shipped assembler relation " + required + " is missing", perRelation);
            }
        }

        // 1. NOT_EVALUABLE — any required leg absent.
        String absentReason = null;
        for (RelationRecord relation : measure.relations()) {
            String absentLeg = firstAbsentLeg(relation);
            if (absentLeg != null) {
                perRelation.put(relation.id(), "absent:" + absentLeg);
                if (absentReason == null) {
                    absentReason = relation.id() + " leg " + absentLeg + " is absent";
                }
            }
        }
        if (absentReason != null) {
            return new RuleRecord(SCHEMA, Outcome.NOT_EVALUABLE, absentReason, perRelation);
        }

        // 1b. NOT_EVALUABLE — the record contradicts itself. A RED arm must name a field that
        // genuinely differs between the baseline and the sabotage observation. This validates
        // PUBLISHED INPUT (it does not recompute any fixture quantity, so purity holds) and it is
        // the check that catches a hand-stamped verdict claiming an arm ran when it did not.
        for (RelationRecord relation : measure.relations()) {
            String contradiction = selfContradiction(relation);
            if (contradiction != null) {
                perRelation.put(relation.id(), "contradictory:" + contradiction);
                return new RuleRecord(SCHEMA, Outcome.NOT_EVALUABLE,
                        relation.id() + " claims RED on " + contradiction
                                + " but the published observations are identical", perRelation);
            }
        }

        // 1c. NOT_EVALUABLE — a published conservation check failed. FR-016 calls these exact
        // assertions on every baseline; publishing LIVE beside a cap breach would be a mixed signal
        // to a consumer told to read the fields.
        for (RelationRecord relation : measure.relations()) {
            MetamorphicMeasure.Conservation c = relation.conservation();
            if (c != null && (!c.perKindCapRespected() || !c.headWithinMaxArtifacts()
                    || !c.seedsPrecedeNonSeeds())) {
                perRelation.put(relation.id(), "conservation-violated");
                return new RuleRecord(SCHEMA, Outcome.NOT_EVALUABLE,
                        relation.id() + " published a failed FR-016 conservation check", perRelation);
            }
        }

        // 2. SABOTAGE_GREEN — an arm ran on an ADMISSIBLE relation and did not move anything.
        //
        // Admissibility is consulted first on purpose. On an inadmissible fixture the arm has
        // nothing it could move, so reporting SABOTAGE_GREEN would blame the instrument for a
        // fixture problem — and worse, it would make a legitimate behaviour change (permutation
        // ceasing to move membership) fail the build, freezing the very packing behaviour SC-001's
        // refutation record forbids freezing. Such a relation reads VACUOUS below instead.
        for (RelationRecord relation : measure.relations()) {
            if (relation.byConstruction()) {
                continue;
            }
            if (admissibilityMiss(relation) == null
                    && MetamorphicMeasure.GREEN.equals(relation.sabotage().verdict())) {
                perRelation.put(relation.id(), "sabotage-green");
                return new RuleRecord(SCHEMA, Outcome.SABOTAGE_GREEN,
                        relation.sabotage().name() + " did not move the compared sets", perRelation);
            }
        }

        // 3. VACUOUS — a relation looked at a surface that cannot fail.
        boolean anyAdmissibleAssemblerRelation = false;
        String vacuousReason = null;
        for (RelationRecord relation : measure.relations()) {
            if (relation.byConstruction()) {
                perRelation.put(relation.id(), "vacuous:by-construction-only");
                continue;
            }
            String miss = admissibilityMiss(relation);
            if (miss != null) {
                perRelation.put(relation.id(), "vacuous:" + miss);
                if (vacuousReason == null) {
                    vacuousReason = relation.id() + " failed flippability clause: " + miss;
                }
            } else {
                perRelation.put(relation.id(), "admissible");
                anyAdmissibleAssemblerRelation = true;
            }
        }
        if (vacuousReason != null) {
            return new RuleRecord(SCHEMA, Outcome.VACUOUS, vacuousReason, perRelation);
        }
        if (!anyAdmissibleAssemblerRelation) {
            return new RuleRecord(SCHEMA, Outcome.VACUOUS,
                    "the only GREEN relation is by-construction scorer permute", perRelation);
        }

        // 4. LIVE.
        return new RuleRecord(SCHEMA, Outcome.LIVE,
                "legs present, every relation admissible, every sabotage RED", perRelation);
    }

    /** The first required leg that reads {@code absent}, or {@code null} when all are present. */
    private static String firstAbsentLeg(RelationRecord relation) {
        // A by-construction relation (the scorer tie pair) has no per-kind cap to bind, so an
        // absent capBinding is correct there rather than a missing leg.
        if (!relation.byConstruction() && (relation.capBinding() == null
                || MetamorphicMeasure.ABSENT.equals(relation.capBinding().capValue())
                || MetamorphicMeasure.ABSENT.equals(relation.capBinding().eligibleNewCount())
                || MetamorphicMeasure.ABSENT.equals(relation.capBinding().boundKind()))) {
            return "capBinding";
        }
        if (relation.baseline() == null) {
            return "baseline";
        }
        if (relation.transformed() == null) {
            return "transformed";
        }
        if (relation.sabotage() == null || relation.sabotage().verdict() == null) {
            return "sabotage";
        }
        // A by-construction relation reports no conservation: it has no cap-set, head, or seed
        // floor. Absent is the honest answer there; elsewhere it is a missing leg.
        if (!relation.byConstruction() && relation.conservation() == null) {
            return "conservation";
        }
        Map<String, Object> flippable = relation.flippable();
        if (flippable == null) {
            return "flippable";
        }
        for (String key : MetamorphicMeasure.requiredFlippabilityKeys(relation.id())) {
            Object value = flippable.get(key);
            if (value == null || MetamorphicMeasure.ABSENT.equals(value)) {
                return "flippable." + key;
            }
        }
        return null;
    }

    /**
     * A RED arm whose named field did not actually move. The comparison is against
     * {@code transformed} — the unsabotaged transform — because a sabotage's effect is to change
     * <i>what the transform produces</i>. For {@code canonicalSeedOrder} in particular the sabotage
     * makes the permuted arm collapse back onto the baseline, so comparing the arm to the baseline
     * would read "nothing moved" precisely when the sabotage worked.
     *
     * <p>Returns the field name, or {@code null} when the record is self-consistent.
     */
    private static String selfContradiction(RelationRecord relation) {
        if (!MetamorphicMeasure.RED.equals(relation.sabotage().verdict())) {
            return null;
        }
        MetamorphicMeasure.ArmObservation sabotaged = relation.sabotage().observation();
        if (sabotaged == null) {
            return "sabotage.observation";
        }
        Object field = relation.sabotage().movedField();
        boolean moved = switch (String.valueOf(field)) {
            case "capSetIds" -> !relation.transformed().capSetIds().equals(sabotaged.capSetIds());
            case "headIds" -> !relation.transformed().headIds().equals(sabotaged.headIds());
            // The scorer arm compares two orderings held in the sabotage observation itself.
            case "rankedIds" -> !sabotaged.capSetIds().equals(sabotaged.headIds());
            default -> true;
        };
        return moved ? null : String.valueOf(field);
    }

    /**
     * Clause (i) then clause (ii) of the flippability rule, read from published fields only.
     * Returns the failing clause, or {@code null} when the relation is admissible.
     */
    private static String admissibilityMiss(RelationRecord relation) {
        if (!relation.capBinding().binds()) {
            return "cap-not-binding";
        }
        Map<String, Object> f = relation.flippable();
        return switch (relation.id()) {
            case "MR-SEED-PERM" -> {
                boolean enoughSeeds = f.get("contendingSeedCount") instanceof Integer c && c >= 2;
                boolean distinct = Boolean.TRUE.equals(f.get("neighbourSetsDistinct"));
                // Measured, not assumed: if permuting no longer moves membership there is nothing
                // for canonicalSeedOrder to collapse, and the relation is vacuous by observation.
                boolean permuteMoves = Boolean.TRUE.equals(f.get("baselineDiffersFromPermuted"));
                yield (enoughSeeds && distinct && permuteMoves) ? null : "not-flippable";
            }
            // The arm admits the id, so an already-admitted id is a baseline its sabotage cannot move.
            case "MR-NOISE" -> Boolean.TRUE.equals(f.get("injectedIdRejectedAtBaseline"))
                    ? null : "not-flippable";
            // delayExactMatch flips (a) true -> false, so (a) must start true.
            case "MR-MONO" -> Boolean.TRUE.equals(f.get("predicateAAtBaseline")) ? null : "not-flippable";
            default -> null;
        };
    }
}
