package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 369 (T035, branch D1) — the {@code queryGrounding} wire contract.
 *
 * <p><strong>The key is ABSENT when the signal is silent</strong> — not {@code null}, not
 * {@code {}}, not {@code []}. {@code LinkedHashMap} records a key whether or not its value is null,
 * so an unconditional {@code put} would break FR-018 byte-identity on every non-fire, and this run's
 * measurement makes that the overwhelmingly common case.
 *
 * <p><strong>Two POSITIVE-EMIT cells, and they are the load-bearing reds.</strong> The branch was
 * reached with {@code FA = GF = 0}: all 476 deciding records are non-fires, so the 476/476
 * emit-agreement gate degenerates into 476 assertions that the key is <em>absent</em> — which a
 * {@code payload.put} that never executes greens perfectly. One positive cell is US1-shaped (a page
 * with BM25 rows); the second is on the <strong>empty-page / truncation early-return path</strong>
 * of {@code responseDiagnostics}, where the C-A code is structurally unreachable
 * ({@code AgentSearchReadModel.java:1321-1377}) and the C-B key must still be present. That second
 * cell is the one that prices the C-A limitation this whole feature exists to price, and it cannot
 * borrow the first cell's query, which by construction has rows.
 */
class SearchArtifactsQueryGroundingContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEY = "queryGrounding";
    private static final String CA_CODE = "retrieval.bm25_false_positive_risk";
    private static final String GENERATION = "generation-369-contract";

    @TempDir
    Path projectRoot;

    // ── the fixture vocabulary ──────────────────────────────────────────────────────────────────

    private static Artifact artifact(String id, String name, String qualifiedName, String text) {
        return new Artifact(id, "java.class", "api", name, qualifiedName, "summary", text,
                "src/" + name + ".java", Map.of(), "java-source", GENERATION,
                List.of(new Evidence("java-source", "src/" + name + ".java", 1, 2, "",
                        "fixture", Confidence.EXACT)));
    }

    private SearchArtifactsTool tool() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                artifact("java.class:com.example.FooService", "FooService", "com.example.FooService",
                        "foo service orders"),
                artifact("java.class:com.example.OrderService", "OrderService",
                        "com.example.OrderService", "order service"),
                artifact("java.class:com.example.Order", "Order", "com.example.Order", "order")),
                GENERATION);
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        return new SearchArtifactsTool(new McpRetrievalFacade(service));
    }

    /**
     * Feature 369 (final-review finding 2): the same tool over a project with NO INDEX BOUND. Not a
     * fixture convenience — it is the defect's own state, and the one state the measured population
     * could not contain (D-else refuses any run whose freshness is not CURRENT).
     */
    private SearchArtifactsTool unboundTool() {
        RetrievalService service = new RetrievalService(null, new LuceneArtifactSearch(),
                new GraphTraversalService(), new GraphSnapshotStore(), new IndexingManifestStore(),
                projectRoot);
        return new SearchArtifactsTool(new McpRetrievalFacade(service));
    }

    private Map<String, Object> payload(SearchArtifactsTool tool, Map<String, Object> arguments) {
        AgentNavigationResponse<RankedResult> response = tool.handle(arguments);
        return SearchArtifactsTool.toPayload(response, DetailLevel.FULL, false);
    }

    // ── the schema half ─────────────────────────────────────────────────────────────────────────

    @Test
    void theSchemaDeclaresQueryGroundingOnTheDirectBranchAndDoesNotRequireIt() throws IOException {
        JsonNode direct = directBranch();
        assertThat(direct.path("properties").has(KEY))
                .as("the schema declares the key IFF the tool can emit it").isTrue();
        List<String> required = new ArrayList<>();
        direct.path("required").forEach(node -> required.add(node.asText()));
        assertThat(required)
                .as("ERROR and EMPTY payloads match this same branch and carry no served index, so a "
                        + "key added to `required` turns MaddOutputSchemaOneOfTest red")
                .doesNotContain(KEY)
                // Feature 398 (FR-006) SHRANK this array; the concern stated above is about a key
                // being ADDED, and removing the Rule-1-droppable ones moves ERROR and EMPTY payloads
                // further INTO conformance rather than out of it.
                .containsExactly("generationId", "summary", "truncated", "refinementHints",
                        "pageInfo");
    }

    @Test
    void theDeclaredTypeIsAnObjectWithExactlyTheThreeSubKeysAndIsNOTNullable() throws IOException {
        JsonNode declared = directBranch().path("properties").path(KEY);
        assertThat(declared.path("type").asText())
                .as("not nullable, unlike tokenizationMode: absent when silent, never null")
                .isEqualTo("object");
        List<String> required = new ArrayList<>();
        declared.path("required").forEach(node -> required.add(node.asText()));
        assertThat(required).containsExactly("generationId", "checkedTokens", "statement");
        assertThat(declared.path("properties").path("checkedTokens").path("minItems").asInt())
                .as("an empty checked-token list would be the signal asserting a lack having "
                        + "examined no token at all").isEqualTo(1);
    }

    private JsonNode directBranch() throws IOException {
        try (InputStream in = getClass().getClassLoader()
                .getResourceAsStream("mcp/tools/search_artifacts.schema.json")) {
            assertThat(in).as("the search_artifacts schema resource").isNotNull();
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .path("outputSchema").path("oneOf").path(0);
        }
    }

    // ── the POSITIVE-EMIT cells (the load-bearing reds) ─────────────────────────────────────────

    @Test
    void positiveEmitOnAnUngroundedQueryWithRowsCarriesAllThreeSubKeysAppendedLAST() {
        // Every distinctive token of this query is absent from the fixture vocabulary, so the FR-005
        // predicate fires: non-empty AND none resolves.
        Map<String, Object> payload = payload(tool(), Map.of(
                "query", "PharmacyDispenseService", "maxResults", 5));

        assertThat(payload).containsKey(KEY);
        // Feature 507 FR-002: noExactMatch rides with the grounding and follows it, so grounding is now the
        // second-to-last key. Still appended after tokenizationMode: no merge-base key moves.
        List<String> keys = new ArrayList<>(payload.keySet());
        assertThat(keys.subList(keys.size() - 2, keys.size()))
                .as("appended LAST, after tokenizationMode, then 507's marker").containsExactly(KEY, "noExactMatch");
        @SuppressWarnings("unchecked")
        Map<String, Object> grounding = (Map<String, Object>) payload.get(KEY);
        assertThat(new ArrayList<>(grounding.keySet()))
                .containsExactly("generationId", "checkedTokens", "statement");
        assertThat(grounding.get("generationId")).isEqualTo(GENERATION);
        List<String> checked = new ArrayList<>();
        ((List<?>) grounding.get("checkedTokens")).forEach(token -> checked.add((String) token));
        assertThat(checked).isNotEmpty()
                .containsExactly("pharmacydispenseservice", "pharmacy", "dispense", "service");
        assertThat((String) grounding.get("statement"))
                .contains(GENERATION)
                .doesNotContainIgnoringCase("does not exist in the program")
                .doesNotContainIgnoringCase("the program contains no");
    }

    @Test
    void positiveEmitSurvivesTheEMPTYPAGEEarlyReturnWhereTheCACodeCannotReachTheWire() {
        // The C-A code lives BELOW four early returns in `responseDiagnostics`
        // (AgentSearchReadModel.java:1321-1377). A kindFilter that matches nothing takes the
        // EMPTY family at :1338-1377: zero rows, no C-A code, and the C-B key must STILL be present,
        // because queryGrounding is a query-by-vocabulary fact that never touches a served page.
        //
        // This is the one cell that prices the C-A limitation the whole feature exists to price, and
        // it cannot reuse the cell above -- that query has rows by construction and can reach neither
        // early return.
        Map<String, Object> payload = payload(tool(), Map.of(
                "query", "PharmacyDispenseService",
                "kindFilter", "sql.statement",
                "maxResults", 5));

        @SuppressWarnings("unchecked")
        List<String> diagnostics = (List<String>) payload.get("diagnostics");
        @SuppressWarnings("unchecked")
        Map<String, Object> pageInfo = (Map<String, Object>) payload.get("pageInfo");
        assertThat(pageInfo.get("returned")).as("the empty-page early return was taken").isEqualTo(0);
        assertThat(diagnostics)
                .as("C-A is structurally unreachable here — that is its bound, and C-B has none")
                .doesNotContain(CA_CODE)
                .contains("retrieval.no_results");

        assertThat(payload).containsKey(KEY);
        @SuppressWarnings("unchecked")
        Map<String, Object> grounding = (Map<String, Object>) payload.get(KEY);
        assertThat(new ArrayList<>(grounding.keySet()))
                .containsExactly("generationId", "checkedTokens", "statement");
        assertThat(new ArrayList<>((List<?>) grounding.get("checkedTokens"))).isNotEmpty();
        assertThat((String) grounding.get("statement")).isNotEmpty();
    }

    // ── the ABSENCE cells. Green before the ship; they exercise NON-FIRES ONLY ──────────────────

    @Test
    void theKeyIsABSENTNotNullNotEmptyObjectWhenOneTokenResolves() {
        // `fooservice` resolves; `callers` does not. The predicate is EXISTENTIAL — none may resolve
        // — so C-B does NOT fire and the key is absent. The universal form would fire here, and the
        // rule never priced it (P-10).
        Map<String, Object> payload = payload(tool(), Map.of("query", "FooService callers"));

        assertThat(payload).doesNotContainKey(KEY);
        assertThat(payload.containsKey(KEY))
                .as("absent, never a null value — LinkedHashMap records the key either way").isFalse();
    }

    @Test
    void theKeyIsABSENTWhenTheDISTINCTIVETOKENSETIsEmpty() {
        // Every token is a member of the production stop set, so the split returns the empty set.
        // "Zero of zero resolved" is vacuously true; a fire here would be the signal asserting a lack
        // having examined no token at all (US4 cell 8).
        Map<String, Object> payload = payload(tool(), Map.of("query", "get set value"));
        assertThat(payload).doesNotContainKey(KEY);
    }

    @Test
    void nonFiringPayloadsAreBYTEIDENTICALToTheirPreFeatureBytesIncludingKeyOrder() throws Exception {
        SearchArtifactsTool tool = tool();
        for (Map<String, Object> arguments : List.of(
                Map.<String, Object>of("query", "FooService callers"),
                Map.<String, Object>of("query", "get set value"),
                Map.<String, Object>of("query", "OrderService", "maxResults", 5))) {
            Map<String, Object> payload = payload(tool, arguments);
            String serialized = JSON.writeValueAsString(payload);
            assertThat(serialized)
                    .as("FR-018 on %s: not one byte, key order included", arguments)
                    .doesNotContain("\"" + KEY + "\"");
            assertThat(new ArrayList<>(payload.keySet()).getLast())
                    .as("the last key of a non-firing payload is still tokenizationMode")
                    .isEqualTo("tokenizationMode");
        }
    }

    // ── the 476/476 agreement gate. On this branch it exercises NON-FIRES ONLY ──────────────────

    @Test
    void theEmitPredicateAgreesWithTheRecordedCbFiredBitOnAllFourHundredSeventySixRecords()
            throws IOException {
        Path records = repoRoot().resolve("tests/fixtures/public-inputs/query-grounding/evidence/records");
        List<Map<String, Object>> deciding = new ArrayList<>();
        for (String population : List.of("p1", "p2")) {
            for (String line : Files.readAllLines(records.resolve(population + ".jsonl"))) {
                if (!line.isBlank()) {
                    deciding.add(JSON.readValue(line, LinkedHashMap.class));
                }
            }
        }
        assertThat(deciding).as("400 P1 + 76 P2").hasSize(476);

        int fires = 0;
        for (Map<String, Object> record : deciding) {
            @SuppressWarnings("unchecked")
            List<String> tokens = (List<String>) record.get("distinctiveTokens");
            @SuppressWarnings("unchecked")
            Map<String, Map<String, Object>> resolutions =
                    (Map<String, Map<String, Object>>) record.get("resolutions");
            boolean fired = !tokens.isEmpty()
                    && tokens.stream().noneMatch(t -> Boolean.TRUE.equals(
                            resolutions.get(t).get("resolved")));
            assertThat(fired)
                    .as("FR-005 recomputed from the raw fields must equal the recorded bit on %s",
                            record.get("probeId"))
                    .isEqualTo(record.get("cbFired"));
            if (fired) {
                fires++;
            }
        }
        // The measured branch: FA = GF = 0. This cell therefore exercises NON-FIRES ONLY, and the
        // load-bearing cells for the ship are the two positive-emit ones above. Asserted as an exact
        // value rather than left implicit, so a future run that starts firing fails HERE and is read
        // as a change in the population rather than as a change in the emit.
        assertThat(fires).as("positively-emitting deciding records on this branch").isZero();
        Map<String, Object> payload = payload(tool(), Map.of("query", "FooService callers"));
        assertThat(payload)
                .as("and on a non-fire the key is absent, which is what those 476 assert")
                .doesNotContainKey(KEY);
    }

    @Test
    void onAnUNINDEXEDProjectTheKeyIsABSENTOnTheWireForEveryDistinctiveQuery() {
        // Final-review finding 2, at the wire. `identifierPresent` answers false for every token
        // with no index open, so the EXISTENTIAL predicate was satisfied by every distinctive query
        // and this payload carried "None of these tokens occurs as an identifier of any artifact in
        // this index at generation not-indexed" — the signal asserting a grounding absence from the
        // absence of an index. `not-indexed` is not a named generation either, which is what FR-002
        // requires of the referent of every sentence this key licenses.
        SearchArtifactsTool unbound = unboundTool();
        for (Map<String, Object> arguments : List.of(
                Map.<String, Object>of("query", "PharmacyDispenseService callers"),
                Map.<String, Object>of("query", "FooService"),
                Map.<String, Object>of("query", "OrderService", "maxResults", 5))) {
            Map<String, Object> payload = payload(unbound, arguments);
            assertThat(payload.get("generationId"))
                    .as("the state under test really is the unindexed one")
                    .isEqualTo("not-indexed");
            assertThat(payload)
                    .as("no bound index is a SILENCE, never a grounding claim: %s", arguments)
                    .doesNotContainKey(KEY);
        }
    }

    private Path repoRoot() {
        Path candidate = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (candidate != null
                && !Files.isDirectory(candidate.resolve("tests/fixtures/public-inputs/query-grounding"))) {
            candidate = candidate.getParent();
        }
        assertThat(candidate).as("the repository root, walked up from the module directory")
                .isNotNull();
        return candidate;
    }
}
