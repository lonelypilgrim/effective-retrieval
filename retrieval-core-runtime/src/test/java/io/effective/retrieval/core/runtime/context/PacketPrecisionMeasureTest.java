package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 341 (ROADMAP #168) — measure unit tests. Fixtures only; no MCP, no corpus, no live index.
 *
 * <p>Every expected ground-truth set here is a <b>literal</b>. Computing it with a helper shared with
 * {@link PacketPrecisionMeasure} would make the assertion agree with itself whether or not the scorer
 * is right, which is the false green this feature exists to remove.
 */
class PacketPrecisionMeasureTest {

    // ── FR-014 / SC-010: focus scoping, falsified against a divergent fixture ───────────────────

    @Test
    void groundTruthIsFocusScopedAndNotTheNaiveUnion() {
        ObjectNode label = PacketPrecisionFixtures.divergentLabel();

        // The live roster cannot falsify this: focus-scoped and naive-union coincide there (736 ids
        // over 66 queries), so a wrongly-unioning scorer stays green on every real cell.
        assertThat(PacketPrecisionMeasure.groundTruth(label, List.of("covers"), "moat"))
                .containsExactlyElementsOf(PacketPrecisionFixtures.divergentFocusScopedGt())
                .doesNotContainAnyElementsOf(
                        List.of("java.method:a.OffFocus#m()"));

        assertThat(PacketPrecisionFixtures.divergentNaiveUnionGt())
                .as("the fixture must actually diverge, or this test proves nothing")
                .hasSize(2);
    }

    @Test
    void controlQueriesScoreExpectedSymbolAndIgnoreRelationshipGroups() {
        ObjectNode label = PacketPrecisionFixtures.controlLabel();

        // relationshipFocus is deliberately non-empty and names a group the control arm must ignore.
        assertThat(PacketPrecisionMeasure.groundTruth(label, List.of("covers"), "control"))
                .containsExactlyElementsOf(PacketPrecisionFixtures.controlGt());

        // A focus-only scorer would return the decoy and mis-score all 11 control queries, which do
        // enter the gated macro mean.
        assertThat(PacketPrecisionMeasure.groundTruth(label, List.of("covers"), "moat"))
                .containsExactly("java.method:a.DecoyNotScored#m()");
    }

    // ── the seed predicate ──────────────────────────────────────────────────────────────────────

    @Test
    void seedRowsAreTheAssemblerStampNotTheRosterSeedField() {
        ObjectNode packet = PacketPrecisionFixtures.packetWithoutRosterSeed();
        ObjectNode label = PacketPrecisionFixtures.label(
                PacketPrecisionFixtures.absentRosterSeed(), "covers", "java.method:a.Hit#m()");

        PacketPrecisionMeasure.QueryRecord r = PacketPrecisionMeasure.score(packet, label,
                PacketPrecisionFixtures.manifestQuery("q1", "moat", true, "covers"));

        // Three rows, one stamped seed -> denominator 2. Keying off the roster seed would find it
        // absent, count 3 non-seed rows, and understate precision.
        assertThat(r.nonSeedDenominator()).isEqualTo(2);
        assertThat(r.matchedCount()).isEqualTo(1);
        assertThat(r.precision()).isEqualTo(0.5);
    }

    @Test
    void promptTokenOverlayIsNeverAProvenanceColumn() {
        ObjectNode packet = PacketPrecisionFixtures.packet(
                PacketPrecisionFixtures.row(1, "java.class:a.Seed", PacketPrecisionFixtures.seedStamp()),
                PacketPrecisionFixtures.row(2, "java.method:a.X#m()",
                        PacketPrecisionFixtures.tokens("patient"),
                        PacketPrecisionFixtures.reason("calls", "a.Seed")),
                PacketPrecisionFixtures.row(3, "java.method:a.Y#m()",
                        PacketPrecisionFixtures.reason("calls", "a.Seed"),
                        PacketPrecisionFixtures.reason("declares", "a.Seed")));

        PacketPrecisionMeasure.QueryRecord r = PacketPrecisionMeasure.score(packet,
                PacketPrecisionFixtures.label("java.class:a.Seed", "covers"),
                PacketPrecisionFixtures.manifestQuery("q1", "moat", true, "covers"));

        // "Matches prompt tokens" is an annotation on an already-typed row. Counting it as a column
        // would resurrect the "lexical extra" class FR-001 refuted.
        assertThat(r.linkTypeCounts()).containsOnlyKeys("calls", "declares");
        // One increment per DISTINCT type on a row: calls appears on both rows, declares on one.
        assertThat(r.linkTypeCounts()).containsEntry("calls", 2).containsEntry("declares", 1);
    }

    // ── undefined precision, and the two exclusion reasons ──────────────────────────────────────

    @Test
    void seedOnlyPacketHasUndefinedPrecisionNotZeroAndNotOne() {
        PacketPrecisionMeasure.QueryRecord r = PacketPrecisionMeasure.score(
                PacketPrecisionFixtures.seedOnlyPacket(),
                PacketPrecisionFixtures.label("java.class:a.Seed", "covers", "java.method:a.Z#m()"),
                PacketPrecisionFixtures.manifestQuery("q1", "moat", true, "covers"));

        assertThat(r.precision()).as("0.0 is a false red, 1.0 a false green").isNull();
        assertThat(r.eligible()).isFalse();
        assertThat(r.exclusionReason())
                .isEqualTo(PacketPrecisionMeasure.EXCLUSION_UNDEFINED_DENOMINATOR);
    }

    @Test
    void exclusionReasonsArePriorityOrderedSoTheyCannotDoubleCount() {
        // This query satisfies BOTH exclusions: precisionApplicable false AND an empty denominator.
        PacketPrecisionMeasure.QueryRecord r = PacketPrecisionMeasure.score(
                PacketPrecisionFixtures.seedOnlyPacket(),
                PacketPrecisionFixtures.label("java.class:a.Seed", "covers"),
                PacketPrecisionFixtures.manifestQuery("q1", "moat", false, "covers"));

        assertThat(r.exclusionReason())
                .as("precision_not_applicable is assigned FIRST; without the order the by-reason "
                        + "counts double-count and entered + excluded stops partitioning the roster")
                .isEqualTo(PacketPrecisionMeasure.EXCLUSION_NOT_APPLICABLE);
    }

    @Test
    void ineligibleQueriesWithRealHitsAreExcludedFromTheAggregates() {
        // The priority-order test above uses a seed-only packet, so it cannot show that a
        // precisionApplicable:false query with genuine hits stays out of the mean. This is the live
        // 5-of-66 path: if those hits leaked in, the headline would be inflated by queries the roster
        // says are not precision-scorable.
        ObjectNode packet = PacketPrecisionFixtures.packet(
                PacketPrecisionFixtures.row(1, "java.class:a.Seed", PacketPrecisionFixtures.seedStamp()),
                PacketPrecisionFixtures.row(2, "java.method:a.Hit#m()",
                        PacketPrecisionFixtures.reason("calls", "a.Seed")),
                PacketPrecisionFixtures.row(3, "java.method:a.Hit2#m()",
                        PacketPrecisionFixtures.reason("calls", "a.Seed")));
        ObjectNode label = PacketPrecisionFixtures.label("java.class:a.Seed", "covers",
                "java.method:a.Hit#m()", "java.method:a.Hit2#m()");

        PacketPrecisionMeasure.QueryRecord ineligible = PacketPrecisionMeasure.score(packet, label,
                PacketPrecisionFixtures.manifestQuery("q-na", "moat", false, "covers"));

        // It really does have hits — a perfect 2/2 — and is still excluded.
        assertThat(ineligible.nonSeedDenominator()).isEqualTo(2);
        assertThat(ineligible.matchedCount()).isEqualTo(2);
        assertThat(ineligible.eligible()).isFalse();
        assertThat(ineligible.intersects()).isTrue();

        PacketPrecisionMeasure.QueryRecord eligible = PacketPrecisionMeasure.score(
                PacketPrecisionFixtures.sabotagePacket(), PacketPrecisionFixtures.sabotageLabel(),
                PacketPrecisionFixtures.manifestQuery("q-elig", "moat", true, "covers"));

        PacketPrecisionMeasure.Aggregate a =
                PacketPrecisionMeasure.aggregate(List.of(ineligible, eligible));
        assertThat(a.macroMean()).as("a 1.0 leaking in would show here").isEqualTo(0.0);
        assertThat(a.microPrecision()).isEqualTo(0.0);
        assertThat(a.eligibleIntersectingCount()).isZero();
        assertThat(a.allQueryIntersectingCount()).isEqualTo(1);
    }

    // ── SC-002: the sabotage arm, RED inside a passing test ─────────────────────────────────────

    @Test
    void sabotagedPacketScoresZeroPrecision() {
        PacketPrecisionMeasure.QueryRecord r = PacketPrecisionMeasure.score(
                PacketPrecisionFixtures.sabotagePacket(),
                PacketPrecisionFixtures.sabotageLabel(),
                PacketPrecisionFixtures.manifestQuery("q-sabotage", "moat", true, "covers"));

        // The instrument's verdict is RED; this test PASSES, so verify stays green while the failing
        // arm is genuinely exercised. A sabotage nothing calls is an arm that never runs.
        assertThat(r.nonSeedDenominator()).isEqualTo(2);
        assertThat(r.matchedCount()).isZero();
        assertThat(r.precision()).isEqualTo(0.0);
        assertThat(r.eligible()).isTrue();
        assertThat(r.intersects()).isFalse();
    }

    // ── SC-011: minHopLowerBound is a STRICT lower bound where an intermediate was dropped ──────

    @Test
    void aDroppedIntermediateLeavesItsDescendantUnreachableInThePacketLocalWalk() {
        java.util.List<com.fasterxml.jackson.databind.JsonNode> rows =
                rowsOf(PacketPrecisionFixtures.droppedIntermediatePacket());
        java.util.Map<String, Integer> depths = PacketPrecisionMeasure.depthByRow(rows);

        // THE point of the fixture, asserted on the affected row itself. An earlier version asserted
        // only `minHopLowerBound < trueHop`, which passed on the unrelated a.Direct row and stayed
        // green even if a.Leaf were deleted — a vacuous arm in the very test guarding the bound.
        assertThat(depths)
                .as("a.Leaf names the dropped a.Mid as predecessor, so the packet-local walk cannot "
                        + "reach it at all — the depth is absent, not merely low")
                .doesNotContainKey("java.method:a.Leaf#m()")
                .containsEntry("java.class:a.Seed", 0)
                .containsEntry("java.method:a.Direct#m()", 1);

        // And it is published as "unknown" rather than silently as 0, which a reader would take for
        // a seed. This is why the field is minHopLowerBound and never a hop distance.
        PacketPrecisionMeasure.QueryRecord r = PacketPrecisionMeasure.score(
                PacketPrecisionFixtures.droppedIntermediatePacket(),
                PacketPrecisionFixtures.label("java.class:a.Seed", "covers"),
                PacketPrecisionFixtures.manifestQuery("q1", "moat", true, "covers"));
        assertThat(r.hopByLinkType()).containsKey("unknown");
        assertThat(r.hopByLinkType().get("unknown")).containsEntry("calls", 1);
        assertThat(r.minHopLowerBound())
                .as("the reported bound comes from the reachable rows only, and is strictly below "
                        + "a.Leaf's true hop of %d", PacketPrecisionFixtures.droppedIntermediateTrueHop())
                .isEqualTo(1)
                .isLessThan(PacketPrecisionFixtures.droppedIntermediateTrueHop());
    }

    @Test
    void minHopLowerBoundIsNullWithoutASeedToWalkFrom() {
        ObjectNode noSeed = PacketPrecisionFixtures.packet(
                PacketPrecisionFixtures.row(1, "java.method:a.X#m()",
                        PacketPrecisionFixtures.reason("calls", "a.Gone")));
        assertThat(PacketPrecisionMeasure.minHopLowerBound(rowsOf(noSeed))).isNull();
    }

    // ── aggregates ──────────────────────────────────────────────────────────────────────────────

    @Test
    void aggregateSeparatesMacroFromMicroAndCountsIntersectionsOverTheEligibleSet() {
        List<PacketPrecisionMeasure.QueryRecord> records = List.of(
                new PacketPrecisionMeasure.QueryRecord("a", true, null, 1, 1, 1.0,
                        java.util.Map.of("calls", 1), 1, java.util.Map.of()),
                new PacketPrecisionMeasure.QueryRecord("b", true, null, 9, 0, 0.0,
                        java.util.Map.of("calls", 9), 2, java.util.Map.of()),
                new PacketPrecisionMeasure.QueryRecord("c", false,
                        PacketPrecisionMeasure.EXCLUSION_NOT_APPLICABLE, 4, 4, null,
                        java.util.Map.of("calls", 4), 1, java.util.Map.of()));

        PacketPrecisionMeasure.Aggregate a = PacketPrecisionMeasure.aggregate(records);

        // Macro and micro diverge whenever denominators are uneven, which is why both are published.
        assertThat(a.macroMean()).isEqualTo(0.5);
        assertThat(a.microPrecision()).isEqualTo(0.1);
        assertThat(a.perQueryMinimum()).isEqualTo(0.0);
        assertThat(a.eligibleQueryCount()).isEqualTo(2);
        // "c" intersects but is ineligible: it counts for all-66 and NOT for the kill gate.
        assertThat(a.eligibleIntersectingCount()).isEqualTo(1);
        assertThat(a.allQueryIntersectingCount()).isEqualTo(2);
        assertThat(a.countPrecisionNotApplicable()).isEqualTo(1);
    }

    @Test
    void hopByLinkTypeIsPerRowAndNotAttributedToThePacketMaximum() {
        // ONE packet with two depths: calls at hop 1, declares at hop 2. Attributing a query's whole
        // linkTypeCounts to its maximum depth would file the hop-1 `calls` row under "2" and lose the
        // joint distribution FR-007 asks for. A two-QUERY fixture cannot detect that, which is how
        // the earlier version of this test hid the defect.
        ObjectNode packet = PacketPrecisionFixtures.packet(
                PacketPrecisionFixtures.row(1, "java.class:a.Seed", PacketPrecisionFixtures.seedStamp()),
                PacketPrecisionFixtures.row(2, "java.method:a.Mid#m()",
                        PacketPrecisionFixtures.reason("calls", "a.Seed")),
                PacketPrecisionFixtures.row(3, "java.method:a.Leaf#m()",
                        PacketPrecisionFixtures.reason("declares", "a.Mid#m()")));

        PacketPrecisionMeasure.QueryRecord r = PacketPrecisionMeasure.score(packet,
                PacketPrecisionFixtures.label("java.class:a.Seed", "covers"),
                PacketPrecisionFixtures.manifestQuery("q1", "moat", true, "covers"));

        assertThat(r.minHopLowerBound()).isEqualTo(2);
        assertThat(r.hopByLinkType())
                .containsEntry("1", java.util.Map.of("calls", 1))
                .containsEntry("2", java.util.Map.of("declares", 1));
        // and the roster roll-up preserves it
        assertThat(PacketPrecisionMeasure.hopByLinkType(List.of(r)))
                .containsEntry("1", java.util.Map.of("calls", 1))
                .containsEntry("2", java.util.Map.of("declares", 1));
    }

    private static List<com.fasterxml.jackson.databind.JsonNode> rowsOf(ObjectNode packet) {
        List<com.fasterxml.jackson.databind.JsonNode> rows = new java.util.ArrayList<>();
        packet.path("rankedResources").forEach(rows::add);
        return rows;
    }
}
