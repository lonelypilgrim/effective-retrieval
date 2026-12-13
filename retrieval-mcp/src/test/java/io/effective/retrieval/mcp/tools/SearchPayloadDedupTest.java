package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 Phase 8 (FR-019 Rule 2b / FR-020 Rule 2c): lossless de-dup of derivable
 * {@code followupHandles} and of the triplicated continuation cursor in the search payload.
 * Asserts on the production-compacted tree ({@link ResponseJson#compact}). Cases enumerated by the
 * pre-implementation critique (ANALYSIS.md, Session 2026-06-05).
 */
class SearchPayloadDedupTest {

    private static final String CURSOR = "Y3Vyc29yLXRva2VuLWFiYzEyMzQ1Njc4OTA";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> compact(AgentNavigationResponse<RankedResult> r) {
        return (Map<String, Object>) ResponseJson.compact(SearchArtifactsTool.toPayload(r, DetailLevel.STANDARD));
    }

    // ====== FR-019: derivable followupHandles ======

    @Test
    void followupHandlesOmittedWhenEqualToDataIds() {
        List<RankedResult> data = List.of(result(1), result(2));
        Map<String, Object> p = compact(response(data, ids(data), null, List.of(), null));
        assertThat(p).doesNotContainKey("followupHandles");
        // reconstruction: absent ⇒ [data[].id]
        assertThat(ids(data)).containsExactly("java.method:a.S#m1()", "java.method:a.S#m2()");
    }

    @Test
    void followupHandlesOmittedForZeroAndSingleResult() {
        assertThat(compact(response(List.of(), List.of(), null, List.of(), null)))
                .doesNotContainKey("followupHandles");
        List<RankedResult> one = List.of(result(1));
        assertThat(compact(response(one, ids(one), null, List.of(), null)))
                .doesNotContainKey("followupHandles");
    }

    @Test
    void followupHandlesKeptWhenReorderedOrSubsetOrExtra() {
        List<RankedResult> data = List.of(result(1), result(2));
        // reordered → differs → kept
        assertThat(compact(response(data, List.of(id(2), id(1)), null, List.of(), null)))
                .containsKey("followupHandles");
        // curated subset → kept
        assertThat(compact(response(data, List.of(id(1)), null, List.of(), null)))
                .containsKey("followupHandles");
        // extra handle not in data → kept
        assertThat(compact(response(data, List.of(id(1), id(2), "extra:handle"), null, List.of(), null)))
                .containsKey("followupHandles");
    }

    // ====== FR-020: single-canonical cursor ======

    @Test
    void cursorEmittedOnceInPageInfoWhenAllThreeDuplicate() {
        List<RankedResult> data = List.of(result(1));
        ContinuationMetadata cont = new ContinuationMetadata(CURSOR, 1, "q --cursor <x>",
                List.of("raise min_score"), true, List.of());
        RefinementHint tooMany = new RefinementHint("search.too_many_results",
                Map.of("cursor", CURSOR), "Continue with the returned cursor.");
        PageInfo info = new PageInfo(99, 1, true, 98, CURSOR, 2144, 536);

        Map<String, Object> p = compact(response(data, ids(data), cont, List.of(tooMany), info));

        // pageInfo keeps the canonical cursor
        assertThat(asMap(p.get("pageInfo"))).containsEntry("cursor", CURSOR);
        // continuation drops the duplicate cursor but keeps its other fields
        Map<String, Object> continuation = asMap(p.get("continuation"));
        assertThat(continuation).doesNotContainKey("cursor");
        assertThat(continuation).containsEntry("offset", 1).containsKey("narrowingHints");
        // the too_many_results hint is RETAINED (reason/expectedEffect) with the emptied patch dropped
        List<Map<String, Object>> hints = asList(p.get("refinementHints"));
        assertThat(hints).hasSize(1);
        assertThat(hints.getFirst()).containsEntry("reason", "search.too_many_results")
                .containsKey("expectedEffect")
                .doesNotContainKey("suggestedPatch");
        // the cursor literal appears exactly once in the whole serialized payload
        String json = ResponseJson.toJson(SearchArtifactsTool.toPayload(
                response(data, ids(data), cont, List.of(tooMany), info), DetailLevel.STANDARD));
        assertThat(countOccurrences(json, CURSOR)).isEqualTo(1);
    }

    /**
     * Feature 498 golden finding 1: the reply {@link #cursorEmittedOnceInPageInfoWhenAllThreeDuplicate}
     * pins — a {@code too_many_results} hint with NO {@code suggestedPatch} — must satisfy the SERVED
     * search outputSchema. Before 498 the schema listed {@code suggestedPatch} as required, so every
     * paged reply whose hint carried only the canonical cursor violated it (the stored bench4bl
     * fixture {@code er-untruncated.json} is one).
     */
    @Test
    void aHintWhosePatchWasOnlyTheDuplicateCursorStillValidatesAgainstTheServedSchema() throws Exception {
        List<RankedResult> data = List.of(result(1));
        ContinuationMetadata cont = new ContinuationMetadata(CURSOR, 1, "q --cursor <x>",
                List.of("raise min_score"), true, List.of());
        RefinementHint tooMany = new RefinementHint("search.too_many_results",
                Map.of("cursor", CURSOR), "Continue with the returned cursor.");
        PageInfo info = new PageInfo(99, 1, true, 98, CURSOR, 2144, 536);
        String json = ResponseJson.toJson(SearchArtifactsTool.toPayload(
                response(data, ids(data), cont, List.of(tooMany), info), DetailLevel.STANDARD));
        com.fasterxml.jackson.databind.JsonNode reply = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
        assertThat(reply.at("/refinementHints/0").has("suggestedPatch")).as("the precondition: patch absent").isFalse();

        com.fasterxml.jackson.databind.JsonNode schema =
                io.effective.retrieval.mcp.schema.ServedSchemas.served().outputSchema("search_artifacts");
        assertThat(io.effective.retrieval.mcp.golden.SchemaValidator.validate(schema,
                io.effective.retrieval.mcp.OutputClosureReplyTest.restore(reply))).isEmpty();
        // and the hint keeps its two load-bearing keys required: dropping one is still a violation
        com.fasterxml.jackson.databind.node.ObjectNode broken = reply.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) broken.at("/refinementHints/0")).remove("expectedEffect");
        assertThat(io.effective.retrieval.mcp.golden.SchemaValidator.validate(schema,
                io.effective.retrieval.mcp.OutputClosureReplyTest.restore(broken)))
                .extracting(io.effective.retrieval.mcp.golden.SchemaValidator.Violation::keyword)
                .contains("required");
    }

    @Test
    void multiKeyPatchKeepsOtherKeysAndDiffersCursorKept() {
        List<RankedResult> data = List.of(result(1));
        PageInfo info = new PageInfo(99, 1, true, 98, CURSOR, 10, 10);
        // multi-key patch: only cursor removed, maxResults survives
        RefinementHint multi = new RefinementHint("search.too_many_results",
                Map.of("cursor", CURSOR, "maxResults", 5), "narrow");
        Map<String, Object> p = compact(response(data, ids(data), null, List.of(multi), info));
        Map<String, Object> patch = asMap(asList(p.get("refinementHints")).getFirst().get("suggestedPatch"));
        assertThat(patch).doesNotContainKey("cursor").containsEntry("maxResults", 5);

        // a patch cursor that does NOT equal the canonical is kept verbatim
        RefinementHint other = new RefinementHint("search.query_expanded", Map.of("cursor", "DIFFERENT"), "x");
        Map<String, Object> p2 = compact(response(data, ids(data), null, List.of(other), info));
        assertThat(asMap(asList(p2.get("refinementHints")).getFirst().get("suggestedPatch")))
                .containsEntry("cursor", "DIFFERENT");
    }

    @Test
    void pageInfoNullKeepsEveryCursorVerbatim() {
        // critique C1: no canonical location ⇒ never omit a cursor.
        List<RankedResult> data = List.of(result(1));
        ContinuationMetadata cont = new ContinuationMetadata(CURSOR, 1, null, List.of(), true, List.of());
        RefinementHint hint = new RefinementHint("search.too_many_results", Map.of("cursor", CURSOR), "x");
        Map<String, Object> p = compact(response(data, ids(data), cont, List.of(hint), null));
        assertThat(asMap(p.get("continuation"))).containsEntry("cursor", CURSOR);
        assertThat(asMap(asList(p.get("refinementHints")).getFirst().get("suggestedPatch")))
                .containsEntry("cursor", CURSOR);
        assertThat(p).doesNotContainKey("pageInfo");
    }

    @Test
    void deterministicAcrossRepeatedSerialization() {
        List<RankedResult> data = List.of(result(1));
        PageInfo info = new PageInfo(99, 1, true, 98, CURSOR, 10, 10);
        ContinuationMetadata cont = new ContinuationMetadata(CURSOR, 1, null, List.of(), true, List.of());
        RefinementHint hint = new RefinementHint("search.too_many_results", Map.of("cursor", CURSOR), "x");
        String a = ResponseJson.toJson(SearchArtifactsTool.toPayload(
                response(data, ids(data), cont, List.of(hint), info), DetailLevel.STANDARD));
        String b = ResponseJson.toJson(SearchArtifactsTool.toPayload(
                response(data, ids(data), cont, List.of(hint), info), DetailLevel.STANDARD));
        assertThat(a).isEqualTo(b);
    }

    @Test
    void reconstructionRecoversFollowupHandlesAndCursor() {
        List<RankedResult> data = List.of(result(1), result(2));
        ContinuationMetadata cont = new ContinuationMetadata(CURSOR, 2, null, List.of(), true, List.of());
        PageInfo info = new PageInfo(99, 2, true, 97, CURSOR, 10, 10);
        Map<String, Object> p = compact(response(data, ids(data), cont, List.of(), info));

        // followupHandles absent ⇒ reconstruct as [data[].id]
        assertThat(p).doesNotContainKey("followupHandles");
        List<String> reconstructedHandles = new ArrayList<>();
        for (Map<String, Object> rec : asList(p.get("data"))) {
            reconstructedHandles.add((String) rec.get("id"));
        }
        assertThat(reconstructedHandles).isEqualTo(ids(data));

        // continuation.cursor absent ⇒ reconstruct from pageInfo.cursor
        Map<String, Object> continuation = asMap(p.get("continuation"));
        assertThat(continuation).doesNotContainKey("cursor");
        String reconstructedCursor = continuation.containsKey("cursor")
                ? (String) continuation.get("cursor")
                : (String) asMap(p.get("pageInfo")).get("cursor");
        assertThat(reconstructedCursor).isEqualTo(CURSOR);
    }

    // ====== helpers ======

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asList(Object o) {
        return (List<Map<String, Object>>) o;
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int i = 0;
        while ((i = haystack.indexOf(needle, i)) >= 0) {
            count++;
            i += needle.length();
        }
        return count;
    }

    private static String id(int n) {
        return "java.method:a.S#m" + n + "()";
    }

    private static List<String> ids(List<RankedResult> data) {
        List<String> out = new ArrayList<>();
        for (RankedResult r : data) {
            out.add(r.id());
        }
        return out;
    }

    private static RankedResult result(int n) {
        SourceLocation loc = new SourceLocation("a/S.java", 10 + n, 20 + n,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(id(n), id(n), "m" + n, "a.S#m" + n + "()",
                MatchPhase.EXACT, n, 0.9, List.of("name"), "a/S.java",
                true, "why", Confidence.EXACT, List.of("m"),
                "java.method", "api", ModuleSource.DECLARED, loc);
    }

    private static AgentNavigationResponse<RankedResult> response(
            List<RankedResult> data, List<String> handles,
            ContinuationMetadata continuation, List<RefinementHint> hints, PageInfo pageInfo) {
        return new AgentNavigationResponse<>(
                "generation-dedup", data, data.size() + " ranked result(s)", handles,
                false, 512, continuation, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(data), hints, pageInfo);
    }
}
