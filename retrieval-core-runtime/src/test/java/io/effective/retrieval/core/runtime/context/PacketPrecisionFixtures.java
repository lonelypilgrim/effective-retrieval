package io.effective.retrieval.core.runtime.context;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 341 (ROADMAP #168) — synthetic fixtures.
 *
 * <p><b>Every fixture here has a named caller</b>, and that is a hard rule rather than tidiness: a
 * fixtures class is not self-testing, so a fixture no test calls is an arm that never runs while
 * {@code verify} stays green. The plan gate caught exactly that omission on four separate surfaces of
 * this feature. Callers, all in {@link PacketPrecisionMeasureTest} unless noted:
 * (1) {@code #groundTruthIsFocusScopedAndNotTheNaiveUnion};
 * (2) {@code #minHopLowerBoundIsAStrictLowerBoundWhenAnIntermediateWasDropped};
 * (3) {@code #seedRowsAreTheAssemblerStampNotTheRosterSeedField};
 * (4) {@code #seedOnlyPacketHasUndefinedPrecisionNotZeroAndNotOne} and
 * {@code #exclusionReasonsArePriorityOrderedSoTheyCannotDoubleCount};
 * (5) {@code #controlQueriesScoreExpectedSymbolAndIgnoreRelationshipGroups};
 * (6) {@code #sabotagedPacketScoresZeroPrecision};
 * {@code rosterOf} in {@link PacketPrecisionRuleTest}'s three vacuity arms and partition tests.
 */
final class PacketPrecisionFixtures {

    static final ObjectMapper MAPPER = new ObjectMapper();

    private PacketPrecisionFixtures() {
    }

    // ── builders ────────────────────────────────────────────────────────────────────────────────

    /** A packed row. {@code whyRelated} entries are the assembler's own strings, verbatim. */
    static ObjectNode row(int rank, String artifactId, String... whyRelated) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("rank", rank);
        node.put("artifactId", artifactId);
        ArrayNode why = node.putArray("whyRelated");
        for (String w : whyRelated) {
            why.add(w);
        }
        return node;
    }

    static String seedStamp() {
        return PacketPrecisionMeasure.SEED_STAMP;
    }

    static String reason(String linkType, String shortId) {
        return linkType + " from " + shortId;
    }

    static String tokens(String csv) {
        return "Matches prompt tokens: " + csv;
    }

    static ObjectNode packet(ObjectNode... rows) {
        ObjectNode node = MAPPER.createObjectNode();
        ArrayNode arr = node.putArray("rankedResources");
        for (ObjectNode r : rows) {
            arr.add(r);
        }
        return node;
    }

    static ObjectNode manifestQuery(String id, String type, boolean precisionApplicable, String... focus) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("type", type);
        node.put("precisionApplicable", precisionApplicable);
        ArrayNode arr = node.putArray("relationshipFocus");
        for (String f : focus) {
            arr.add(f);
        }
        return node;
    }

    static ObjectNode label(String seed, String group, String... ids) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("seed", seed);
        ObjectNode expected = node.putObject("expected");
        ArrayNode arr = expected.putArray(group);
        for (String id : ids) {
            arr.add(id);
        }
        return node;
    }

    // ── (1) FR-014: focus-scoped GT and the naive union DIVERGE ─────────────────────────────────

    /**
     * A label whose {@code covers} group is in focus and whose {@code callers} group is not.
     *
     * <p>On the live roster the focus-scoped set and the naive union of {@code expected.*} coincide
     * (both 736 ids across 66 queries), so a scorer that wrongly unions stays green on every real
     * cell. Only a fixture where they differ can falsify the rule — hence the off-focus group here.
     */
    static ObjectNode divergentLabel() {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("seed", "java.class:a.Seed");
        ObjectNode expected = node.putObject("expected");
        expected.putArray("covers").add("java.method:a.InFocus#m()");
        expected.putArray("callers").add("java.method:a.OffFocus#m()");
        return node;
    }

    /** The focus-scoped answer, as a LITERAL — never computed by a helper shared with the measure. */
    static List<String> divergentFocusScopedGt() {
        return List.of("java.method:a.InFocus#m()");
    }

    /** The naive-union answer, as a literal. A scorer returning this is wrong. */
    static List<String> divergentNaiveUnionGt() {
        return List.of("java.method:a.InFocus#m()", "java.method:a.OffFocus#m()");
    }

    // ── (2) SC-011: an intermediate dropped by the cap ──────────────────────────────────────────

    /**
     * A packet whose true chain is {@code seed → mid → leaf} (true hop 2) with {@code mid} removed by
     * the per-kind cap.
     *
     * <p><b>Corrected after review.</b> An earlier comment here claimed {@code leaf} then names
     * {@code seed} and the walk sees depth 1. It does not: the assembler records the <i>immediate</i>
     * predecessor, so {@code leaf} still reads {@code "calls from a.Mid"}, {@code a.Mid} is absent
     * from the packet, and {@code leaf} is therefore <b>unreachable</b> in the packet-local walk and
     * lands in the {@code "unknown"} bucket. That is the real consequence of a dropped intermediate,
     * and it is a stronger statement than an undercount: the depth is not merely low, it is absent.
     * {@code a.Direct} is present at depth 1 so the fixture also carries a reachable row.
     */
    static ObjectNode droppedIntermediatePacket() {
        return packet(
                row(1, "java.class:a.Seed", seedStamp()),
                row(2, "java.method:a.Leaf#m()", reason("calls", "a.Mid")),
                row(3, "java.method:a.Direct#m()", reason("declares", "a.Seed")));
    }

    /** The true hop distance of {@code a.Leaf} in {@link #droppedIntermediatePacket()}. */
    static int droppedIntermediateTrueHop() {
        return 2;
    }

    // ── (3) seed rows are the STAMP, not the roster seed field ──────────────────────────────────

    /** A packet where the roster's {@code seed} id does not appear at all. */
    static ObjectNode packetWithoutRosterSeed() {
        return packet(
                row(1, "java.class:a.DiscoveredSeed", seedStamp(), tokens("patient")),
                row(2, "java.method:a.Hit#m()", reason("calls", "a.DiscoveredSeed")),
                row(3, "java.method:a.Miss#m()", reason("calls", "a.DiscoveredSeed")));
    }

    /** The roster seed for {@link #packetWithoutRosterSeed()} — deliberately absent from the packet. */
    static String absentRosterSeed() {
        return "java.class:a.RosterSeedNotInPacket";
    }

    // ── (4) ineligible: not applicable, and an empty non-seed denominator ───────────────────────

    /** Seed-only: the non-seed denominator is 0, so precision is undefined rather than 1.0 or 0.0. */
    static ObjectNode seedOnlyPacket() {
        return packet(row(1, "java.class:a.Seed", seedStamp()));
    }

    // ── (5) control-shaped: GT comes from expected.symbol ───────────────────────────────────────

    /** A control label. Its {@code covers} group is a decoy the control arm must not score. */
    static ObjectNode controlLabel() {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("seed", "java.class:a.ControlSeed");
        ObjectNode expected = node.putObject("expected");
        expected.putArray("symbol").add("java.method:a.Symbol#m()");
        expected.putArray("covers").add("java.method:a.DecoyNotScored#m()");
        return node;
    }

    /** The control answer, as a LITERAL. */
    static List<String> controlGt() {
        return List.of("java.method:a.Symbol#m()");
    }

    // ── (6) SC-002: the named sabotage ──────────────────────────────────────────────────────────

    /**
     * Packet-shaped, with every non-seed id disjoint from its paired ground truth, so the instrument
     * must report precision 0.
     *
     * <p>This is the failing arm. It is asserted inside a test that <b>passes</b>: the RED is the
     * instrument's verdict, never the build's. An instrument whose failing arm is never exercised is
     * the false green ROADMAP #168 exists to remove.
     */
    static ObjectNode sabotagePacket() {
        return packet(
                row(1, "java.class:a.Seed", seedStamp()),
                row(2, "java.method:a.Unrelated1#m()", reason("calls", "a.Seed")),
                row(3, "java.method:a.Unrelated2#m()", reason("calls", "a.Seed")));
    }

    /** The paired label — none of its ids appear in {@link #sabotagePacket()}. */
    static ObjectNode sabotageLabel() {
        return label("java.class:a.Seed", "covers",
                "java.method:a.Expected1#m()", "java.method:a.Expected2#m()");
    }

    // ── roster-shaped padding, so vacuity arms satisfy the FR-011 partition ─────────────────────

    /**
     * A full 66-row record list for the rule's partition check.
     *
     * <p>The three vacuity arms cannot share one padding: (b) and (c) need eligible rows to carry a
     * mean, while (a) — the empty-eligible arm — must have <b>no</b> eligible rows at all, or it
     * never executes the branch it exists to bind.
     *
     * @param eligible how many eligible rows to emit, each with the given precision
     * @param precisions one precision per eligible row; the remainder are padded as ineligible
     */
    static List<PacketPrecisionMeasure.QueryRecord> rosterOf(int eligible, double... precisions) {
        List<PacketPrecisionMeasure.QueryRecord> records = new ArrayList<>();
        for (int i = 0; i < eligible; i++) {
            double p = i < precisions.length ? precisions[i] : 0.0;
            records.add(new PacketPrecisionMeasure.QueryRecord("q-elig-" + i, true, null, 4,
                    (int) Math.round(p * 4), p, java.util.Map.of("calls", 4), 1, java.util.Map.of("1", java.util.Map.of("calls", 4))));
        }
        for (int i = eligible; i < PacketPrecisionRule.ROSTER_SIZE; i++) {
            records.add(new PacketPrecisionMeasure.QueryRecord("q-inelig-" + i, false,
                    PacketPrecisionMeasure.EXCLUSION_NOT_APPLICABLE, 3, 0, null,
                    java.util.Map.of("calls", 3), 1, java.util.Map.of("1", java.util.Map.of("calls", 3))));
        }
        return records;
    }

}
