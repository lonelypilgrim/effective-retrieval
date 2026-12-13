package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.GroupBy;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 407 (T018; FR-003..FR-006, US1-AS1..AS5): the grouped projection, over pages built through
 * the real {@code toPayload} flat path. The oracle is FR-005's: reconstruct by the schema's steps
 * ({@link GroupedPageReconstruction}) and compare to the flat page's pre-compaction rows.
 */
class GroupedSearchPageTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Envelope keys FR-005 requires byte-identical to the flat page's. */
    private static final List<String> ENVELOPE = List.of("generationId", "summary", "followupHandles",
            "truncated", "diagnostics", "responseConfidence", "pageInfo", "continuation", "refinementHints",
            "tokenizationMode", "queryGrounding", "queryReduction", "queryBounds");

    // ------------------------------------------------------------------ ordering and identity (AS1)

    @Test
    void filesAreOrderedByTheirFirstMembersRankAndMembersAscend() {
        Map<String, Object> grouped = grouped(interleaved(), DetailLevel.STANDARD, false);
        List<Map<String, Object>> files = files(grouped);
        assertThat(files).extracting(f -> f.get("path")).containsExactly(
                "src/a/A.java", "src/b/B.java", "src/c/C.java", "src/d/D.java");
        assertThat(ranks(files.get(0))).containsExactly(1, 3, 6, 10);
        assertThat(ranks(files.get(1))).containsExactly(2, 5, 9);
        assertThat(ranks(files.get(2))).containsExactly(4, 8, 12);
        assertThat(ranks(files.get(3))).containsExactly(7, 11);
        assertThat(grouped).doesNotContainKey("data");
    }

    @Test
    void anOrderlessNestedMapIsEmittedInTheCanonicalSortedOrderTheFlatPageUses() {
        // Diff-gate fold (Opus O1): the projection copies rows into LinkedHashMaps (the hoister does), which
        // erases the runtime class MapOrderCanonicalizer keys on. Canonicalize first, or a HashMap / Map.of
        // value serializes in iteration (for Map.of, per-JVM salted) order on groupBy=file only.
        Map<String, Object> explanation = new java.util.HashMap<>();
        explanation.put("zz", 1);
        explanation.put("ab", 2);
        assertThat(new ArrayList<>(explanation.keySet()))
                .as("precondition: HashMap iteration differs from sorted order").containsExactly("zz", "ab");
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("id", "java.class:a.A");
        row.put("rank", 1);
        row.put("location", new java.util.LinkedHashMap<>(Map.of("path", "src/a/A.java")));
        row.put("rankExplanation", explanation);

        GroupedSearchPage.Projection projection = GroupedSearchPage.project(List.of(row));

        @SuppressWarnings("unchecked")
        Map<String, Object> member = ((List<Map<String, Object>>) projection.files().get(0).get("artifacts")).get(0);
        @SuppressWarnings("unchecked")
        Map<String, Object> served = (Map<String, Object>) member.get("rankExplanation");
        assertThat(new ArrayList<>(served.keySet())).containsExactly("ab", "zz");
    }

    @Test
    void reconstructionReturnsEveryFlatRowExactlyAndInCanonicalKeyOrder() {
        AgentNavigationResponse<RankedResult> response = interleaved();
        List<Map<String, Object>> flat = flatRows(response, DetailLevel.STANDARD, false);
        List<Map<String, Object>> rebuilt =
                GroupedPageReconstruction.flatRows(grouped(response, DetailLevel.STANDARD, false));
        assertThat(rebuilt).isEqualTo(flat);
        for (int i = 0; i < flat.size(); i++) {
            assertThat(new ArrayList<>(rebuilt.get(i).keySet()))
                    .as("row %d key order", i).containsExactlyElementsOf(flat.get(i).keySet());
        }
        assertThat(rebuilt).extracting(r -> r.get("id")).doesNotHaveDuplicates().hasSize(12);
    }

    @Test
    void everyEnvelopeKeyIsByteIdenticalToTheFlatPages() throws Exception {
        AgentNavigationResponse<RankedResult> response = interleaved();
        Map<String, Object> flat = parse(ResponseJson.toJson(SearchArtifactsTool.toPayload(response,
                new RenderControls(DetailLevel.STANDARD, false, GroupBy.NONE))));
        Map<String, Object> grouped = parse(ResponseJson.toJson(grouped(response, DetailLevel.STANDARD, false)));
        for (String key : ENVELOPE) {
            assertThat(MAPPER.writeValueAsString(grouped.get(key)))
                    .as("envelope key %s", key).isEqualTo(MAPPER.writeValueAsString(flat.get(key)));
        }
        List<String> flatKeys = new ArrayList<>(flat.keySet());
        flatKeys.removeAll(List.of("data", "dataDefaults"));
        List<String> groupedKeys = new ArrayList<>(grouped.keySet());
        groupedKeys.removeAll(List.of("files", "filesDefaults", "artifactDefaults"));
        assertThat(groupedKeys).as("the same envelope, in the same order").isEqualTo(flatKeys);
        assertThat(flat).as("followupHandles omission rule unchanged").doesNotContainKey("followupHandles");
        assertThat(grouped).doesNotContainKey("followupHandles");
    }

    // ------------------------------------------------------------------ module lift (FR-003)

    @Test
    void aUnanimousModulePairIsLiftedAndADisagreeingOneStaysOnTheMembers() {
        List<RankedResult> rows = List.of(
                row(1, "src/a/A.java", "core", 1, 9),
                row(2, "src/a/A.java", "core", 10, 19),
                row(3, "src/b/B.java", "core", 1, 9),
                row(4, "src/b/B.java", "web", 10, 19),
                row(5, "src/c/C.java", null, 1, 9),
                row(6, "src/c/C.java", "core", 10, 19));
        List<Map<String, Object>> files = files(grouped(response(rows), DetailLevel.STANDARD, false));
        assertThat(files.get(0)).containsEntry("module", "core").containsEntry("moduleSource", "DECLARED");
        assertThat(members(files.get(0))).allSatisfy(m ->
                assertThat(m).doesNotContainKeys("module", "moduleSource"));
        assertThat(files.get(1)).doesNotContainKeys("module", "moduleSource");
        assertThat(members(files.get(1))).extracting(m -> m.get("module")).containsExactly("core", "web");
        assertThat(files.get(2)).as("a member with no module defeats the lift").doesNotContainKey("module");
        assertThat(members(files.get(2)).get(0)).doesNotContainKey("module");
        assertThat(members(files.get(2)).get(1)).containsEntry("module", "core");
    }

    // ------------------------------------------------------------------ pathless rows

    @Test
    void pathlessAndBlankPathRowsAreEachTheirOwnFileObject() {
        List<RankedResult> rows = List.of(
                row(1, "src/a/A.java", "core", 1, 9),
                row(2, null, "core", null, null),
                row(3, "  ", "core", 3, 4),
                row(4, "src/a/A.java", "core", 10, 19),
                row(5, null, "core", null, null));
        AgentNavigationResponse<RankedResult> response = response(rows);
        List<Map<String, Object>> files = files(grouped(response, DetailLevel.STANDARD, false));
        assertThat(files).hasSize(4);
        assertThat(files.get(0)).containsEntry("path", "src/a/A.java");
        assertThat(ranks(files.get(0))).containsExactly(1, 4);
        assertThat(files.subList(1, 4)).extracting(f -> ranks(f).get(0)).containsExactly(2, 3, 5);
        assertThat(files.get(1)).doesNotContainKey("path");
        assertThat(files.get(3)).doesNotContainKey("path");
        // Diff-gate fold (Codex r1 I4): the blank path is its own file object, but the object keeps the
        // blank string, so the row reconstructs EXACTLY — the comparand is the unmodified flat rows.
        assertThat(files.get(2)).containsEntry("path", "  ");
        assertThat(GroupedPageReconstruction.flatRows(grouped(response, DetailLevel.STANDARD, false)))
                .as("every row, pathless and blank-path included, is rebuilt exactly")
                .isEqualTo(flatRows(response, DetailLevel.STANDARD, false));
    }

    // ------------------------------------------------------------------ carried verbatim (AS4, AS5)

    @Test
    void collapsedMembersRankExplanationAndFullDetailKeysAreCarried() {
        List<RankedResult> rows = new ArrayList<>(interleavedRows());
        RankedResult child = row(99, "src/a/A.java", "core", 30, 31);
        rows.set(0, rows.get(0).withMembers(List.of(child), 2));
        AgentNavigationResponse<RankedResult> response = response(rows);
        Map<String, Object> grouped = grouped(response, DetailLevel.FULL, true);
        Map<String, Object> first = members(files(grouped).get(0)).get(0);
        assertThat(first).containsKeys("members", "omittedMemberCount", "memberFollowupHandle", "rankExplanation");
        // Constant on every fixture row, so hoisted page-wide rather than lost.
        @SuppressWarnings("unchecked")
        Map<String, Object> defaults = (Map<String, Object>) grouped.get("artifactDefaults");
        assertThat(defaults).containsKeys("matchedFields", "explanation", "matchedTokens");
        assertThat(GroupedPageReconstruction.flatRows(grouped))
                .isEqualTo(flatRows(response, DetailLevel.FULL, true));
    }

    // ------------------------------------------------------------------ edges and hoisting

    @Test
    void anEmptyPageServesNoFilesKey() throws Exception {
        Map<String, Object> served = parse(ResponseJson.toJson(grouped(response(List.of()), DetailLevel.STANDARD, false)));
        assertThat(served).doesNotContainKeys("files", "data", "artifactDefaults", "filesDefaults");
    }

    @Test
    void memberConstantsArePageWideAndNoPerFileLayerExists() throws Exception {
        String served = ResponseJson.toJson(grouped(interleaved(), DetailLevel.STANDARD, false));
        Map<String, Object> page = parse(served);
        @SuppressWarnings("unchecked")
        Map<String, Object> defaults = (Map<String, Object>) page.get("artifactDefaults");
        assertThat(defaults).containsEntry("matchPhase", "EXACT").containsEntry("evidenceAvailable", true)
                .containsEntry("rangePrecision", "ARTIFACT_RANGE").containsEntry("coordinateSource", "PRIMARY_EVIDENCE");
        assertThat(served).doesNotContain("artifactsDefaults");
        assertThat(members(files(page).get(0)).get(0)).doesNotContainKeys("matchPhase", "evidenceAvailable");
    }

    @Test
    void blankPathsHoistedIntoFilesDefaultsReconstructFromTheServedBytes() throws Exception {
        // Opus r2: nine blank-path singletons and one real file give ten file objects, nine sharing
        // path = "  " — inside the 10% rule, so the served page hoists the blank path into filesDefaults.
        // Reconstruct from the served BYTES of both shapes and compare.
        List<RankedResult> rows = new ArrayList<>();
        rows.add(row(1, "src/a/A.java", "core", 1, 9));
        for (int i = 2; i <= 10; i++) {
            rows.add(row(i, "  ", "core", i, i + 5));
        }
        AgentNavigationResponse<RankedResult> response = response(rows);
        String groupedBytes = ResponseJson.toJson(grouped(response, DetailLevel.STANDARD, false));
        String flatBytes = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, new RenderControls(DetailLevel.STANDARD, false, GroupBy.NONE)));
        Map<String, Object> served = parse(groupedBytes);
        assertThat(files(served)).as("precondition: blank paths never group").hasSize(10);
        @SuppressWarnings("unchecked")
        Map<String, Object> filesDefaults = (Map<String, Object>) served.get("filesDefaults");
        assertThat(filesDefaults).as("precondition: the blank path is hoisted").containsEntry("path", "  ");

        assertThat(GroupedPageReconstruction.flatRowsFromWire(groupedBytes))
                .isEqualTo(GroupedPageReconstruction.flatRowsFromWire(flatBytes))
                .hasSize(10);
    }

    @Test
    void aServedPageWithEightOrMoreFilesCarriesFilesDefaultsAndReconstructsFromItsBytes() throws Exception {
        List<RankedResult> rows = new ArrayList<>();
        for (int i = 1; i <= 9; i++) {
            rows.add(row(i, "src/f/F" + i + ".java", "core", i, i + 5));
        }
        AgentNavigationResponse<RankedResult> response = response(rows);
        Map<String, Object> served = parse(ResponseJson.toJson(grouped(response, DetailLevel.STANDARD, false)));
        assertThat(served).as("precondition: >= 8 file objects hoist").containsKey("filesDefaults");
        @SuppressWarnings("unchecked")
        Map<String, Object> filesDefaults = (Map<String, Object>) served.get("filesDefaults");
        assertThat(filesDefaults).containsEntry("module", "core").containsEntry("moduleSource", "DECLARED");
        assertThat(files(served).get(0)).doesNotContainKey("module");
        // FR-006 step 1 exercised on the served bytes.
        assertThat(GroupedPageReconstruction.flatRows(served))
                .isEqualTo(parseRows(flatRows(response, DetailLevel.STANDARD, false)));
    }

    // ------------------------------------------------------------------ fixtures and helpers

    private static AgentNavigationResponse<RankedResult> interleaved() {
        return response(interleavedRows());
    }

    /** 12 rows over 4 files whose ranks interleave: file-major order is not rank order. */
    private static List<RankedResult> interleavedRows() {
        String[] pathOfRank = {null, "A", "B", "A", "C", "B", "A", "D", "C", "B", "A", "D", "C"};
        List<RankedResult> rows = new ArrayList<>();
        for (int rank = 1; rank <= 12; rank++) {
            String p = pathOfRank[rank];
            rows.add(row(rank, "src/" + p.toLowerCase() + "/" + p + ".java", "core", rank * 10, rank * 10 + 4));
        }
        return rows;
    }

    private static RankedResult row(int rank, String path, String module, Integer start, Integer end) {
        String id = "java.method:p.T" + rank + "#m()";
        SourceLocation location = path == null ? null
                : new SourceLocation(path, start, end, RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(id, id, "m" + rank, "p.T" + rank + ".m", MatchPhase.EXACT, rank,
                1.0 - rank / 100.0, List.of("name"), path, true, "Exact match", Confidence.EXACT, List.of("m"),
                "java.method", module, module == null ? null : ModuleSource.DECLARED, location, null, null);
    }

    private static AgentNavigationResponse<RankedResult> response(List<RankedResult> rows) {
        return new AgentNavigationResponse<>("gen-407-grouped", rows, rows.size() + " result(s)",
                rows.stream().map(RankedResult::artifactId).toList(), false, 4096, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(rows));
    }

    private static Map<String, Object> grouped(AgentNavigationResponse<RankedResult> response, DetailLevel level,
                                               boolean explain) {
        return SearchArtifactsTool.toPayload(response, new RenderControls(level, explain, GroupBy.FILE));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> flatRows(AgentNavigationResponse<RankedResult> response,
                                                      DetailLevel level, boolean explain) {
        return (List<Map<String, Object>>) SearchArtifactsTool.toPayload(response,
                new RenderControls(level, explain, GroupBy.NONE)).get("data");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> files(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get("files");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> members(Map<String, Object> file) {
        return (List<Map<String, Object>>) file.get("artifacts");
    }

    private static List<Integer> ranks(Map<String, Object> file) {
        return members(file).stream().map(m -> ((Number) m.get("rank")).intValue()).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) throws Exception {
        return MAPPER.readValue(json, LinkedHashMap.class);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> parseRows(List<Map<String, Object>> rows) throws Exception {
        return MAPPER.readValue(ResponseJson.toJsonRaw(rows), List.class);
    }
}
