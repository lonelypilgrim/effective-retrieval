package contract;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 386 (T001): the FIXED fixture every envelope-echo oracle shares, and the byte-attribution
 * helpers they measure with.
 *
 * <h2>Why the attribution helper lives here</h2>
 *
 * <p>SC-002 is stated on <em>attributed serialized bytes</em> — {@code bytes(payload)} minus
 * {@code bytes(payload without that key)} — and NOT on {@code String.length()}. That distinction is
 * the whole point of FR-005a: a pasted stack trace's quotes, backslashes and newlines each expand
 * under JSON escaping, so a character count under-measures exactly the input this feature exists to
 * bound. Putting the measurement in one shared place is what stops one test measuring the wire and
 * another measuring Java characters while both claim to check the same criterion.
 *
 * <p>The corpus is deliberately large enough (300 artifacts) that a 100-row page has more results
 * behind it — without {@code hasMore} there is no {@code continuation} at all, and half the carriers
 * this feature bounds would simply be absent from every fixture.
 */
public final class EnvelopeEchoBaselineFixture {

    private EnvelopeEchoBaselineFixture() {
    }

    /** Pinned so captured payloads carry a stable {@code generationId}. */
    public static final String GENERATION = "generation-386-fixture";

    public static List<Artifact> artifacts() {
        List<Artifact> out = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            String simple = "com.example.m" + (i % 7) + ".OrderService" + alpha(i) + "Handler";
            String id = (i % 3 == 0 ? "java.class:" : i % 3 == 1 ? "java.method:" : "db.table:") + simple;
            String path = "src/main/java/" + simple.replace('.', '/') + ".java";
            Evidence ev = new Evidence("fixture", path, 1, 40, "OrderService", "fixture", Confidence.EXACT);
            out.add(new Artifact(id, id.substring(0, id.indexOf(':')), "m" + (i % 7),
                    "OrderService" + alpha(i) + "Handler", simple, "summary " + i,
                    "orderService" + alpha(i) + "Handler payment" + alpha(i + 7) + "Record failed resolving",
                    path, Map.of(), "fixture", "artifacts-1", List.of(ev)));
        }
        return out;
    }

    public static RetrievalService fixtureService(Path projectRoot) {
        return serviceOver(indexedSearch(), projectRoot);
    }

    /**
     * The indexed search port on its own.
     *
     * <p>Exposed so a test can ask the SAME component production asked what tokens a query issued.
     * Re-deriving the expansion in the test would risk reconciling an omission count against a
     * different total than the one that was actually clipped.
     */
    public static LuceneArtifactSearch indexedSearch() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts(), GENERATION);
        return lucene;
    }

    public static RetrievalService serviceOver(LuceneArtifactSearch lucene, Path projectRoot) {
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    /** Generous byte budget so the COUNT cap, not the byte cap, bounds the page unless a test says otherwise. */
    public static RetrievalControls controls(String queryMode) {
        return new RetrievalControls(0.0, 100, 10_000_000, 8, 8, 200, true, Set.of(), Set.of())
                .withQueryMode(queryMode);
    }

    public static RetrievalControls controls(String queryMode, int maxResponseSize) {
        return new RetrievalControls(0.0, 100, maxResponseSize, 8, 8, 200, true, Set.of(), Set.of())
                .withQueryMode(queryMode);
    }

    /**
     * Distinct camelCase identifiers plus prose — the shape of a pasted bug report, and the shape
     * that makes the query-expansion hint fire at all. A query of repeated words would dedupe into a
     * tiny expansion set and measure nothing.
     *
     * <p>Suffixes are purely alphabetic on purpose: a letter/digit boundary is a tokenizer split
     * point, so numeric suffixes would issue several tokens per word and quietly measure a different
     * quantity than the one intended (feature 385 lost a measurement exactly this way).
     */
    public static String queryOf(int chars) {
        StringBuilder b = new StringBuilder();
        int i = 0;
        while (b.length() < chars) {
            i++;
            b.append("the ").append("orderService").append(alpha(i)).append("Handler")
             .append(" failed while resolving ").append("payment").append(alpha(i + 7))
             .append("Record").append(' ');
        }
        return b.substring(0, chars);
    }

    static String alpha(int n) {
        StringBuilder s = new StringBuilder();
        int v = n;
        do {
            s.append((char) ('a' + (v % 26)));
            v /= 26;
        } while (v > 0);
        return s.toString();
    }

    /**
     * The identity poles: queries whose UNCLIPPED AGGREGATE echo is inside the echo budget, so
     * FR-006 requires their payloads to be byte-identical across this feature.
     *
     * <p>Note the boundary is defined on the aggregate, not on a query length and not per carrier:
     * at 400 characters the two carriers are individually under 1,024 (455 and 680) yet sum to
     * 1,135, which is why 400 is deliberately NOT here.
     */
    public static Map<String, String> identityQueries() {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("pole-typename", "OrderService");
        q.put("pole-multiword", "OrderService placeOrder invoice renderTotals");
        q.put("pole-200-chars", queryOf(200));
        return q;
    }

    public static Map<String, Object> payload(RetrievalService service, String query, String queryMode) {
        return payload(service, query, controls(queryMode));
    }

    public static Map<String, Object> payload(RetrievalService service, String query, RetrievalControls controls) {
        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(query, null, null, controls);
        return SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD);
    }

    public static int bytes(Object value) {
        return value == null ? 0 : ResponseJson.toJson(value).getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Feature 407: bytes of the compacted payload with {@code dataDefaults} merged back into every row
     * (two levels: the row, then its {@code location}). The hoister's output is data-dependent -- a key
     * with ten dissenters in a hundred rows hoists, one with eleven does not -- so a total measured over
     * hoisted rows moves with how uniform the matched rows happen to be, not with the envelope. This is
     * the size the 386 flatness claim was stated against, with only the hoist undone.
     */
    @SuppressWarnings("unchecked")
    public static int unhoistedBytes(Map<String, Object> payload) {
        Map<String, Object> page = new LinkedHashMap<>((Map<String, Object>) ResponseJson.compact(payload));
        Object defaultsValue = page.remove("dataDefaults");
        Map<String, Object> defaults = defaultsValue instanceof Map<?, ?> d ? (Map<String, Object>) d : Map.of();
        Object rows = page.get("data");
        if (rows instanceof java.util.List<?> list && !defaults.isEmpty()) {
            java.util.List<Object> merged = new java.util.ArrayList<>(list.size());
            for (Object row : list) {
                Map<String, Object> out = new LinkedHashMap<>(defaults);
                out.putAll((Map<String, Object>) row);
                if (defaults.get("location") instanceof Map<?, ?> dl && out.get("location") instanceof Map<?, ?> rl
                        && dl != rl) {
                    Map<String, Object> loc = new LinkedHashMap<>((Map<String, Object>) dl);
                    loc.putAll((Map<String, Object>) rl);
                    out.put("location", loc);
                }
                merged.add(out);
            }
            page.put("data", merged);
        }
        return ResponseJson.toJsonRaw(page).getBytes(StandardCharsets.UTF_8).length;
    }

    /** Bytes of the serialized payload for which {@code key} is responsible. */
    public static int attributed(Map<String, Object> payload, String key) {
        if (!payload.containsKey(key)) {
            return 0;
        }
        Map<String, Object> without = new LinkedHashMap<>(payload);
        without.remove(key);
        return bytes(payload) - bytes(without);
    }

    /** Attributed bytes of the nested {@code continuation.followupQuery} — SC-002's first carrier. */
    public static int followupQueryBytes(Map<String, Object> payload) {
        Object continuation = payload.get("continuation");
        if (!(continuation instanceof Map<?, ?> map)) {
            return 0;
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((k, v) -> copy.put(String.valueOf(k), v));
        return attributed(copy, "followupQuery");
    }

    /** Serialized bytes of the whole query-expansion hint entry — SC-002's second carrier. */
    @SuppressWarnings("unchecked")
    public static int expansionEntryBytes(Map<String, Object> payload) {
        Map<String, Object> hint = expansionHint(payload);
        return hint == null ? 0 : bytes(hint);
    }

    /** The query-expansion refinement hint, or {@code null} when it did not fire. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> expansionHint(Map<String, Object> payload) {
        Object hints = payload.get("refinementHints");
        if (!(hints instanceof List<?> list)) {
            return null;
        }
        for (Object entry : list) {
            if (entry instanceof Map<?, ?> map
                    && "search.query_expanded".equals(String.valueOf(map.get("reason")))) {
                Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                return copy;
            }
        }
        return null;
    }

    /** SC-002's budgeted quantity: the aggregate attributed echo across both clipped carriers. */
    public static int aggregateEchoBytes(Map<String, Object> payload) {
        return followupQueryBytes(payload) + expansionEntryBytes(payload);
    }
}
