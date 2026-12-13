package io.effective.retrieval.core.runtime.recommendtests;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class RecommendationPackerFixtures {
    private RecommendationPackerFixtures() { }
    static RecommendedTest row(String id, Tier tier, String path) {
        return new RecommendedTest(id, "pkg.Tests", "test", "Tests#test", tier, "INFERRED",
                List.of(new CoversEntry("java.method:pkg.Target#work()", tier)), path, "app",
                "./mvnw -pl app test -Dtest=Tests#test", null);
    }
    static RecommendTestsResult source(List<RecommendedTest> rows) {
        List<RecommendedTest> direct = rows.stream().filter(t -> t.tier() != Tier.IMPACT_RADIUS).toList();
        List<RecommendedTest> extended = rows.stream().filter(t -> t.tier() == Tier.IMPACT_RADIUS).toList();
        Map<String, Integer> counts = new TreeMap<>(); rows.forEach(t -> counts.merge(t.tier().label(), 1, Integer::sum));
        return new RecommendTestsResult("ok", null, List.of("java.method:pkg.Target#work()"), direct, extended,
                List.of(CoverageGap.noTestLink("java.method:pkg.Gap#work()")), counts, rows.size(), Map.of(), false, 0,
                false, 0, null, RecommendTestsResult.CAVEAT, "artifact-gen", "graph-gen");
    }
    static List<RecommendedTest> all(RecommendTestsResult source) {
        List<RecommendedTest> rows = new ArrayList<>(source.directEvidenceTests()); rows.addAll(source.extendedTests()); return rows;
    }
    static int bytes(Object payload) { return ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length; }
    static JsonNode json(Object payload) throws Exception { return ResponseJson.mapper().readTree(ResponseJson.toJson(payload)); }

    /** Independent uniform-confidence/no-count-cap oracle from the contract, never calls the packer's prefix builder. */
    static Map<String, Object> oraclePrefix(RecommendTestsResult original, int keep) {
        List<RecommendedTest> rows = all(original);
        Map<String, Object> out = new LinkedHashMap<>(RecommendationPayload.toPayload(original));
        if (keep == rows.size()) return out;
        int direct = Math.min(keep, original.directEvidenceTests().size());
        out.put("directEvidenceTests", RecommendationPayload.testsPayload(original.directEvidenceTests().subList(0, direct)));
        out.put("extendedTests", RecommendationPayload.testsPayload(original.extendedTests().subList(0, keep - direct)));
        Map<String, Integer> counts = new TreeMap<>(); Map<String, Integer> omitted = new TreeMap<>();
        rows.subList(0, keep).forEach(t -> counts.merge(t.tier().label(), 1, Integer::sum));
        rows.subList(keep, rows.size()).forEach(t -> omitted.merge(t.tier().label(), 1, Integer::sum));
        out.put("countsByTier", counts); out.put("totalDistinct", keep); out.put("omittedByTier", omitted);
        out.put("truncated", true); out.put("omittedCount", rows.size() - keep); out.remove("followupHandle");
        Map<String, Object> delivery = new LinkedHashMap<>();
        delivery.put("reason", "response_too_large"); delivery.put("materializedTests", rows.size());
        delivery.put("returnedTests", keep); delivery.put("byteOmittedCount", rows.size() - keep);
        delivery.put("capOmittedCount", 0); delivery.put("knownCountsByTier", original.countsByTier());
        delivery.put("coverageGapCount", original.coverageGaps().size());
        delivery.put("recallDiagnosticCount", original.recallDiagnostics().size()); delivery.put("scope", RecommendationPayload.SCOPE);
        out.put("delivery", delivery);
        List<Map<String, Object>> sample = rows.subList(keep, rows.size()).stream().map(RecommendedTest::testId).sorted()
                .limit(5).map(id -> Map.<String, Object>of("id", id, "score", 1)).toList();
        out.put("packingEvidence", Map.of("scoreBasis", "none", "kept", keep, "dropped", rows.size() - keep,
                "byteTrimmed", rows.size() - keep, "topDropped", sample));
        return out;
    }
}
