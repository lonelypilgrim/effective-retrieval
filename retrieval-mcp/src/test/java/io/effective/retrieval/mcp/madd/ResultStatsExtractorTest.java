package io.effective.retrieval.mcp.madd;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/** Typed-path stats extraction (R3 / FR-021/FR-022). */
class ResultStatsExtractorTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode tree(String json) throws Exception {
        return mapper.readTree(json);
    }

    @Test
    void searchTreeExtractsCountsBandsDiagnosticsHints() throws Exception {
        JsonNode root = tree("""
                {"pageInfo":{"total":42,"returned":10,"hasMore":true,"omittedCount":32,"cursor":"c1"},
                 "responseConfidence":{"countsByBand":{"EXACT":7,"STRONG":3}},
                 "diagnostics":[{"code":"retrieval.too_many_results","severity":"WARN","message":"narrow it"}],
                 "refinementHints":[{"suggestedPatch":{"maxResults":5},"description":"fewer results"}]}
                """);
        ResultStats stats = ResultStatsExtractor.extract("search_artifacts", root);
        assertThat(stats.resultCounts()).containsEntry("total", 42).containsEntry("returned", 10)
                .containsEntry("hasMore", true).containsEntry("omittedCount", 32).containsEntry("cursor", "c1");
        assertThat(stats.confidenceBands()).containsEntry("EXACT", 7).containsEntry("STRONG", 3);
        assertThat(stats.diagnostics()).hasSize(1);
        assertThat(stats.diagnostics().get(0)).containsEntry("code", "retrieval.too_many_results");
        assertThat(stats.hints()).hasSize(1);
        assertThat(stats.hints().get(0)).containsKey("suggestedPatch");
    }

    @Test
    void fixContextTreeExtractsSizeCoverageRisk() throws Exception {
        JsonNode root = tree("""
                {"serializedByteSize":84000,"embeddedOmittedByTier":{"NEAR":4,"FAR":9},
                 "testView":{"coverageGap":3},"risk":{"overall":"HIGH"}}
                """);
        ResultStats stats = ResultStatsExtractor.extract("assemble_fix_context", root);
        assertThat(stats.candidateStats()).containsEntry("serializedByteSize", 84000L);
        assertThat(stats.evidenceCoverage()).containsEntry("coverageGap", 3);
        assertThat(stats.diagnosticRisk()).containsEntry("overall", "HIGH");
    }

    @Test
    void neverEmitsAccuracyAndOmitsMissingPaths() throws Exception {
        // A tree carrying an accuracy key MUST NOT propagate it; absent paths are omitted, not null.
        JsonNode root = tree("""
                {"accuracy":0.99,"pageInfo":{"total":1,"returned":1,"hasMore":false}}
                """);
        ResultStats stats = ResultStatsExtractor.extract("search_artifacts", root);
        assertThat(stats.resultCounts()).doesNotContainKey("accuracy");
        assertThat(stats.confidenceBands()).isNull();
        assertThat(stats.diagnostics()).isNull();
        assertThat(stats.candidateStats()).isNull();
    }

    @Test
    void emptyTreeYieldsEmptyStats() {
        ResultStats stats = ResultStatsExtractor.extract("impact", mapper.createObjectNode());
        assertThat(stats.resultCounts()).isNull();
        assertThat(stats.hints()).isNull();
    }

    @Test
    void traverseMaxHopCountReadsAHopCountHoistedIntoDataDefaults() throws Exception {
        // Feature 407 (T027): under the 10% dissenter rule, 9 of 10 paths at hop 3 hoist hopCount = 3
        // into dataDefaults and only the hop-1 dissenter keeps its own. Reading data[].hopCount alone
        // reports 1. Built through the REAL serializer so the fixture is the wire shape, not a guess.
        java.util.List<java.util.Map<String, Object>> paths = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            java.util.Map<String, Object> path = new java.util.LinkedHashMap<>();
            path.put("artifactIds", java.util.List.of("java.class:a.A" + i, "java.class:a.B" + i));
            path.put("hopCount", i == 4 ? 1 : 3);
            paths.add(path);
        }
        java.util.Map<String, Object> page = new java.util.LinkedHashMap<>();
        page.put("data", paths);
        page.put("truncated", false);
        JsonNode root = tree(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(page));
        assertThat(root.path("dataDefaults").path("hopCount").asInt())
                .as("precondition: the serializer hoisted the modal hop count").isEqualTo(3);

        ResultStats stats = ResultStatsExtractor.extract("traverse", root);

        assertThat(stats.candidateStats()).containsEntry("paths", 10).containsEntry("maxHopCount", 3);
    }

    // Feature 407 (diff-gate fold, Opus I1): every per-element read over a compacted array must merge
    // `<key>Defaults` first. Each fixture is built through the REAL serializer and asserts the hoist
    // happened, so a fixture that stops hoisting cannot turn these into vacuous passes.

    private JsonNode compacted(java.util.Map<String, Object> page) throws Exception {
        return tree(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(page));
    }

    @Test
    void explainStackTraceTallyCountsFramesWhoseStatusWasHoistedIntoFramesDefaults() throws Exception {
        // 19 JDK/framework frames unmapped, 1 exact: 19/20 >= 90%, so status = unmapped is hoisted and
        // the 19 frames lose the key. Reading frames[].status alone reports unmapped = 0.
        java.util.List<java.util.Map<String, Object>> frames = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            java.util.Map<String, Object> frame = new java.util.LinkedHashMap<>();
            frame.put("frame", "at a.B.m" + i + "(B.java:" + (10 + i) + ")");
            frame.put("status", i == 7 ? "exact" : "unmapped");
            frames.add(frame);
        }
        java.util.Map<String, Object> page = new java.util.LinkedHashMap<>();
        page.put("frames", frames);
        JsonNode root = compacted(page);
        assertThat(root.path("framesDefaults").path("status").asText())
                .as("precondition: the serializer hoisted the modal status").isEqualTo("unmapped");

        ResultStats stats = ResultStatsExtractor.extract("explain_stack_trace", root);

        assertThat(stats.candidateStats())
                .containsEntry("frames", 20)
                .containsEntry("exact", 1)
                .containsEntry("ambiguousOverload", 0)
                .containsEntry("classOnly", 0)
                .containsEntry("unmapped", 19);
    }

    @Test
    void diagnosticsAndHintsReadFieldsHoistedIntoTheirDefaults() throws Exception {
        java.util.List<java.util.Map<String, Object>> diagnostics = new java.util.ArrayList<>();
        java.util.List<java.util.Map<String, Object>> hints = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            java.util.Map<String, Object> d = new java.util.LinkedHashMap<>();
            d.put("code", "retrieval.code_" + i);
            d.put("severity", i == 3 ? "error" : "warning");
            d.put("message", "message " + i);
            diagnostics.add(d);
            java.util.Map<String, Object> h = new java.util.LinkedHashMap<>();
            h.put("suggestedPatch", java.util.Map.of("maxResults", 10 + i));
            h.put("expectedEffect", i == 5 ? "narrower" : "wider");
            hints.add(h);
        }
        java.util.Map<String, Object> page = new java.util.LinkedHashMap<>();
        page.put("diagnostics", diagnostics);
        page.put("refinementHints", hints);
        JsonNode root = compacted(page);
        assertThat(root.path("diagnosticsDefaults").path("severity").asText())
                .as("precondition: severity hoisted").isEqualTo("warning");
        assertThat(root.path("refinementHintsDefaults").path("expectedEffect").asText())
                .as("precondition: expectedEffect hoisted").isEqualTo("wider");

        ResultStats stats = ResultStatsExtractor.extract("search_artifacts", root);

        assertThat(stats.diagnostics()).hasSize(10);
        for (int i = 0; i < 10; i++) {
            assertThat(stats.diagnostics().get(i))
                    .containsExactly(java.util.Map.entry("code", "retrieval.code_" + i),
                            java.util.Map.entry("severity", i == 3 ? "error" : "warning"),
                            java.util.Map.entry("message", "message " + i));
            assertThat(stats.hints().get(i))
                    .containsEntry("suggestedPatch", java.util.Map.of("maxResults", 10L + i))
                    .containsEntry("expectedEffect", i == 5 ? "narrower" : "wider");
        }
    }

    @Test
    void aWholeMapDissenterReplacesTheHoistedMapInsteadOfMergingIntoIt() throws Exception {
        // Diff-gate fold (Codex r1 I2): only `location` is descended into by the hoister; every other
        // object-valued field is hoisted WHOLE, so a dissenting map is the element's entire value.
        java.util.List<java.util.Map<String, Object>> hints = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            java.util.Map<String, Object> h = new java.util.LinkedHashMap<>();
            h.put("suggestedPatch", i == 6 ? java.util.Map.of("minScore", 0.5) : java.util.Map.of("maxResults", 10));
            h.put("expectedEffect", "effect " + i);
            hints.add(h);
        }
        java.util.Map<String, Object> page = new java.util.LinkedHashMap<>();
        page.put("refinementHints", hints);
        JsonNode root = compacted(page);
        assertThat(root.path("refinementHintsDefaults").path("suggestedPatch").path("maxResults").asInt())
                .as("precondition: the modal patch is hoisted whole").isEqualTo(10);

        ResultStats stats = ResultStatsExtractor.extract("search_artifacts", root);

        assertThat(stats.hints().get(6).get("suggestedPatch")).isEqualTo(java.util.Map.of("minScore", 0.5));
        assertThat(stats.hints().get(0).get("suggestedPatch")).isEqualTo(java.util.Map.of("maxResults", 10L));
    }

    @Test
    void locationIsMergedASecondLevelFromItsDefaults() throws Exception {
        JsonNode root = tree("{\"data\":[{\"id\":\"a\",\"location\":{\"path\":\"A.java\"}},"
                + "{\"id\":\"b\",\"location\":{\"path\":\"B.java\",\"rangePrecision\":\"FILE\"}}],"
                + "\"dataDefaults\":{\"kind\":\"java.class\",\"location\":{\"rangePrecision\":\"DECLARATION\"}}}");

        java.util.List<JsonNode> rows = ResultStatsExtractor.elements(root, "data");

        assertThat(rows.get(0).toString()).isEqualTo(
                "{\"kind\":\"java.class\",\"location\":{\"rangePrecision\":\"DECLARATION\",\"path\":\"A.java\"},\"id\":\"a\"}");
        assertThat(rows.get(1).path("location").path("rangePrecision").asText()).isEqualTo("FILE");
        assertThat(ResultStatsExtractor.elements(root, "absent")).isEmpty();
    }
}
