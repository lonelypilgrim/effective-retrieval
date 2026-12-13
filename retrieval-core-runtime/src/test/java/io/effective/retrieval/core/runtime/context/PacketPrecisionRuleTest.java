package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 341 (ROADMAP #168) — rule unit tests. Pure inputs, no filesystem, no corpus. */
class PacketPrecisionRuleTest {

    // ── the ratchet ─────────────────────────────────────────────────────────────────────────────

    @Test
    void deriveFloorIsFloorToTwoDecimalPlaces() {
        // Worked examples, pinned. floor() and not round(): a ratchet must never sit ABOVE the
        // measurement it was derived from, or it fails on the tree that produced it.
        assertThat(PacketPrecisionRule.deriveFloor(0.3771)).isEqualTo(0.37);
        assertThat(PacketPrecisionRule.deriveFloor(0.37)).isEqualTo(0.37);
        assertThat(PacketPrecisionRule.deriveFloor(0.3699)).isEqualTo(0.36);
        assertThat(PacketPrecisionRule.deriveFloor(0.0082)).isEqualTo(0.0);
        assertThat(PacketPrecisionRule.deriveFloor(1.0)).isEqualTo(1.0);
    }

    @Test
    void aFloorIsLegalOnlyWhenItIntersectsAndIsExpressible() {
        // Healthy: intersections exist and the mean floors above zero.
        assertThat(PacketPrecisionRule.floorIsLegal(aggregate(61, 12, 0.3771))).isTrue();

        // All-miss: eligible queries EXIST, every precision is 0. Keying the gate on eligible-set
        // SIZE would pin floor(0.0) = 0.00 and pass macroMean >= 0.00 trivially, forever.
        assertThat(PacketPrecisionRule.floorIsLegal(aggregate(61, 0, 0.0))).isFalse();

        // Sub-0.01 band: intersections exist but no binding floor is expressible at 2dp.
        assertThat(PacketPrecisionRule.floorIsLegal(aggregate(61, 1, 0.0082))).isFalse();

        // Empty eligible set: no mean at all.
        assertThat(PacketPrecisionRule.floorIsLegal(aggregate(0, 0, null))).isFalse();
    }

    // ── the three vacuity arms; one fixture cannot bind all three ───────────────────────────────

    @Test
    void vacuityArmA_emptyEligibleSet() {
        assertThat(PacketPrecisionRule.vacuityReason(aggregate(0, 0, null)))
                .isEqualTo(PacketPrecisionRule.REASON_NO_ELIGIBLE_INTERSECTION);
        // Padding this arm with eligible rows would never execute the empty branch it exists to bind.
        assertThat(PacketPrecisionFixtures.rosterOf(0))
                .hasSize(PacketPrecisionRule.ROSTER_SIZE)
                .noneMatch(PacketPrecisionMeasure.QueryRecord::eligible);
    }

    @Test
    void vacuityArmB_allMissWithANonEmptyEligibleSet() {
        assertThat(PacketPrecisionRule.vacuityReason(aggregate(61, 0, 0.0)))
                .isEqualTo(PacketPrecisionRule.REASON_NO_ELIGIBLE_INTERSECTION);
    }

    @Test
    void vacuityArmC_floorNotExpressible() {
        assertThat(PacketPrecisionRule.vacuityReason(aggregate(61, 1, 0.0082)))
                .isEqualTo(PacketPrecisionRule.REASON_FLOOR_NOT_EXPRESSIBLE);
    }

    @Test
    void aLegalMeasurementHasNoVacuityReason() {
        assertThat(PacketPrecisionRule.vacuityReason(aggregate(61, 12, 0.3771))).isNull();
    }

    // ── the two derived gated keys need oracles, not schema slots ───────────────────────────────

    @Test
    void countBelowFloorAndPerQueryMinimumAreComputedNotAssumed() {
        // 61 eligible: one at 0.50, one at 0.10, the rest at 0.00 (rosterOf pads with 0.0).
        List<PacketPrecisionMeasure.QueryRecord> records =
                PacketPrecisionFixtures.rosterOf(61, 0.50, 0.10);

        // On a ratchet tree macroMean >= floorValue holds whether or not these two are hardcoded to
        // 1.0 and 0, so schema-requiring them is not an oracle. A known minimum and a known
        // below-floor count is.
        assertThat(PacketPrecisionRule.countBelowFloor(records, 0.20)).isEqualTo(60);
        assertThat(PacketPrecisionMeasure.aggregate(records).perQueryMinimum()).isEqualTo(0.0);
        assertThat(PacketPrecisionRule.countBelowFloor(records, 0.0)).isZero();
    }

    // ── FR-011 partition: more than the count identity ──────────────────────────────────────────

    @Test
    void partitionHoldsOnAWellFormedRoster() {
        assertThat(PacketPrecisionRule.partitionViolations(PacketPrecisionFixtures.rosterOf(61, 0.5)))
                .isEmpty();
    }

    @Test
    void partitionCatchesAShortArrayEvenWhenTheCountsWouldSum() {
        List<PacketPrecisionMeasure.QueryRecord> short65 =
                new ArrayList<>(PacketPrecisionFixtures.rosterOf(61, 0.5));
        short65.remove(0);

        // additionalProperties:false on the item schema cannot see a missing row; only a row-count
        // assertion can.
        assertThat(PacketPrecisionRule.partitionViolations(short65))
                .anyMatch(v -> v.contains("expected 66 query rows, found 65"));
    }

    @Test
    void partitionCatchesADuplicateQueryId() {
        List<PacketPrecisionMeasure.QueryRecord> dup =
                new ArrayList<>(PacketPrecisionFixtures.rosterOf(61, 0.5));
        dup.set(1, dup.get(0));
        assertThat(PacketPrecisionRule.partitionViolations(dup)).anyMatch(v -> v.contains("duplicate"));
    }

    @Test
    void partitionCatchesAnExclusionReasonThatDoesNotMatchEligibility() {
        List<PacketPrecisionMeasure.QueryRecord> bad =
                new ArrayList<>(PacketPrecisionFixtures.rosterOf(61, 0.5));
        PacketPrecisionMeasure.QueryRecord first = bad.get(0);
        bad.set(0, new PacketPrecisionMeasure.QueryRecord(first.queryId(), true,
                PacketPrecisionMeasure.EXCLUSION_NOT_APPLICABLE, first.nonSeedDenominator(),
                first.matchedCount(), first.precision(), first.linkTypeCounts(),
                first.minHopLowerBound(), first.hopByLinkType()));

        assertThat(PacketPrecisionRule.partitionViolations(bad))
                .anyMatch(v -> v.contains("must be present iff"));
    }

    // ── the gate, and the floor's own legitimacy, kept as separate checks ───────────────────────

    @Test
    void meetsFloorIsTheOnlyComparisonThatCanGoRedOnARegression() {
        assertThat(PacketPrecisionRule.meetsFloor(0.3771, 0.37)).isTrue();
        assertThat(PacketPrecisionRule.meetsFloor(0.37, 0.37)).isTrue();
        assertThat(PacketPrecisionRule.meetsFloor(0.3699, 0.37)).isFalse();
    }

    @Test
    void aFloorMustBeExactlyTheRatchetOfItsRecordedSource() {
        assertThat(PacketPrecisionRule.floorMatchesSource(0.37, 0.3771)).isTrue();

        // A hand-picked constant, and an understated source that would yield a weaker floor, are both
        // rejected. Checking identity against the LIVE mean instead would be tautological.
        assertThat(PacketPrecisionRule.floorMatchesSource(0.30, 0.3771)).isFalse();
        assertThat(PacketPrecisionRule.floorMatchesSource(0.37, 0.3000)).isFalse();
    }

    private static PacketPrecisionMeasure.Aggregate aggregate(
            int eligible, int eligibleIntersecting, Double macroMean) {
        return new PacketPrecisionMeasure.Aggregate(PacketPrecisionRule.ROSTER_SIZE, eligible,
                eligibleIntersecting, eligibleIntersecting,
                PacketPrecisionRule.ROSTER_SIZE - eligible, 0, macroMean, macroMean, macroMean,
                java.util.Map.of());
    }
}
