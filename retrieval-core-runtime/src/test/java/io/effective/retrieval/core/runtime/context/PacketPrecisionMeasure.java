package io.effective.retrieval.core.runtime.context;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feature 341 (ROADMAP #168) — the measure half of the instrument.
 *
 * <p>Scores <b>label precision</b> of an {@code assemble_related_context} packet against the frozen
 * OpenMRS roster's scored ground truth. It decides nothing: {@link PacketPrecisionRule} reads these
 * records and applies the pre-registered floor, so no quantity is both computed and scored in one
 * place.
 *
 * <p><b>Why not the metric ROADMAP #168 asked for.</b> The row wants "fraction of included artifacts
 * on a typed proof path from a seed, vs lexical extras and hop-2 fill". That is true by construction:
 * {@code RelatedContextAssembler.byId} is filled only from seeds ({@code :279-286}) and from
 * {@code expand}, which calls {@code addReason} unconditionally on every {@code Link} walk
 * ({@code :400}), while prompt-token matching ({@code :291-297}) runs after the map is closed and
 * never inserts a candidate. Every packet row is therefore a seed or already carries a typed reason,
 * the fraction is 1.0 on every emittable packet, and "lexical extras" is not a membership class. The
 * same holds for the other two {@code assemble_*} surfaces for a stronger reason: both are id-seeded
 * and contain no search call site at all.
 *
 * <p>Pure: reads committed packet dumps, roster labels and the manifest. No MCP call, no corpus, no
 * clock, no filesystem beyond what the caller hands it.
 */
final class PacketPrecisionMeasure {

    /**
     * {@code RelatedContextAssembler:443} — stamped into {@code whyRelated} for every discovered
     * seed, and the <b>only</b> operational definition of a seed row.
     *
     * <p>Deliberately not the roster's {@code seed} field: that is the query's subject, the
     * assembler's seed set is plural where the roster's is singular, and the roster seed need not
     * appear in the packet at all. Using it would inflate precision on the 8 of 66 queries whose
     * roster seed is inside its own scored ground truth.
     */
    static final String SEED_STAMP = "Discovered seed matching the prompt.";

    /** {@code RelatedContextAssembler:446} — an overlay on an already-typed row, never a class. */
    private static final String TOKEN_PREFIX = "Matches prompt tokens: ";

    /** {@code RelatedContextAssembler:400} — {@code "<linkType> from <shortId>"}. */
    private static final String REASON_SEP = " from ";

    static final String EXCLUSION_NOT_APPLICABLE = "precision_not_applicable";
    static final String EXCLUSION_UNDEFINED_DENOMINATOR = "undefined_denominator";

    private PacketPrecisionMeasure() {
    }

    /**
     * One roster query's scored row.
     *
     * @param precision {@code null} when {@code nonSeedDenominator} is 0 — never 0.0 (a false red on
     *     an empty packet) and never 1.0 (a false green). {@code Double} rather than {@code double}
     *     exists solely to keep that third state expressible.
     * @param minHopLowerBound packet-local predecessor depth, a <b>lower bound</b> on the true hop
     *     distance and never the distance itself. The per-kind cap, {@code applyKindFilters} and
     *     {@code subList(0, maxArtifacts)} can each remove an intermediate, which lengthens the true
     *     path relative to the one recoverable from surviving rows.
     */
    record QueryRecord(
            String queryId,
            boolean eligible,
            String exclusionReason,
            int nonSeedDenominator,
            int matchedCount,
            Double precision,
            Map<String, Integer> linkTypeCounts,
            Integer minHopLowerBound,
            Map<String, Map<String, Integer>> hopByLinkType) {

        boolean intersects() {
            return matchedCount > 0;
        }
    }

    /**
     * Roster-level aggregates.
     *
     * <p>{@code countBelowFloor} is deliberately absent: it needs a floor, which does not exist when
     * this runs. {@link PacketPrecisionRule} computes it.
     */
    record Aggregate(
            int totalQueries,
            int eligibleQueryCount,
            int eligibleIntersectingCount,
            int allQueryIntersectingCount,
            int countPrecisionNotApplicable,
            int countUndefinedDenominator,
            Double macroMean,
            Double microPrecision,
            Double perQueryMinimum,
            Map<String, Map<String, Integer>> hopByLinkType) {
    }

    /**
     * The scored ground-truth set, reimplementing {@code moat_eval.ground_truth}'s rule.
     *
     * <p><b>Both arms, and the control arm is not optional.</b> {@code moat} scores the union of
     * {@code expected[g]} for {@code g in relationshipFocus} with off-focus groups excluded;
     * {@code control} scores {@code expected.symbol}. A focus-only implementation keeps the moat
     * fixtures green while mis-scoring all 11 control queries, which do enter the gated macro mean.
     *
     * <p>The two happen to coincide on today's roster (both yield 736 scored ids across 66 queries),
     * which is exactly why the divergence fixture exists — the live roster cannot falsify this rule.
     */
    static Set<String> groundTruth(JsonNode label, List<String> relationshipFocus, String queryType) {
        JsonNode expected = label.path("expected");
        Set<String> gt = new LinkedHashSet<>();
        if ("control".equals(queryType)) {
            for (JsonNode id : expected.path("symbol")) {
                gt.add(id.asText());
            }
            return gt;
        }
        for (String group : relationshipFocus) {
            for (JsonNode id : expected.path(group)) {
                gt.add(id.asText());
            }
        }
        return gt;
    }

    /** Score one packet against one label. */
    static QueryRecord score(JsonNode packet, JsonNode label, JsonNode manifestQuery) {
        String queryId = manifestQuery.path("id").asText();
        boolean precisionApplicable = manifestQuery.path("precisionApplicable").asBoolean(true);

        List<String> focus = new ArrayList<>();
        for (JsonNode f : manifestQuery.path("relationshipFocus")) {
            focus.add(f.asText());
        }
        Set<String> gt = groundTruth(label, focus, manifestQuery.path("type").asText());

        List<JsonNode> rows = new ArrayList<>();
        packet.path("rankedResources").forEach(rows::add);

        List<JsonNode> nonSeed = new ArrayList<>();
        for (JsonNode row : rows) {
            if (!isSeedRow(row)) {
                nonSeed.add(row);
            }
        }

        int denominator = nonSeed.size();
        int matched = 0;
        for (JsonNode row : nonSeed) {
            if (gt.contains(row.path("artifactId").asText())) {
                matched++;
            }
        }

        Double precision = denominator == 0 ? null : ((double) matched) / denominator;

        // FR-011 priority order: precision_not_applicable is assigned FIRST, undefined_denominator
        // only among the queries that remain. A query can satisfy both, and without the order the
        // by-reason counts double-count and entered + excluded stops partitioning the roster.
        String exclusion = null;
        if (!precisionApplicable) {
            exclusion = EXCLUSION_NOT_APPLICABLE;
        } else if (denominator == 0) {
            exclusion = EXCLUSION_UNDEFINED_DENOMINATOR;
        }

        Map<String, Integer> depths = depthByRow(rows);
        return new QueryRecord(queryId, exclusion == null, exclusion, denominator, matched, precision,
                linkTypeCounts(nonSeed), maxDepth(depths), hopByLinkTypeOf(nonSeed, depths));
    }

    /** A row is a seed iff the assembler stamped it as one. */
    static boolean isSeedRow(JsonNode row) {
        for (JsonNode why : row.path("whyRelated")) {
            if (SEED_STAMP.equals(why.asText())) {
                return true;
            }
        }
        return false;
    }

    /**
     * One increment per <b>distinct</b> traversed link type on a row.
     *
     * <p>The prompt-token overlay is never a key. It annotates a row that is already typed, so
     * counting it as a provenance column would resurrect the "lexical extra" class that FR-001
     * refuted.
     */
    static Map<String, Integer> linkTypeCounts(List<JsonNode> nonSeedRows) {
        Map<String, Integer> counts = new TreeMap<>();
        for (JsonNode row : nonSeedRows) {
            for (String type : linkTypesOf(row)) {
                counts.merge(type, 1, Integer::sum);
            }
        }
        return counts;
    }

    private static Set<String> linkTypesOf(JsonNode row) {
        Set<String> types = new LinkedHashSet<>();
        for (JsonNode why : row.path("whyRelated")) {
            String text = why.asText();
            if (SEED_STAMP.equals(text) || text.startsWith(TOKEN_PREFIX)) {
                continue;
            }
            int sep = text.indexOf(REASON_SEP);
            if (sep > 0) {
                types.add(text.substring(0, sep));
            }
        }
        return types;
    }

    /**
     * Packet-local predecessor depth: the maximum over rows of the BFS distance from the seed set,
     * following {@code "<type> from <shortId>"} edges between rows that survived into the packet.
     *
     * <p><b>A lower bound, never a hop distance.</b> The true distance is
     * {@code RelatedContextCandidate.minHop}, which is used for ranking
     * ({@code RelatedContextScorer:69}, {@code :89}) and published nowhere; and
     * {@code RelationshipPath} cannot substitute, because the assembler emits {@code List.of(hop)}
     * with {@code pathLength} hardcoded to {@code 1} ({@code :504-506}). Any intermediate dropped by
     * the cap or the head cut shortens the path visible here relative to the real one.
     *
     * @return {@code null} when the packet has no seed row to walk from.
     */
    static Map<String, Map<String, Integer>> hopByLinkTypeOf(
            List<JsonNode> nonSeedRows, Map<String, Integer> depthByRow) {
        Map<String, Map<String, Integer>> table = new TreeMap<>();
        for (JsonNode row : nonSeedRows) {
            Integer depth = depthByRow.get(row.path("artifactId").asText());
            String key = depth == null ? "unknown" : String.valueOf(depth);
            Map<String, Integer> bucket = table.computeIfAbsent(key, k -> new TreeMap<>());
            for (String type : linkTypesOf(row)) {
                bucket.merge(type, 1, Integer::sum);
            }
        }
        return table;
    }

    static Integer maxDepth(Map<String, Integer> depthByRow) {
        return depthByRow.isEmpty() ? null : depthByRow.values().stream().max(Integer::compareTo).get();
    }

    /** Convenience for callers that only want the packet-max bound. */
    static Integer minHopLowerBound(List<JsonNode> rows) {
        return maxDepth(depthByRow(rows));
    }

    /**
     * Per-row packet-local depth. Each value is a LOWER BOUND on that row's true hop distance, for
     * the reasons on {@link QueryRecord#minHopLowerBound()}.
     */
    static Map<String, Integer> depthByRow(List<JsonNode> rows) {
        Map<String, JsonNode> byId = new LinkedHashMap<>();
        List<String> seeds = new ArrayList<>();
        for (JsonNode row : rows) {
            String id = row.path("artifactId").asText();
            byId.put(id, row);
            if (isSeedRow(row)) {
                seeds.add(id);
            }
        }
        if (seeds.isEmpty()) {
            return Map.of();
        }

        Map<String, Integer> depth = new LinkedHashMap<>();
        Deque<String> frontier = new ArrayDeque<>();
        for (String seed : seeds) {
            depth.put(seed, 0);
            frontier.add(seed);
        }
        // Predecessor names are shortId(id) — the id with its kind prefix stripped
        // (RelatedContextAssembler:725-728) — so a row matches by ":<shortId>" suffix.
        while (!frontier.isEmpty()) {
            String current = frontier.poll();
            int next = depth.get(current) + 1;
            for (Map.Entry<String, JsonNode> entry : byId.entrySet()) {
                if (depth.containsKey(entry.getKey())) {
                    continue;
                }
                if (predecessorsOf(entry.getValue()).stream().anyMatch(p -> matches(current, p))) {
                    depth.put(entry.getKey(), next);
                    frontier.add(entry.getKey());
                }
            }
        }
        return depth;
    }

    private static List<String> predecessorsOf(JsonNode row) {
        List<String> out = new ArrayList<>();
        for (JsonNode why : row.path("whyRelated")) {
            String text = why.asText();
            int sep = text.indexOf(REASON_SEP);
            if (sep > 0 && !text.startsWith(TOKEN_PREFIX)) {
                out.add(text.substring(sep + REASON_SEP.length()));
            }
        }
        return out;
    }

    private static boolean matches(String artifactId, String shortId) {
        return artifactId.endsWith(":" + shortId) || artifactId.equals(shortId);
    }

    /** Roster-level roll-up over already-scored per-query records. */
    static Aggregate aggregate(List<QueryRecord> records) {
        int eligible = 0;
        int eligibleIntersecting = 0;
        int allIntersecting = 0;
        int notApplicable = 0;
        int undefined = 0;
        double sumPrecision = 0.0;
        int sumMatched = 0;
        int sumDenominator = 0;
        Double minimum = null;

        for (QueryRecord r : records) {
            if (r.intersects()) {
                allIntersecting++;
            }
            if (EXCLUSION_NOT_APPLICABLE.equals(r.exclusionReason())) {
                notApplicable++;
            } else if (EXCLUSION_UNDEFINED_DENOMINATOR.equals(r.exclusionReason())) {
                undefined++;
            }
            if (!r.eligible()) {
                continue;
            }
            eligible++;
            if (r.intersects()) {
                eligibleIntersecting++;
            }
            double p = r.precision();
            sumPrecision += p;
            sumMatched += r.matchedCount();
            sumDenominator += r.nonSeedDenominator();
            if (minimum == null || p < minimum) {
                minimum = p;
            }
        }

        Double macro = eligible == 0 ? null : sumPrecision / eligible;
        Double micro = sumDenominator == 0 ? null : ((double) sumMatched) / sumDenominator;
        return new Aggregate(records.size(), eligible, eligibleIntersecting, allIntersecting,
                notApplicable, undefined, macro, micro, minimum, hopByLinkType(records));
    }

    /**
     * FR-007's 2D table: {@code minHopLowerBound} (as a string key) × link type.
     *
     * <p>A 1D histogram plus a separate depth field would drop the joint distribution the spec asks
     * for, which is the whole point of the table.
     */
    static Map<String, Map<String, Integer>> hopByLinkType(List<QueryRecord> records) {
        Map<String, Map<String, Integer>> table = new TreeMap<>();
        for (QueryRecord r : records) {
            // Merge each query's PER-ROW table. Attributing a whole query's link types to its
            // maximum depth would put a hop-1 `calls` row in the hop-2 bucket and destroy exactly
            // the joint distribution FR-007 asks for.
            r.hopByLinkType().forEach((hop, types) -> {
                Map<String, Integer> bucket = table.computeIfAbsent(hop, k -> new TreeMap<>());
                types.forEach((type, count) -> bucket.merge(type, count, Integer::sum));
            });
        }
        return table;
    }
}
