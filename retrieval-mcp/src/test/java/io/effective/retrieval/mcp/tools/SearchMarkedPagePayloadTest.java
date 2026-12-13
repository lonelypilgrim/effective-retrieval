package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.GroupBy;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.QueryGrounding;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.OutputClosureReplyTest;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 516 (FR-003, FR-007, TQ-001, RC-005): {@code responseConfidence.excludedGraphRows} on the served
 * {@code search_artifacts} payload.
 *
 * <p>The disclosure is the count of rows the page's confidence left out (plan D3), so it appears exactly
 * where the read model computed a marked page's basis. Every page here is asserted as its whole
 * {@code responseConfidence} bytes, and every served page validates against the served output schema.
 */
class SearchMarkedPagePayloadTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GENERATION = "gen-516";
    private static final String MARKED_SUMMARY_SUFFIX = "; none is named by the request (noExactMatch)";

    private static RankedResult row(String name, int rank, MatchPhase phase, Confidence confidence) {
        return new RankedResult("java.class:com.acme." + name, "java.class:com.acme." + name, name,
                "com.acme." + name, phase, rank, 1.0 / rank, List.of("name"), "src/com/acme/" + name + ".java:L1",
                true, "fixture", confidence);
    }

    /** The brief's MybatisStorageDaoV2 shape: six BM25 HEURISTIC rows, then the GRAPH row carrying EXACT. */
    private static List<RankedResult> mixedRows() {
        List<RankedResult> rows = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            rows.add(row("Lexical" + i, i, MatchPhase.BM25, Confidence.HEURISTIC));
        }
        rows.add(row("AcmePropertyService", 7, MatchPhase.GRAPH, Confidence.EXACT));
        return rows;
    }

    private static QueryGrounding grounding() {
        return new QueryGrounding(GENERATION, List.of("mybatisstoragedaov2"),
                "No indexed artifact contains the token mybatisstoragedaov2.");
    }

    private static RefinementHint pointer(String name) {
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("tool", "resolve_symbol");
        patch.put("name", name);
        return new RefinementHint(SearchDiagnosticCodes.NO_EXACT_MATCH, patch, "resolve_symbol on this name.");
    }

    /** A page as the read model builds it: the summary and confidence are given, the payload only reads them. */
    private static AgentNavigationResponse<RankedResult> page(List<RankedResult> rows, String summary,
            ResponseConfidence confidence, List<RefinementHint> hints, QueryGrounding grounding) {
        List<String> ids = rows.stream().map(RankedResult::artifactId).toList();
        PageInfo info = new PageInfo(rows.size(), rows.size(), false, 0, null, 512, 128);
        return new AgentNavigationResponse<>(GENERATION, rows, summary, ids, false, 512, null, List.of(),
                confidence, hints, info, null, grounding);
    }

    /** A grounding-arm page; its query is pointer-shaped, so it carries the resolve pointer as the read model does. */
    private static AgentNavigationResponse<RankedResult> markedByGrounding(List<RankedResult> rows) {
        return page(rows, rows.size() + " ranked result(s)" + MARKED_SUMMARY_SUFFIX,
                ResponseConfidenceCalculator.fromRequestMatchedRows(rows), List.of(pointer("MybatisStorageDaoV2")),
                grounding());
    }

    private static JsonNode served(AgentNavigationResponse<RankedResult> response, RenderControls controls)
            throws Exception {
        return JSON.readTree(ResponseJson.toJson(SearchArtifactsTool.toPayload(response, controls)));
    }

    private static JsonNode served(AgentNavigationResponse<RankedResult> response) throws Exception {
        return served(response, new RenderControls(DetailLevel.STANDARD, false, GroupBy.NONE));
    }

    private static List<String> violations(JsonNode page) {
        return SchemaValidator.validate(ServedSchemas.served().outputSchema("search_artifacts"),
                OutputClosureReplyTest.restore(page)).stream().map(SchemaValidator.Violation::toString).toList();
    }

    @Test
    void aMixedMarkedPageDisclosesTheLeftOutGraphRowAsTheLastConfidenceKey() throws Exception {
        JsonNode page = served(markedByGrounding(mixedRows()));

        assertThat(page.path("responseConfidence").toString()).isEqualTo(
                "{\"highest\":\"HEURISTIC\",\"lowest\":\"HEURISTIC\",\"countsByBand\":{\"HEURISTIC\":6},"
                        + "\"excludedGraphRows\":1}");
        assertThat(page.path("summary").asText()).isEqualTo("7 ranked result(s)" + MARKED_SUMMARY_SUFFIX);
        assertThat(page.path("noExactMatch").booleanValue()).isTrue();
        assertThat(violations(page)).isEmpty();
    }

    @Test
    void theNameArmCarriesTheSameDisclosure() throws Exception {
        List<RankedResult> rows = mixedRows();
        AgentNavigationResponse<RankedResult> response = page(rows,
                rows.size() + " ranked result(s)" + MARKED_SUMMARY_SUFFIX,
                ResponseConfidenceCalculator.fromRequestMatchedRows(rows), List.of(pointer("MybatisStorageDaoV2")),
                null);

        JsonNode page = served(response);

        assertThat(page.has("queryGrounding")).isFalse();
        assertThat(page.path("noExactMatch").booleanValue()).isTrue();
        assertThat(page.path("responseConfidence").path("excludedGraphRows").asInt()).isEqualTo(1);
        assertThat(violations(page)).isEmpty();
    }

    @Test
    void aGraphOnlyMarkedPageServesTheCountAloneAndStillValidates() throws Exception {
        List<RankedResult> rows = List.of(
                row("ExpandedA", 1, MatchPhase.GRAPH, Confidence.EXACT),
                row("ExpandedB", 2, MatchPhase.GRAPH, Confidence.INFERRED));

        JsonNode page = served(markedByGrounding(rows));

        // Rule 1 strips the neutral highest, lowest and countsByBand (spec gate r1 Important 1).
        assertThat(page.path("responseConfidence").toString()).isEqualTo("{\"excludedGraphRows\":2}");
        assertThat(violations(page)).isEmpty();
    }

    @Test
    void aMarkedPageWithoutGraphRowsKeepsTheMergeBaseConfidenceBytes() throws Exception {
        List<RankedResult> rows = List.of(
                row("LexicalA", 1, MatchPhase.BM25, Confidence.HEURISTIC),
                row("LexicalB", 2, MatchPhase.BM25, Confidence.HEURISTIC));

        JsonNode page = served(markedByGrounding(rows));

        assertThat(page.path("responseConfidence").toString())
                .isEqualTo("{\"highest\":\"HEURISTIC\",\"lowest\":\"HEURISTIC\",\"countsByBand\":{\"HEURISTIC\":2}}");
        assertThat(violations(page)).isEmpty();
    }

    @Test
    void anUnmarkedPageWithGraphRowsCarriesNoKey() throws Exception {
        // A positive page: the identity row leads and a GRAPH row follows. Its confidence covers every row.
        List<RankedResult> rows = List.of(
                row("MybatisStorageDao", 1, MatchPhase.PROBE, Confidence.EXACT),
                row("AcmePropertyService", 2, MatchPhase.GRAPH, Confidence.EXACT),
                row("Lexical", 3, MatchPhase.BM25, Confidence.HEURISTIC));
        AgentNavigationResponse<RankedResult> response = page(rows, "3 ranked result(s)",
                ResponseConfidenceCalculator.fromRankedResults(rows), List.of(), null);

        JsonNode page = served(response);

        assertThat(page.path("responseConfidence").toString()).isEqualTo(
                "{\"highest\":\"EXACT\",\"lowest\":\"HEURISTIC\",\"countsByBand\":{\"EXACT\":2,\"HEURISTIC\":1}}");
        assertThat(page.path("summary").asText()).isEqualTo("3 ranked result(s)");
        assertThat(page.has("noExactMatch")).isFalse();
    }

    @Test
    void theGroupedAndFullFormsCarryTheSameDisclosure() throws Exception {
        AgentNavigationResponse<RankedResult> response = markedByGrounding(mixedRows());
        String flat = served(response).path("responseConfidence").toString();

        JsonNode grouped = served(response, new RenderControls(DetailLevel.STANDARD, false, GroupBy.FILE));
        JsonNode full = served(response, new RenderControls(DetailLevel.FULL, true, GroupBy.NONE));

        assertThat(grouped.path("responseConfidence").toString()).isEqualTo(flat);
        assertThat(full.path("responseConfidence").toString()).isEqualTo(flat);
        assertThat(violations(grouped)).isEmpty();
        assertThat(violations(full)).isEmpty();
    }

    @Test
    void theSchemaRejectsAnEmptyConfidenceAndAZeroCount() throws Exception {
        ObjectNode valid = (ObjectNode) served(markedByGrounding(mixedRows()));
        assertThat(violations(valid)).as("the unedited page validates, so each rejection is the edit's").isEmpty();
        ObjectNode empty = valid.deepCopy();
        empty.set("responseConfidence", JSON.createObjectNode());
        ObjectNode zero = empty.deepCopy();
        zero.set("responseConfidence", JSON.createObjectNode().put("excludedGraphRows", 0));
        ObjectNode stringCount = empty.deepCopy();
        stringCount.set("responseConfidence", JSON.createObjectNode().put("excludedGraphRows", "1"));

        assertThat(violations(empty)).as("neither required shape").isNotEmpty();
        assertThat(violations(zero)).as("minimum 1").isNotEmpty();
        assertThat(violations(stringCount)).as("an integer").isNotEmpty();
    }

    @Test
    void theSchemaDocumentsTheBasisTheKeyAndTheGraphRowConfidence() {
        JsonNode direct = HonestNegativeSchemaTest.branchDeclaring(ServedSchemas.served().outputSchema("search_artifacts"),
                "queryGrounding");
        JsonNode confidence = direct.path("properties").path("responseConfidence");

        assertThat(confidence.path("description").asText()).contains("noExactMatch").contains("GRAPH")
                .contains("excludedGraphRows");
        JsonNode key = confidence.path("properties").path("excludedGraphRows");
        assertThat(key.path("type").asText()).isEqualTo("integer");
        assertThat(key.path("minimum").asInt()).isEqualTo(1);
        assertThat(confidence.has("required")).as("the choice of shapes replaces the flat list").isFalse();
        List<String> shapes = new ArrayList<>();
        confidence.path("anyOf").forEach(shape -> shapes.add(shape.path("required").toString()));
        assertThat(shapes).containsExactly("[\"highest\",\"lowest\",\"countsByBand\"]", "[\"excludedGraphRows\"]");
        assertThat(direct.path("properties").path("data").path("items").path("properties").path("confidence")
                .path("description").asText()).contains("GRAPH").contains("hop");
    }
}
