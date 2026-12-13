package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Feature 340 (ROADMAP #171) — the measure half of the instrument.
 *
 * <p>Computes cap-set and head membership from the cap-binding fixtures and publishes them, together
 * with the per-relation admissibility fields the rule needs. It decides nothing: the rule reads these
 * records and applies pre-registered thresholds, so no quantity is both computed and scored in the
 * same place (the defect {@code docs/tests/moat_power_rule.py:16-19} warns about).
 *
 * <p><b>Observation recipe (zero production LOC).</b> The cap-set is the id set of
 * {@code rankedResources()} from an {@code assemble} whose {@code maxArtifacts} exceeds the cap-set
 * size, so the head cut at {@code RelatedContextAssembler:304-306} cannot bind. The head is the
 * ordered id list from a run with a binding {@code maxArtifacts}. {@code maxArtifacts} is clamped to
 * {@code [1,100]} ({@code RelatedContextRequest:37}), so {@link #CAPSET_MAX_ARTIFACTS} must stay at
 * that ceiling and the fixtures must keep their cap-sets below it.
 */
final class MetamorphicMeasure {

    private MetamorphicMeasure() {
    }

    static final String SCHEMA = "er.metamorphic-ranking-measure/1";

    /** A leg that was not produced. Never {@code 0}, {@code false}, or {@code ""}. */
    static final String ABSENT = "absent";

    static final String RED = "RED";
    static final String GREEN = "GREEN";

    /** The {@code maxArtifacts} clamp ceiling; the head cut cannot bind at or above the cap-set size. */
    static final int CAPSET_MAX_ARTIFACTS = 100;

    /** A binding head cut, small enough that the head is a strict prefix of the cap-set. */
    static final int HEAD_MAX_ARTIFACTS = 5;

    // ── records ────────────────────────────────────────────────────────────────────────────────

    record MeasureRecord(String schema, List<RelationRecord> relations) {
        static MeasureRecord of(List<RelationRecord> relations) {
            return new MeasureRecord(SCHEMA, relations);
        }
    }

    record RelationRecord(String id, boolean byConstruction, String fixtureId, CapBinding capBinding,
                          Map<String, Object> flippable, ArmObservation baseline,
                          ArmObservation transformed, SabotageRecord sabotage,
                          Conservation conservation) {
    }

    /** Clause (i) of the flippability rule: does the cap bind at all? */
    record CapBinding(Object boundKind, Object capValue, Object eligibleNewCount) {
        boolean binds() {
            return capValue instanceof Integer cap && eligibleNewCount instanceof Integer eligible
                    && eligible > cap;
        }

        static CapBinding absent() {
            return new CapBinding(ABSENT, ABSENT, ABSENT);
        }
    }

    record ArmObservation(List<String> capSetIds, List<String> headIds, List<String> evictedIds,
                          List<String> baselineExactMatchHeadIds) {
    }

    /**
     * A sabotage arm. It carries its <b>own</b> observation so {@code transformed} can stay the
     * unsabotaged metamorphic transform: consumers told to gate on per-relation fields must not be
     * reading a sabotage world.
     */
    record SabotageRecord(String name, String verdict, Object movedField, ArmObservation observation) {
    }

    /** FR-016 — asserted on every baseline, not merely recorded. */
    record Conservation(boolean perKindCapRespected, boolean headWithinMaxArtifacts,
                        boolean seedsPrecedeNonSeeds) {
    }

    // ── observation ────────────────────────────────────────────────────────────────────────────

    /** Ids of the served ranked resources, in rank order. */
    static List<String> rankedIds(GraphSnapshot graph, List<String> seedIds, int maxArtifacts) {
        RelatedContextResponse response = MetamorphicFixtures.assembler(graph).assemble(
                RelatedContextRequest.builder(MetamorphicFixtures.PROMPT)
                        .seedArtifactIds(seedIds)
                        .maxArtifacts(maxArtifacts)
                        .build());
        List<String> ids = new ArrayList<>();
        for (RankedResource resource : response.rankedResources()) {
            ids.add(resource.artifactId());
        }
        return ids;
    }

    /** The cap-set: post-cap, post-kind-filter membership, published sorted so it reads as a set. */
    static List<String> capSet(GraphSnapshot graph, List<String> seedIds) {
        return new ArrayList<>(new TreeSet<>(rankedIds(graph, seedIds, CAPSET_MAX_ARTIFACTS)));
    }

    /** The head: the served prefix under a binding cut, in rank order. */
    static List<String> head(GraphSnapshot graph, List<String> seedIds) {
        return rankedIds(graph, seedIds, HEAD_MAX_ARTIFACTS);
    }

    static ArmObservation observe(GraphSnapshot graph, List<String> seedIds, List<String> baselineCapSet,
                                  List<String> exactMatchHeadIds) {
        List<String> capSet = capSet(graph, seedIds);
        List<String> head = head(graph, seedIds);
        List<String> evicted = new ArrayList<>();
        for (String id : baselineCapSet) {
            if (!capSet.contains(id)) {
                evicted.add(id);
            }
        }
        return new ArmObservation(capSet, head, evicted, exactMatchHeadIds);
    }

    // ── conservation (FR-016) ──────────────────────────────────────────────────────────────────

    static Conservation conservation(List<String> capSetIds, List<String> headIds, List<String> seedIds) {
        long nonSeedBoundKind = capSetIds.stream()
                .filter(id -> !seedIds.contains(id))
                .filter(id -> id.startsWith(MetamorphicFixtures.BOUND_KIND + ":"))
                .count();
        int cap = new RelatedExpansionPolicy().maxPerKind(MetamorphicFixtures.BOUND_KIND,
                RelatedIntent.UNDERSTAND);
        boolean seedsFirst = true;
        boolean seenNonSeed = false;
        for (String id : headIds) {
            if (seedIds.contains(id)) {
                if (seenNonSeed) {
                    seedsFirst = false;
                }
            } else {
                seenNonSeed = true;
            }
        }
        return new Conservation(nonSeedBoundKind <= cap, headIds.size() <= HEAD_MAX_ARTIFACTS, seedsFirst);
    }

    // ── flippability helpers ───────────────────────────────────────────────────────────────────

    static Map<String, Object> seedPermFlippability(int seedCount, int contendingSeedCount,
                                                    boolean neighbourSetsDistinct,
                                                    boolean baselineDiffersFromPermuted) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("seedCount", seedCount);
        m.put("contendingSeedCount", contendingSeedCount);
        m.put("neighbourSetsDistinct", neighbourSetsDistinct);
        // Measured. If a packing change ever makes permutation a no-op, this reads false and the
        // relation is VACUOUS (a fixture/behaviour finding) rather than SABOTAGE_GREEN (an
        // instrument-blindness claim) — and it must never freeze current behaviour by failing.
        m.put("baselineDiffersFromPermuted", baselineDiffersFromPermuted);
        return m;
    }

    static Map<String, Object> noiseFlippability(boolean injectedIdRejectedAtBaseline) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("injectedIdRejectedAtBaseline", injectedIdRejectedAtBaseline);
        return m;
    }

    static Map<String, Object> monoFlippability(boolean predicateAAtBaseline, int headSize, int capSetSize) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("predicateAAtBaseline", predicateAAtBaseline);
        m.put("headSize", headSize);
        m.put("capSetSize", capSetSize);
        return m;
    }

    static Map<String, Object> byConstructionFlippability() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("notApplicable", true);
        return m;
    }

    /**
     * Cap-binding facts <b>counted from the graph</b>, never stamped. A hand-written
     * {@code eligibleNewCount} would keep reading "the cap binds" after a production constant or a
     * fixture changed, which is precisely the {@code VACUOUS} case the rule exists to catch.
     */
    static CapBinding boundKindCapBinding(GraphSnapshot graph, List<String> seedIds) {
        return new CapBinding(MetamorphicFixtures.BOUND_KIND,
                new RelatedExpansionPolicy().maxPerKind(MetamorphicFixtures.BOUND_KIND,
                        RelatedIntent.UNDERSTAND),
                eligibleNeighbourCount(graph, seedIds));
    }

    /** Distinct hop-1 neighbours of the bound kind across all seeds — the population the cap bounds. */
    static int eligibleNeighbourCount(GraphSnapshot graph, List<String> seedIds) {
        return neighbourUnion(graph, seedIds).size();
    }

    /** Hop-1 neighbour ids of {@code seedId} whose kind is the bound kind. */
    static Set<String> neighboursOf(GraphSnapshot graph, String seedId) {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (io.effective.retrieval.core.api.model.Link link : graph.linksFrom(seedId)) {
            if (link.targetId().startsWith(MetamorphicFixtures.BOUND_KIND + ":")) {
                out.add(link.targetId());
            }
        }
        return out;
    }

    static Set<String> neighbourUnion(GraphSnapshot graph, List<String> seedIds) {
        Set<String> union = new java.util.LinkedHashSet<>();
        for (String seed : seedIds) {
            union.addAll(neighboursOf(graph, seed));
        }
        return union;
    }

    /** Measured, not asserted: do the seeds actually contend with different neighbour sets? */
    static boolean neighbourSetsDistinct(GraphSnapshot graph, List<String> seedIds) {
        if (seedIds.size() < 2) {
            return false;
        }
        Set<String> first = neighboursOf(graph, seedIds.get(0));
        for (int i = 1; i < seedIds.size(); i++) {
            if (!first.equals(neighboursOf(graph, seedIds.get(i)))) {
                return true;
            }
        }
        return false;
    }

    /** How many seeds contribute at least one neighbour of the bound kind. */
    static int contendingSeedCount(GraphSnapshot graph, List<String> seedIds) {
        int contending = 0;
        for (String seed : seedIds) {
            if (!neighboursOf(graph, seed).isEmpty()) {
                contending++;
            }
        }
        return contending;
    }

    /** A sabotage arm's verdict, derived from whether the compared collections actually moved. */
    static SabotageRecord sabotage(String name, boolean moved, String movedField,
                                   ArmObservation observation) {
        return new SabotageRecord(name, moved ? RED : GREEN, moved ? movedField : ABSENT, observation);
    }

    /**
     * Required flippability keys, in a <b>stable declared order</b>.
     *
     * <p>Deliberately a {@code List}, not a {@code Set}: {@code Set.of} iteration order is
     * randomized per JVM in OpenJDK, so a record missing two legs would report a different one on
     * each run. That non-determinism actually reached a full build — the single-threaded run named
     * one leg and the reactor run named the other. An instrument whose diagnostics are not
     * reproducible cannot be an instrument.
     */
    static List<String> requiredFlippabilityKeys(String relationId) {
        return switch (relationId) {
            case "MR-SEED-PERM" -> List.of("seedCount", "contendingSeedCount", "neighbourSetsDistinct",
                    "baselineDiffersFromPermuted");
            case "MR-NOISE" -> List.of("injectedIdRejectedAtBaseline");
            case "MR-MONO" -> List.of("predicateAAtBaseline", "headSize", "capSetSize");
            default -> List.of("notApplicable");
        };
    }
}
