package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Complete ordered recommendations, with query-wide honesty context, or an explicit refusal. */
final class RecommendationResponsePacker {
    static final String ADVICE = "Inspect smaller original change sets or targeted get_test_coverage/get_artifact results; "
            + "their generation and count limits still apply. No lossless continuation is available; "
            + "CLI and cached reads share the response ceiling.";
    private static final Set<String> TIERS = Set.of("call-evidence", "class-naming", "impact-radius");
    private final int limit;
    private final Measurer measurer;

    @FunctionalInterface interface Measurer {
        CompactJsonSizer.Measurement measure(Object payload, int bound) throws IOException;
    }
    RecommendationResponsePacker() { this(RecommendTestsReadModel.RESPONSE_SIZE_CEILING, CompactJsonSizer::measure); }
    RecommendationResponsePacker(int limit, Measurer measurer) {
        if (limit < 4096 || limit > RecommendTestsReadModel.RESPONSE_SIZE_CEILING)
            throw new IllegalArgumentException("recommendation limit must be4096..262144");
        this.limit = limit; this.measurer = java.util.Objects.requireNonNull(measurer);
    }

    RecommendTestsResult pack(RecommendTestsResult source) {
        if (!source.ok()) return source;
        List<RecommendedTest> all = new ArrayList<>(source.directEvidenceTests()); all.addAll(source.extendedTests());
        Facts facts = facts(source, all);
        try {
            if (!facts.valid) return refusal(source, "inconsistent_result", facts, true);
            if (fits(RecommendationPayload.toPayload(source))) return source;
            CompactJsonSizer.Measurement context = measure(RecommendationPayload.contextPayload(source));
            if (context.exceededLimit() || context.bytes() > limit)
                return refusal(source, "envelope_too_large", facts, true);
            int[] floors = new int[all.size() + 1]; floors[0] = context.bytes();
            for (int i = 0; i < all.size(); i++) floors[i + 1] = addFloor(floors[i], identityBytes(all.get(i).testId()));
            for (int keep = all.size() - 1; keep > 0; keep--) {
                if (floors[keep] > limit) continue;
                RecommendTestsResult candidate = prefix(source, all, keep, facts);
                if (fits(RecommendationPayload.toPayload(candidate))) return candidate;
            }
            String reason = fits(RecommendationPayload.toPayload(prefix(source, all, 0, facts)))
                    ? "first_test_too_large" : "envelope_too_large";
            return refusal(source, reason, facts, true);
        } catch (IOException | RuntimeException failure) {
            // The verified fixed carrier needs no successful measurement and contains no unmeasured optional text.
            return refusal(source, "measurement_failed", facts, false);
        }
    }

    /** Exposed to package tests: a floor of the compact complete carrier, never a fit decision. */
    int lowerBound(RecommendTestsResult source, int keep) throws IOException {
        int floor = boundedBytes(measure(RecommendationPayload.contextPayload(source)));
        List<RecommendedTest> all = new ArrayList<>(source.directEvidenceTests()); all.addAll(source.extendedTests());
        for (int i = 0; i < keep; i++) floor = addFloor(floor, identityBytes(all.get(i).testId()));
        return floor;
    }
    private int identityBytes(String id) throws IOException { return boundedBytes(measure(Map.of("testId", id))); }
    private int boundedBytes(CompactJsonSizer.Measurement m) { return m.exceededLimit() ? limit + 1 : Math.min(limit + 1, m.bytes()); }
    private int addFloor(int a, int b) { return (int) Math.min(limit + 1L, (long) a + b); }
    private CompactJsonSizer.Measurement measure(Object payload) throws IOException {
        var measured = measurer.measure(payload, limit);
        if (measured == null || measured.bytes() < 0) throw new IOException("invalid size measurement");
        return measured;
    }
    private boolean fits(Object payload) throws IOException {
        var m = measure(payload); return !m.exceededLimit() && m.bytes() <= limit;
    }

    private RecommendTestsResult prefix(RecommendTestsResult source, List<RecommendedTest> all, int keep, Facts facts) {
        int directCount = Math.min(keep, source.directEvidenceTests().size());
        List<RecommendedTest> direct = source.directEvidenceTests().subList(0, directCount);
        List<RecommendedTest> extended = source.extendedTests().subList(0, keep - directCount);
        Map<String, Integer> counts = new TreeMap<>(); Map<String, Integer> omitted = new TreeMap<>(source.omittedByTier());
        for (int i = 0; i < all.size(); i++) {
            Map<String, Integer> target = i < keep ? counts : omitted;
            target.merge(all.get(i).tier().label(), 1, Math::addExact);
        }
        int bytesOmitted = all.size() - keep;
        int totalOmitted = Math.addExact(facts.cap, bytesOmitted);
        String locator = (source.truncated() || source.radiusTruncated()) && keep > 0
                ? "after=" + all.get(keep - 1).testId() : null;
        var delivery = new RecommendTestsResult.Delivery("response_too_large", all.size(), keep, bytesOmitted,
                facts.cap, facts.tiers, source.coverageGaps().size(), source.recallDiagnostics().size(), List.of());
        return new RecommendTestsResult(source.status(), source.recoveryHint(), source.changeSet(), direct, extended,
                source.coverageGaps(), counts, keep, omitted, totalOmitted > 0, totalOmitted,
                source.radiusTruncated(), source.radiusOmittedCount(), locator, source.caveat(),
                source.artifactGenerationId(), source.graphGenerationId(), evidence(source, all, keep, totalOmitted),
                source.recallDiagnostics(), delivery);
    }

    private PackingEvidence evidence(RecommendTestsResult source, List<RecommendedTest> all, int keep, int omitted) {
        PackingEvidence prior = source.packingEvidence();
        boolean varies = prior != null && "confidence".equals(prior.scoreBasis());
        Set<Integer> bands = new HashSet<>();
        all.forEach(t -> bands.add(RecommendedTest.confidenceRank(t.confidence()))); varies |= bands.size() > 1;
        PackingEvidence.Builder builder = PackingEvidence.builder(varies ? "confidence" : "none")
                .truncated(true).kept(keep).dropped(omitted).byteTrimmed(all.size() - keep);
        Integer bestDropped = prior == null ? null : prior.maxDroppedScore();
        if (prior != null) {
            prior.topDropped().forEach(d -> builder.addDropped(d.id(), d.score()));
            if (bestDropped == null && source.omittedCount() > 0 && !all.isEmpty())
                bestDropped = RecommendedTest.confidenceRank(all.getFirst().confidence());
        }
        for (int i = keep; i < all.size(); i++) {
            RecommendedTest row = all.get(i); int score = RecommendedTest.confidenceRank(row.confidence());
            builder.addDropped(row.testId(), score); bestDropped = bestDropped == null ? score : Math.min(bestDropped, score);
        }
        if (varies) {
            if (keep > 0) builder.minKeptScore(RecommendedTest.confidenceRank(all.get(keep - 1).confidence()));
            if (bestDropped != null) builder.maxDroppedScore(bestDropped);
        }
        return builder.build();
    }

    private RecommendTestsResult refusal(RecommendTestsResult source, String reason, Facts facts, boolean optional) {
        List<String> omitted = new ArrayList<>();
        if (!source.directEvidenceTests().isEmpty()) omitted.add("directEvidenceTests");
        if (!source.extendedTests().isEmpty()) omitted.add("extendedTests");
        if (!source.coverageGaps().isEmpty()) omitted.add("coverageGaps");
        if (!source.recallDiagnostics().isEmpty()) omitted.add("recallDiagnostics");
        if (source.packingEvidence() != null) omitted.add("packingEvidence");
        if (facts.n == null) { omitted.add("materializedTests"); omitted.add("byteOmittedCount"); omitted.add("knownCountsByTier"); }
        if (facts.cap == null) omitted.add("capOmittedCount");
        if (!facts.radiusValid) { omitted.add("radiusOmittedCount"); omitted.add("radiusTruncated"); }
        if (!source.changeSet().isEmpty()) omitted.add("changeSet");
        if (source.artifactGenerationId() != null) omitted.add("artifactGenerationId");
        if (source.graphGenerationId() != null) omitted.add("graphGenerationId");
        RecommendTestsResult out = refusalValue(source, reason, facts, omitted, List.of(), null, null);
        if (!optional) return out;
        try {
            for (String field : List.of("changeSet", "artifactGenerationId", "graphGenerationId")) {
                if (!omitted.contains(field)) continue;
                List<String> nextOmitted = new ArrayList<>(omitted); nextOmitted.remove(field);
                RecommendTestsResult next = refusalValue(source, reason, facts, nextOmitted,
                        field.equals("changeSet") ? source.changeSet() : out.changeSet(),
                        field.equals("artifactGenerationId") ? source.artifactGenerationId() : out.artifactGenerationId(),
                        field.equals("graphGenerationId") ? source.graphGenerationId() : out.graphGenerationId());
                if (fits(RecommendationPayload.toPayload(next))) { out = next; omitted = nextOmitted; }
            }
        } catch (IOException | RuntimeException failure) {
            return refusal(source, "measurement_failed", facts, false);
        }
        return out;
    }
    private RecommendTestsResult refusalValue(RecommendTestsResult source, String reason, Facts facts,
            List<String> omitted, List<String> changeSet, String artifactGen, String graphGen) {
        var delivery = new RecommendTestsResult.Delivery(reason, facts.n, 0, facts.n, facts.cap, facts.tiers,
                source.coverageGaps().size(), source.recallDiagnostics().size(), omitted);
        return new RecommendTestsResult(RecommendTestsResult.STATUS_DELIVERY_REFUSED, ADVICE, changeSet,
                List.of(), List.of(), List.of(), Map.of(), 0, Map.of(), false, 0,
                facts.radiusValid && source.radiusTruncated(), facts.radiusValid ? source.radiusOmittedCount() : 0,
                null, RecommendTestsResult.CAVEAT, artifactGen, graphGen, null, List.of(), delivery);
    }

    private static Facts facts(RecommendTestsResult r, List<RecommendedTest> all) {
        Set<String> ids = new HashSet<>(); Map<String, Integer> tiers = new TreeMap<>(); boolean rowsValid = true;
        for (RecommendedTest row : all) {
            if (row.testId() == null || row.testId().isBlank() || !ids.add(row.testId()) || row.tier() == null) rowsValid = false;
            if (row.tier() != null) tiers.merge(row.tier().label(), 1, Integer::sum);
        }
        Integer cap = countSum(r.omittedByTier());
        if (cap == null || cap != r.omittedCount()) cap = null;
        boolean radiusValid = r.radiusOmittedCount() >= 0 && r.radiusTruncated() == (r.radiusOmittedCount() > 0);
        boolean evidenceValid = cap == null || cap == 0 || r.packingEvidence() != null
                && r.packingEvidence().kept() == all.size() && r.packingEvidence().dropped() == cap
                && r.packingEvidence().byteTrimmed() == 0;
        boolean valid = rowsValid && r.totalDistinct() == all.size() && tiers.equals(r.countsByTier())
                && cap != null && r.truncated() == (cap > 0) && radiusValid && evidenceValid && r.delivery() == null
                && (long) cap + all.size() <= Integer.MAX_VALUE;
        return new Facts(rowsValid ? all.size() : null, rowsValid ? tiers : Map.of(), cap, radiusValid, valid);
    }
    static Integer countSum(Map<String, Integer> counts) {
        long sum = 0;
        for (var entry : counts.entrySet()) {
            if (!TIERS.contains(entry.getKey()) || entry.getValue() == null || entry.getValue() < 0) return null;
            sum += entry.getValue(); if (sum > Integer.MAX_VALUE) return null;
        }
        return (int) sum;
    }
    private record Facts(Integer n, Map<String, Integer> tiers, Integer cap, boolean radiusValid, boolean valid) { }
}
