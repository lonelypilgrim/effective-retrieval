package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.MetamorphicMeasure.ArmObservation;
import io.effective.retrieval.core.runtime.context.MetamorphicMeasure.CapBinding;
import io.effective.retrieval.core.runtime.context.MetamorphicMeasure.Conservation;
import io.effective.retrieval.core.runtime.context.MetamorphicMeasure.MeasureRecord;
import io.effective.retrieval.core.runtime.context.MetamorphicMeasure.RelationRecord;
import io.effective.retrieval.core.runtime.context.MetamorphicMeasure.SabotageRecord;
import io.effective.retrieval.core.runtime.context.MetamorphicRule.Outcome;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 340 (ROADMAP #171) — the rule, over synthetic records only. No fixtures, no assembler.
 *
 * <p>Every token is asserted exactly, every clause-(ii) miss has its own case (a single generic
 * {@code VACUOUS} record would not satisfy SC-002), every required leg has its own {@code absent}
 * case, and every overlapping precedence pair is pinned.
 */
class MetamorphicRankingRuleTest {

    private static final List<String> IDS = List.of("x", "y");

    private static ArmObservation arm() {
        return new ArmObservation(IDS, IDS, List.of(), List.of());
    }

    private static Conservation ok() {
        return new Conservation(true, true, true);
    }

    /** A RED arm must publish an observation that genuinely differs from the baseline. */
    private static SabotageRecord red(String name) {
        return new SabotageRecord(name, MetamorphicMeasure.RED, "capSetIds",
                new ArmObservation(List.of("moved"), IDS, List.of(), List.of()));
    }

    private static SabotageRecord green(String name) {
        return new SabotageRecord(name, MetamorphicMeasure.GREEN, MetamorphicMeasure.ABSENT, arm());
    }

    /** A binding cap: 16 eligible for 12 slots. */
    private static CapBinding binding() {
        return new CapBinding("java.method", 12, 16);
    }

    private static RelationRecord seedPerm(Map<String, Object> flippable, SabotageRecord sabotage) {
        return new RelationRecord("MR-SEED-PERM", false, "capBinding2Seed", binding(), flippable,
                arm(), arm(), sabotage, ok());
    }

    private static RelationRecord healthySeedPerm() {
        return seedPerm(MetamorphicMeasure.seedPermFlippability(2, 2, true, true), red("canonicalSeedOrder"));
    }

    private static RelationRecord healthyNoise() {
        return new RelationRecord("MR-NOISE", false, "capBinding2Seed", binding(),
                MetamorphicMeasure.noiseFlippability(true), arm(), arm(), red("admitNoiseFirst"), ok());
    }

    private static RelationRecord healthyMono() {
        return new RelationRecord("MR-MONO", false, "capBinding2Seed", binding(),
                MetamorphicMeasure.monoFlippability(true, 5, 14), arm(), arm(),
                red("delayExactMatch"), ok());
    }

    private static RelationRecord byConstruction() {
        return new RelationRecord("MR-SCORER-PERM", true, "scorerTie", CapBinding.absent(),
                MetamorphicMeasure.byConstructionFlippability(), arm(), arm(),
                red("dropIdTiebreak"), ok());
    }

    private static MeasureRecord healthy() {
        return MeasureRecord.of(List.of(healthySeedPerm(), healthyNoise(), healthyMono(), byConstruction()));
    }

    // ── LIVE ───────────────────────────────────────────────────────────────────────────────────

    @Test
    void healthyMeasureIsExactlyLive() {
        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(healthy());

        assertThat(result.outcome()).isEqualTo(Outcome.LIVE);
        assertThat(result.schema()).isEqualTo("er.metamorphic-ranking-rule/1");
        assertThat(result.perRelation()).containsEntry("MR-SEED-PERM", "admissible");
        assertThat(result.perRelation()).containsEntry("MR-SCORER-PERM", "vacuous:by-construction-only");
    }

    @Test
    void monoPredicateBFalseIsStillLive_becauseLiveIsCalibrationNotARankerVerdict() {
        // (a) true, a non-empty baseline exact-match head set, and (b) violated: the instrument
        // worked and published a real finding. Wiring (b) into LIVE would freeze packing behaviour.
        RelationRecord monoWithBViolated = new RelationRecord("MR-MONO", false, "capBinding2Seed",
                binding(), MetamorphicMeasure.monoFlippability(true, 5, 14),
                new ArmObservation(IDS, IDS, List.of(), List.of("java.method:a.wasExact")),
                new ArmObservation(IDS, List.of("y"), List.of("java.method:a.wasExact"),
                        List.of("java.method:a.wasExact")),
                red("delayExactMatch"), ok());

        MeasureRecord measure = MeasureRecord.of(
                List.of(healthySeedPerm(), healthyNoise(), monoWithBViolated, byConstruction()));

        assertThat(MetamorphicRule.evaluate(measure).outcome()).isEqualTo(Outcome.LIVE);
    }

    // ── VACUOUS — clause (i) ───────────────────────────────────────────────────────────────────

    @Test
    void capNotBindingIsExactlyVacuous() {
        RelationRecord underCap = new RelationRecord("MR-SEED-PERM", false, "underCap",
                new CapBinding("java.method", 12, 5), // 5 eligible for 12 slots: no contention
                MetamorphicMeasure.seedPermFlippability(2, 2, true, true), arm(), arm(),
                red("canonicalSeedOrder"), ok());

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(
                MeasureRecord.of(List.of(underCap, healthyNoise(), healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.VACUOUS);
        assertThat(result.perRelation()).containsEntry("MR-SEED-PERM", "vacuous:cap-not-binding");
    }

    // ── VACUOUS — clause (ii), one case per relation ───────────────────────────────────────────

    @Test
    void seedPermWithASingleSeedIsExactlyVacuous() {
        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(List.of(
                seedPerm(MetamorphicMeasure.seedPermFlippability(1, 1, true, true), red("canonicalSeedOrder")),
                healthyNoise(), healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.VACUOUS);
        assertThat(result.perRelation()).containsEntry("MR-SEED-PERM", "vacuous:not-flippable");
    }

    @Test
    void seedPermWithIdenticalNeighbourMultisetsIsExactlyVacuous() {
        // Two contending seeds are NOT enough: identical neighbour sets leave the cap-set
        // set-stable under permutation, so canonicalSeedOrder cannot move anything.
        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(List.of(
                seedPerm(MetamorphicMeasure.seedPermFlippability(2, 2, false, true), red("canonicalSeedOrder")),
                healthyNoise(), healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.VACUOUS);
        assertThat(result.perRelation()).containsEntry("MR-SEED-PERM", "vacuous:not-flippable");
    }

    @Test
    void noiseAlreadyAdmittedAtBaselineIsExactlyVacuous() {
        RelationRecord admitted = new RelationRecord("MR-NOISE", false, "capBinding2Seed", binding(),
                MetamorphicMeasure.noiseFlippability(false), arm(), arm(), red("admitNoiseFirst"), ok());

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(
                List.of(healthySeedPerm(), admitted, healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.VACUOUS);
        assertThat(result.perRelation()).containsEntry("MR-NOISE", "vacuous:not-flippable");
    }

    @Test
    void monoPredicateAAlreadyFalseIsExactlyVacuous() {
        RelationRecord aFalse = new RelationRecord("MR-MONO", false, "capBinding2Seed", binding(),
                MetamorphicMeasure.monoFlippability(false, 5, 14), arm(), arm(),
                red("delayExactMatch"), ok());

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(
                List.of(healthySeedPerm(), healthyNoise(), aFalse, byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.VACUOUS);
        assertThat(result.perRelation()).containsEntry("MR-MONO", "vacuous:not-flippable");
    }

    @Test
    void aMeasureMissingAShippedAssemblerRelationIsExactlyNotEvaluable() {
        // SC-001 requires all three. Dropping MR-MONO must not read LIVE — and it is NOT_EVALUABLE
        // rather than VACUOUS because a measure missing a required relation cannot be read at all.
        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(
                List.of(healthySeedPerm(), healthyNoise(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.NOT_EVALUABLE);
        assertThat(result.perRelation()).containsEntry("MR-MONO", "absent:relation");
    }

    @Test
    void byConstructionScorerPermuteIsNeverTheSoleBasisOfLive() {
        // All three assembler relations present but each inadmissible; only the by-construction
        // scorer arm is healthy. That must read VACUOUS, never LIVE.
        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(List.of(
                seedPerm(MetamorphicMeasure.seedPermFlippability(1, 1, false, false),
                        red("canonicalSeedOrder")),
                new RelationRecord("MR-NOISE", false, "f", binding(),
                        MetamorphicMeasure.noiseFlippability(false), arm(), arm(),
                        red("admitNoiseFirst"), ok()),
                new RelationRecord("MR-MONO", false, "f", binding(),
                        MetamorphicMeasure.monoFlippability(false, 5, 14), arm(), arm(),
                        red("delayExactMatch"), ok()),
                byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.VACUOUS);
        assertThat(result.perRelation()).containsEntry("MR-SCORER-PERM", "vacuous:by-construction-only");
    }

    // ── SABOTAGE_GREEN ─────────────────────────────────────────────────────────────────────────

    @Test
    void aSabotageThatDidNotMoveAnythingIsExactlySabotageGreen() {
        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(List.of(
                seedPerm(MetamorphicMeasure.seedPermFlippability(2, 2, true, true), green("canonicalSeedOrder")),
                healthyNoise(), healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.SABOTAGE_GREEN);
        assertThat(result.perRelation()).containsEntry("MR-SEED-PERM", "sabotage-green");
    }

    // ── NOT_EVALUABLE — one case per required leg ──────────────────────────────────────────────

    @Test
    void anAbsentCapBindingLegIsExactlyNotEvaluable() {
        RelationRecord noCap = new RelationRecord("MR-SEED-PERM", false, "f", CapBinding.absent(),
                MetamorphicMeasure.seedPermFlippability(2, 2, true, true), arm(), arm(),
                red("canonicalSeedOrder"), ok());

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(
                MeasureRecord.of(List.of(noCap, healthyNoise(), healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.NOT_EVALUABLE);
        assertThat(result.perRelation()).containsEntry("MR-SEED-PERM", "absent:capBinding");
    }

    @Test
    void anAbsentFlippabilityFieldIsExactlyNotEvaluable() {
        Map<String, Object> partial = new LinkedHashMap<>();
        partial.put("seedCount", 2);
        partial.put("contendingSeedCount", 2);
        // Exactly ONE leg absent, so the reported leg is unambiguous. (Leaving a second key out
        // made this test depend on Set.of's per-JVM iteration order — it passed single-threaded and
        // failed in the reactor.)
        partial.put("neighbourSetsDistinct", MetamorphicMeasure.ABSENT); // the leg that is missing
        partial.put("baselineDiffersFromPermuted", true);

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(List.of(
                seedPerm(partial, red("canonicalSeedOrder")), healthyNoise(), healthyMono(),
                byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.NOT_EVALUABLE);
        assertThat(result.perRelation())
                .containsEntry("MR-SEED-PERM", "absent:flippable.neighbourSetsDistinct");
    }

    @Test
    void anAbsentConservationLegIsExactlyNotEvaluable() {
        RelationRecord noConservation = new RelationRecord("MR-NOISE", false, "f", binding(),
                MetamorphicMeasure.noiseFlippability(true), arm(), arm(), red("admitNoiseFirst"), null);

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(
                List.of(healthySeedPerm(), noConservation, healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.NOT_EVALUABLE);
        assertThat(result.perRelation()).containsEntry("MR-NOISE", "absent:conservation");
    }

    @Test
    void aWrongSchemaIsExactlyNotEvaluable() {
        MeasureRecord wrong = new MeasureRecord("er.something-else/1", List.of(healthySeedPerm()));

        assertThat(MetamorphicRule.evaluate(wrong).outcome()).isEqualTo(Outcome.NOT_EVALUABLE);
    }

    // ── precedence, one case per overlapping pair ──────────────────────────────────────────────

    @Test
    void sabotageGreenOutranksVacuous() {
        // An ADMISSIBLE relation whose arm went green, alongside a separate inadmissible relation.
        // Collapsing this into VACUOUS would hide the SC-004 failure behind a fixture complaint.
        RelationRecord admissibleButGreen = seedPerm(
                MetamorphicMeasure.seedPermFlippability(2, 2, true, true), green("canonicalSeedOrder"));
        RelationRecord inadmissibleNoise = new RelationRecord("MR-NOISE", false, "f", binding(),
                MetamorphicMeasure.noiseFlippability(false), arm(), arm(), red("admitNoiseFirst"), ok());

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(
                List.of(admissibleButGreen, inadmissibleNoise, healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.SABOTAGE_GREEN);
    }

    @Test
    void aFailedConservationCheckIsExactlyNotEvaluable() {
        RelationRecord capBreached = new RelationRecord("MR-NOISE", false, "f", binding(),
                MetamorphicMeasure.noiseFlippability(true), arm(), arm(), red("admitNoiseFirst"),
                new Conservation(false, true, true));

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(
                List.of(healthySeedPerm(), capBreached, healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.NOT_EVALUABLE);
        assertThat(result.perRelation()).containsEntry("MR-NOISE", "conservation-violated");
    }

    @Test
    void failedConservationOutranksAnAdmissibleGreenArm() {
        // Precedence: NOT_EVALUABLE beats SABOTAGE_GREEN. Both checks were originally placed AFTER
        // the sabotage loop, so this combination returned SABOTAGE_GREEN and quietly contradicted
        // the declared total order.
        RelationRecord admissibleButGreen = seedPerm(
                MetamorphicMeasure.seedPermFlippability(2, 2, true, true), green("canonicalSeedOrder"));
        RelationRecord capBreached = new RelationRecord("MR-NOISE", false, "f", binding(),
                MetamorphicMeasure.noiseFlippability(true), arm(), arm(), red("admitNoiseFirst"),
                new Conservation(true, false, true));

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(
                List.of(admissibleButGreen, capBreached, healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.NOT_EVALUABLE);
    }

    @Test
    void aRedArmWhoseNamedFieldDidNotMoveIsExactlyNotEvaluable() {
        // A hand-stamped RED verdict: the arm's observation is identical to `transformed`.
        RelationRecord contradictory = new RelationRecord("MR-NOISE", false, "f", binding(),
                MetamorphicMeasure.noiseFlippability(true), arm(), arm(),
                new SabotageRecord("admitNoiseFirst", MetamorphicMeasure.RED, "capSetIds", arm()), ok());

        MetamorphicRule.RuleRecord result = MetamorphicRule.evaluate(MeasureRecord.of(
                List.of(healthySeedPerm(), contradictory, healthyMono(), byConstruction())));

        assertThat(result.outcome()).isEqualTo(Outcome.NOT_EVALUABLE);
        assertThat(result.perRelation()).containsEntry("MR-NOISE", "contradictory:capSetIds");
    }

    @Test
    void notEvaluableOutranksSabotageGreen() {
        RelationRecord absentLegAndGreenArm = new RelationRecord("MR-SEED-PERM", false, "f",
                CapBinding.absent(), MetamorphicMeasure.seedPermFlippability(2, 2, true, true),
                arm(), arm(), green("canonicalSeedOrder"), ok());

        assertThat(MetamorphicRule.evaluate(MeasureRecord.of(List.of(absentLegAndGreenArm,
                healthyNoise(), healthyMono(), byConstruction()))).outcome())
                .isEqualTo(Outcome.NOT_EVALUABLE);
    }

    @Test
    void notEvaluableOutranksVacuous() {
        RelationRecord absentLegAndInadmissible = new RelationRecord("MR-SEED-PERM", false, "f",
                CapBinding.absent(), MetamorphicMeasure.seedPermFlippability(1, 1, false, false),
                arm(), arm(), red("canonicalSeedOrder"), ok());

        assertThat(MetamorphicRule.evaluate(MeasureRecord.of(List.of(absentLegAndInadmissible,
                healthyNoise(), healthyMono(), byConstruction()))).outcome())
                .isEqualTo(Outcome.NOT_EVALUABLE);
    }
}
