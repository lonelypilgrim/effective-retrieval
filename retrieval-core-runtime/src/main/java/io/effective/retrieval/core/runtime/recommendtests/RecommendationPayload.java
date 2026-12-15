package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidencePayload;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Canonical logical payload shared by sizing, MCP and CLI JSON. */
public final class RecommendationPayload {
    public static final String SCOPE = "Recommendations materialized after per-tier caps, before byte packing; not corpus totals.";
    private RecommendationPayload() { }
    public static Map<String, Object> toPayload(RecommendTestsResult result) {
        if (RecommendTestsResult.STATUS_DELIVERY_REFUSED.equals(result.status())) return refusalPayload(result);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", result.status());
        payload.put("recoveryHint", result.recoveryHint());
        payload.put("changeSet", result.changeSet());
        payload.put("directEvidenceTests", testsPayload(result.directEvidenceTests()));
        payload.put("extendedTests", testsPayload(result.extendedTests()));
        payload.put("coverageGaps", gapsPayload(result.coverageGaps()));
        payload.put("countsByTier", result.countsByTier());
        payload.put("totalDistinct", result.totalDistinct());
        payload.put("omittedByTier", result.omittedByTier());
        payload.put("truncated", result.truncated());
        payload.put("omittedCount", result.omittedCount());
        payload.put("radiusTruncated", result.radiusTruncated());
        payload.put("radiusOmittedCount", result.radiusOmittedCount());
        payload.put("followupHandle", result.followupHandle());
        payload.put("caveat", result.caveat());
        payload.put("artifactGenerationId", result.artifactGenerationId());
        payload.put("graphGenerationId", result.graphGenerationId());
        // Feature 156 (FR-014, OBSERVABILITY-ONLY): the single degenerate-basis packingEvidence block — emitted
        // ONLY on truncation (absent otherwise). Shared renderer with fix-context (FR-014 parity).
        if (result.packingEvidence() != null) {
            payload.put("packingEvidence",
                    PackingEvidencePayload.toPayload(result.packingEvidence()));
        }
        // Feature 259 lane (caveat): the recall-lower-bound caveat(s), rendered via the SAME
        // DiagnosticCompactor path get_test_coverage uses (FR-015 parity). Absent when none fire.
        if (!result.recallDiagnostics().isEmpty()) {
            List<Map<String, Object>> recall = io.effective.retrieval.core.api.output.DiagnosticCompactor
                    .compact(result.recallDiagnostics());
            if (recall != null) {
                payload.put("recallDiagnostics", recall);
            }
        }
        if (result.delivery() != null) payload.put("delivery", deliveryPayload(result.delivery()));
        if (result.testReferences() != null) payload.put("testReferences",
                io.effective.retrieval.core.runtime.coverage.TestReferencePayload.of(result.testReferences()));
        return payload;
    }

    public static List<Map<String, Object>> testsPayload(List<RecommendedTest> tests) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RecommendedTest t : tests) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("testId", t.testId());
            m.put("testClass", t.testClass());
            m.put("method", t.method());
            m.put("selector", t.selector());
            m.put("tier", t.tier() == null ? null : t.tier().label());
            m.put("confidence", t.confidence());
            m.put("coversArtifacts", coversPayload(t.coversArtifacts()));
            m.put("sourcePath", t.sourcePath());
            m.put("module", t.module());
            m.put("command", t.command());
            m.put("itHint", t.itHint());
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> coversPayload(List<CoversEntry> covers) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CoversEntry e : covers) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", e.artifactId());
            m.put("tier", e.tier() == null ? null : e.tier().label());
            out.add(m);
        }
        return out;
    }

    public static List<Map<String, Object>> gapsPayload(List<CoverageGap> gaps) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CoverageGap g : gaps) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", g.artifactId());
            m.put("reason", g.reason());
            m.put("hint", g.hint());
            out.add(m);
        }
        return out;
    }

    /** K-independent mandatory context; recommendation arrays and all K-dependent metadata are excluded. */
    static Map<String, Object> contextPayload(RecommendTestsResult r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("changeSet", r.changeSet()); out.put("coverageGaps", gapsPayload(r.coverageGaps()));
        out.put("caveat", r.caveat());
        out.put("recallDiagnostics", io.effective.retrieval.core.api.output.DiagnosticCompactor.compact(r.recallDiagnostics()));
        out.put("artifactGenerationId", r.artifactGenerationId()); out.put("graphGenerationId", r.graphGenerationId());
        out.put("radiusTruncated", r.radiusTruncated()); out.put("radiusOmittedCount", r.radiusOmittedCount());
        return out;
    }

    public static Map<String, Object> deliveryPayload(RecommendTestsResult.Delivery d) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reason", d.reason()); out.put("materializedTests", d.materializedTests());
        out.put("returnedTests", d.returnedTests()); out.put("byteOmittedCount", d.byteOmittedCount());
        out.put("capOmittedCount", d.capOmittedCount()); out.put("knownCountsByTier", d.knownCountsByTier());
        out.put("coverageGapCount", d.coverageGapCount()); out.put("recallDiagnosticCount", d.recallDiagnosticCount());
        out.put("omittedFields", d.omittedFields()); out.put("scope", SCOPE);
        return out;
    }

    private static Map<String, Object> refusalPayload(RecommendTestsResult result) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", result.status()); out.put("recoveryHint", result.recoveryHint());
        out.put("caveat", RecommendTestsResult.CAVEAT);
        out.put("delivery", deliveryPayload(result.delivery()));
        if (!result.delivery().omittedFields().contains("radiusOmittedCount")) {
            out.put("radiusTruncated", result.radiusTruncated()); out.put("radiusOmittedCount", result.radiusOmittedCount());
        }
        out.put("changeSet", result.changeSet()); out.put("artifactGenerationId", result.artifactGenerationId());
        out.put("graphGenerationId", result.graphGenerationId());
        return out;
    }
    /** Compact output drops an empty count map. Check both zero and nonzero cases against delivered rows. */
    public static boolean hasOptionalReferences(Map<?,?> reply) {
        if (!"ok".equals(reply.get("status")) || !(reply.get("testReferences") instanceof Map<?,?> refs)
                || !(refs.get("partial") instanceof Boolean) || !(refs.get("caveat") instanceof String)
                || !(refs.get("items") instanceof List<?> || Boolean.TRUE.equals(refs.get("partial")))
                || !(reply.get("changeSet") instanceof List<?>) || !(reply.get("caveat") instanceof String)) return false;
        var counts = deliveredCounts(reply);
        return counts != null && counts.equals(tierCounts(reply.get("countsByTier")))
                && java.util.Objects.equals(RecommendationResponsePacker.countSum(counts),integer(reply.get("totalDistinct")));
    }

    /** A smaller transport budget withholds the canonical delivery whole; it never repacks domain rows. */
    public static Map<String, Object> readRefusal(Map<?, ?> canonical) {
        boolean refused = RecommendTestsResult.STATUS_DELIVERY_REFUSED.equals(canonical.get("status"));
        Map<?, ?> prior = canonical.get("delivery") instanceof Map<?, ?> map ? map : Map.of();
        Map<String, Integer> tiers = tierCounts(prior.isEmpty() ? canonical.get("countsByTier") : prior.get("knownCountsByTier"));
        Map<String, Integer> delivered = deliveredCounts(canonical);
        Integer actualReturned = delivered == null ? null : RecommendationResponsePacker.countSum(delivered);
        Integer n = integer(prior.isEmpty() ? canonical.get("totalDistinct") : prior.get("materializedTests"));
        Integer k = refused ? integer(prior.get("returnedTests")) : actualReturned;
        Integer canonicalByte = prior.isEmpty() ? Integer.valueOf(0) : integer(prior.get("byteOmittedCount"));
        Integer cap = integer(prior.isEmpty() ? canonical.get("omittedCount") : prior.get("capOmittedCount"));
        Integer gaps = refused ? integer(prior.get("coverageGapCount")) : arrayCount(canonical, "coverageGaps");
        Integer recall = refused ? integer(prior.get("recallDiagnosticCount")) : arrayCount(canonical, "recallDiagnostics");
        boolean normalValid = "ok".equals(canonical.get("status")) && k != null
                && java.util.Objects.equals(integer(canonical.get("totalDistinct")), k)
                && delivered != null && delivered.equals(tierCounts(canonical.get("countsByTier")))
                && (prior.isEmpty() || java.util.Objects.equals(integer(prior.get("returnedTests")), k));
        boolean refusalValid = refused && k != null && k == 0 && !canonical.containsKey("directEvidenceTests")
                && !canonical.containsKey("extendedTests") && !canonical.containsKey("totalDistinct");
        if (n == null || k == null || canonicalByte == null || n < k || n - k != canonicalByte || tiers == null
                || !java.util.Objects.equals(RecommendationResponsePacker.countSum(tiers), n) || !(normalValid || refusalValid)) {
            n = null; k = null; canonicalByte = null; tiers = Map.of();
        }
        if (!refused) {
            Map<String, Integer> omitted = tierCounts(canonical.get("omittedByTier"));
            Integer omittedTotal = omitted == null ? null : RecommendationResponsePacker.countSum(omitted);
            Integer rootOmitted = integer(canonical.get("omittedCount"));
            if (cap == null || omittedTotal == null || !omittedTotal.equals(rootOmitted)
                    || canonicalByte == null || (long) cap + canonicalByte != omittedTotal) cap = null;
        }
        List<String> omitted = new ArrayList<>();
        List<?> priorOmissions = prior.get("omittedFields") instanceof List<?> fields ? fields : List.of();
        for (String field : List.of("directEvidenceTests", "extendedTests", "coverageGaps", "recallDiagnostics", "packingEvidence",
                "changeSet", "artifactGenerationId", "graphGenerationId", "followupHandle"))
            if (canonical.containsKey(field) || priorOmissions.contains(field)) omitted.add(field);
        // Preserve omissions already made by the producer, whose arrays are absent in a canonical refusal.
        if (gaps != null && gaps > 0 && !omitted.contains("coverageGaps")) omitted.add("coverageGaps");
        if (recall != null && recall > 0 && !omitted.contains("recallDiagnostics")) omitted.add("recallDiagnostics");
        if (tiers != null && tiers.getOrDefault("call-evidence", 0) + (long) tiers.getOrDefault("class-naming", 0) > 0
                && !omitted.contains("directEvidenceTests")) omitted.add("directEvidenceTests");
        if (tiers != null && tiers.getOrDefault("impact-radius", 0) > 0 && !omitted.contains("extendedTests")) omitted.add("extendedTests");
        if (n == null) omitted.addAll(List.of("materializedTests", "byteOmittedCount", "knownCountsByTier",
                "canonicalReturnedTests", "canonicalByteOmittedCount", "readWithheldTests"));
        if (cap == null) omitted.add("capOmittedCount");
        if (gaps == null) omitted.add("coverageGapCount");
        if (recall == null) omitted.add("recallDiagnosticCount");
        Integer radius = integer(canonical.get("radiusOmittedCount"));
        boolean radiusValid = radius != null && canonical.get("radiusTruncated") instanceof Boolean flag && flag == (radius > 0);
        if (!radiusValid) omitted.addAll(List.of("radiusOmittedCount", "radiusTruncated"));
        var knowledge = new RecommendTestsResult.Delivery("read_bound_too_small", n, 0, n, cap, tiers, gaps, recall, omitted);
        Map<String, Object> delivery = deliveryPayload(knowledge);
        delivery.put("canonicalReturnedTests", k); delivery.put("canonicalByteOmittedCount", canonicalByte);
        delivery.put("readWithheldTests", k);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", RecommendTestsResult.STATUS_DELIVERY_REFUSED);
        out.put("recoveryHint", "Read the same handle with standard/full delivery without maxResponseSize to recover its canonical "
                + "delivery. That delivery may already be partial or refused; this is not a lossless continuation.");
        out.put("caveat", RecommendTestsResult.CAVEAT); out.put("delivery", delivery);
        if (radiusValid) { out.put("radiusTruncated", canonical.get("radiusTruncated")); out.put("radiusOmittedCount", radius); }
        return out;
    }

    private static Integer integer(Object value) {
        if (!(value instanceof Number number)) return null;
        try { int n = new java.math.BigDecimal(number.toString()).intValueExact(); return n < 0 ? null : n; }
        catch (NumberFormatException | ArithmeticException failure) { return null; }
    }
    private static Integer arrayCount(Map<?, ?> source, String field) {
        if (!source.containsKey(field)) return 0;
        return source.get(field) instanceof List<?> list ? list.size() : null;
    }
    private static Map<String, Integer> tierCounts(Object value) {
        if (value == null) return Map.of();
        if (!(value instanceof Map<?, ?> map)) return null;
        Map<String, Integer> out = new java.util.TreeMap<>();
        for (var entry : map.entrySet()) {
            Integer count = integer(entry.getValue()); if (count == null || !(entry.getKey() instanceof String key)) return null;
            out.put(key, count);
        }
        return RecommendationResponsePacker.countSum(out) == null ? null : out;
    }
    private static Map<String, Integer> deliveredCounts(Map<?, ?> source) {
        Map<String, Integer> counts = new java.util.TreeMap<>(); java.util.Set<String> ids = new java.util.HashSet<>();
        for (String field : List.of("directEvidenceTests", "extendedTests")) {
            Object raw = source.get(field); if (raw == null && !source.containsKey(field)) continue;
            if (!(raw instanceof List<?> rows)) return null;
            Map<?, ?> defaults = source.get(field + "Defaults") instanceof Map<?, ?> map ? map : Map.of();
            for (Object value : rows) {
                if (!(value instanceof Map<?, ?> row) || !(row.get("testId") instanceof String id) || id.isBlank() || !ids.add(id)) return null;
                Object tier = row.containsKey("tier") ? row.get("tier") : defaults.get("tier");
                if (!(tier instanceof String label)) return null;
                counts.merge(label, 1, Integer::sum);
            }
        }
        return RecommendationResponsePacker.countSum(counts) == null ? null : counts;
    }
}
