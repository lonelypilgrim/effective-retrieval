package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 385 (T035-T040, FR-004/C4): a bound is reported on every surface that has a channel, and
 * on no surface where nothing was bounded.
 *
 * <p>Every case here drives a <b>live</b> call through {@link RetrievalService}. Constructing an
 * envelope directly and asserting its fields would test the record, not the wiring — and the wiring
 * is the whole of this requirement.
 *
 * <p>Each surface is driven with an input that trips a bound <b>on that surface</b>. The 20,000- and
 * 10,000-character archived queries never reach the bounded code through {@code search_artifacts},
 * because feature 384 reduces them first; there, 315 identical characters is the input that arrives
 * unreduced and still cannot be compiled.
 */
class QueryBoundReportSurfaceTest {

    @TempDir
    Path projectRoot;

    private static final RetrievalControls CONTROLS =
            new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true, Set.of(), Set.of());

    /** Below 384's 1,000-code-point guard, so it arrives unreduced; above the engine's tolerance. */
    private static final String PATHOLOGICAL_315 = "a".repeat(315);

    private RetrievalService service() {
        return QueryShapeBaselineFixture.fixtureService(projectRoot);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> completenessBounds(RelatedContextResponse response) {
        Map<String, Object> completeness = response.completeness();
        assertThat(completeness).as("a bounded packet must carry the completeness block").isNotNull();
        return (List<Map<String, Object>>) completeness.get("bounds");
    }

    private RelatedContextResponse relatedContext(String prompt) {
        return service().assembleRelatedContext(new RelatedContextRequest(prompt, List.of(), null,
                20, 10, 3, 1_000_000, 5, 3, false, false, "standard", List.of(), List.of()));
    }

    @Test
    void relatedContextReportsTheCodeAndTheStructuredCountsForAContainsTierSkip() {
        RelatedContextResponse response = relatedContext(PATHOLOGICAL_315);

        assertThat(response.diagnostics()).extracting(d -> d.code())
                .contains(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED);

        List<Map<String, Object>> bounds = completenessBounds(response);
        Map<String, Object> containsTier = bounds.stream()
                .filter(b -> SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED.equals(b.get("name")))
                .findFirst().orElseThrow();
        assertThat(containsTier.get("retained"))
                .as("the retained count has its OWN key: `limit` means the limit that applied, and a "
                        + "retained count written there reads as \"the limit was zero\"")
                .isEqualTo(0);
        // `limit` is present but NULL, not absent: feature 339 writes that key unconditionally and
        // already passes null for `maxResponseSize`, so omitting it would change the bytes of six
        // surfaces this feature does not touch. The wire strips nulls, so no agent sees the key —
        // what matters is that a retained count is not written into a slot that means "the limit".
        assertThat(containsTier.get("limit")).isNull();
        assertThat(containsTier.get("dropped")).as("both candidate clauses, never one").isEqualTo(2);
        // FR-008. The tier is skipped, NOT proven empty, and this number is the whole difference: it
        // states the condition a lost match would have had to satisfy. Read from a structured field,
        // not from prose, so an agent can act on it.
        assertThat(containsTier.get("minimumMatchingNameLength")).isEqualTo(315);
        assertThat(containsTier.get("relaxable"))
                .as("no caller control raises a clause ceiling; naming one that cannot is the "
                        + "dishonesty the roster exists to prevent")
                .isEqualTo(false);
    }

    @Test
    void relatedContextReportsBothBoundsWhenAQueryTripsTwo() {
        // The spec's multi-bound edge case, and it is not hypothetical: 29 of the 31 archived
        // determinization failures also exceed the text-scoring ceiling.
        String query = PATHOLOGICAL_315 + " " + QueryShapeBaselineFixture.distinctTokens(400);
        RelatedContextResponse response = relatedContext(query);

        assertThat(response.diagnostics()).extracting(d -> d.code())
                .contains(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED);
        assertThat(completenessBounds(response)).extracting(b -> b.get("name"))
                .contains(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED,
                        SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED);
    }

    @Test
    void aBoundedQueryThatMatchesNothingReturnsAnEmptyListWithItsReportAndNoInventedRow() {
        // The other spec edge case. The failure mode being excluded is a surface that, having been
        // told it may drop part of a query, fills the gap with something.
        RelatedContextResponse response = relatedContext(PATHOLOGICAL_315);

        assertThat(response.rankedResources()).isEmpty();
        assertThat(response.diagnostics()).extracting(d -> d.code())
                .contains(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED);
        assertThat(response.evidencePacket()).isEmpty();
    }

    @Test
    void theAgentSearchEnvelopeCarriesTheCodeAndTheCounts() {
        AgentNavigationResponse<RankedResult> response = service()
                .searchArtifactsForAgent(PATHOLOGICAL_315, null, null, CONTROLS);

        assertThat(response.diagnostics())
                .contains(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED);
        assertThat(response.queryBounds()).hasSize(2);
        assertThat(response.queryBounds().getFirst().reason())
                .isEqualTo(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED);
        assertThat(response.queryBounds().getFirst().retained()).isZero();
        assertThat(response.queryBounds().getFirst().dropped()).isEqualTo(2);
        assertThat(response.queryBounds().getFirst().minimumMatchingNameLength()).isEqualTo(315);
        assertThat(response.queryReduction())
                .as("315 code points is below 384's threshold, so this query arrived unreduced — "
                        + "which is why it reaches the bound at all")
                .isNull();
    }

    @Test
    void theSerializedAgentPayloadCarriesTheBoundsAnAgentActuallyReceives() {
        // The wire, not the record. The first implementation populated `queryBounds` on
        // AgentNavigationResponse and asserted it there — while `SearchArtifactsTool.toPayload`, which
        // builds what MCP and the CLI actually send, never wrote the key at all. FR-004 read as met
        // and no agent could see a single count. A test that reads the same object the production
        // code just built cannot catch that; only serializing can.
        AgentNavigationResponse<RankedResult> response = service()
                .searchArtifactsForAgent(PATHOLOGICAL_315, null, null, CONTROLS);
        String json = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        assertThat(json).contains("\"queryBounds\"");
        assertThat(json).contains("\"reason\":\"" + SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED + "\"");
        assertThat(json).contains("\"retained\":0");
        assertThat(json).contains("\"dropped\":2");
        assertThat(json).contains("\"minimumMatchingNameLength\":315");
    }

    @Test
    void theSerializedPayloadOmitsTheKeyEntirelyWhenNothingWasBounded() {
        // Not null, not []. An unconditional key would change the bytes of every response this
        // feature never touched — which the pre-feature golden would then fail, correctly.
        AgentNavigationResponse<RankedResult> response = service()
                .searchArtifactsForAgent("OrderService", null, null, CONTROLS);
        String json = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        assertThat(json).doesNotContain("queryBounds");
    }

    @Test
    void aSuccessfulQueryCarriesNoBoundKeyAtAllOnEitherSurface() {
        // Null, empty and "[]" must all be absent. A key written as null reads as "fine" to an agent
        // that is scanning for one, and it would also change the bytes of every response this feature
        // never touched.
        AgentNavigationResponse<RankedResult> agent = service()
                .searchArtifactsForAgent("OrderService", null, null, CONTROLS);
        assertThat(agent.queryBounds()).isEmpty();
        assertThat(agent.diagnostics())
                .as("no query_bound code may appear when nothing was bounded")
                .noneMatch(code -> code.startsWith("query_bound."));

        RelatedContextResponse related = relatedContext("OrderService placeOrder");
        assertThat(related.diagnostics()).extracting(d -> d.code())
                .noneMatch(code -> code.startsWith("query_bound."));
        if (related.completeness() != null && related.completeness().get("bounds") != null) {
            assertThat(completenessBounds(related)).extracting(b -> b.get("name"))
                    .noneMatch(name -> String.valueOf(name).startsWith("query_bound."));
        }
    }

    // ------------------------------------------------------------------ Feature 388 (T018/T019)

    /** The 388 fixture: the 384 artifacts plus one whose text matches the dense query's first word. */
    private RetrievalService serviceWithDenseMatch() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        List<Artifact> artifacts = new ArrayList<>(QueryGuardBaselineFixture.artifacts());
        String path = "src/main/java/com/example/dense/AaAn.java";
        artifacts.add(new Artifact("java.class:com.example.dense.AaAn", "java.class", "orders", "AaAn",
                "com.example.dense.AaAn", "summary of AaAn", "AaAn aaAn dense fixture", path, Map.of(),
                "fixture", "artifacts-1",
                List.of(new Evidence("fixture", path, 1, 40, "AaAn", "fixture", Confidence.EXACT))));
        lucene.index(artifacts, QueryShapeBaselineFixture.GENERATION);
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    private static RetrievalControls bothFilters(String queryMode) {
        RetrievalControls c = CONTROLS.withQueryFilters(new QueryFilters(Set.of(), Set.of(), Set.of(),
                Set.of(), TestScope.PROD, Set.of("**/*.java")));
        return queryMode == null ? c : c.withQueryMode(queryMode);
    }

    /**
     * {@code n} distinct four-letter lowercase words: one issued token each. The fixture's
     * {@code distinctTokens} words carry digits and issue TWO tokens each (the letter/digit boundary
     * splits), which is fine for "over the ceiling" and wrong for a count-exact cell.
     */
    private static String fourLetterWords(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                b.append(' ');
            }
            int v = i;
            char[] out = new char[4];
            for (int p = 3; p >= 0; p--) {
                out[p] = (char) ('a' + (v % 26));
                v /= 26;
            }
            b.append(out);
        }
        return b.toString();
    }

    /**
     * 341 issued tokens — below 385's cap, refused with two filters at HEAD. {@code OrderService}
     * issues THREE (the word and its two camel-case halves), so 338 words complete the count; the
     * bounds assertion below is what pins it, since a construction-cap record would appear at 342.
     */
    private static String threeHundredFortyOneTokens() {
        return "OrderService " + fourLetterWords(338);
    }

    /** 994 code points, 534 issued tokens: each four-letter camel word issues itself and its two halves. */
    static String denseUnderTheGuard() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 199; i++) {
            if (i > 0) {
                b.append(' ');
            }
            int a = i % 676;
            int c = (i * 7 + 13) % 676;
            b.append((char) ('a' + a / 26)).append((char) ('a' + a % 26))
                    .append((char) ('A' + c / 26)).append((char) ('a' + c % 26));
        }
        return b.toString();
    }

    @Test
    void theAgentSearchUnderTwoFiltersCarriesTheReCapOnTheRecordAndTheWire() {
        AgentNavigationResponse<RankedResult> response = service()
                .searchArtifactsForAgent(threeHundredFortyOneTokens(), null, null, bothFilters("verbatim"));

        assertThat(response.queryBounds()).containsExactly(QueryBound.capped(
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED, 340, 1));
        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED);
        assertThat(response.data()).as("OrderService is inside the retained prefix").isNotEmpty();

        String json = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
        assertThat(json).contains("\"reason\":\"" + SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED + "\"");
        assertThat(json).contains("\"retained\":340");
        assertThat(json).contains("\"dropped\":1");
    }

    @Test
    void aDenseQueryUnderTheGuardWithTwoFiltersIsBoundedOnTheDefaultPath() {
        // Finding 6: 994 code points pass 384's guard untouched under the default mode, and issue
        // 534 tokens. Two filters refused this at HEAD. The fixture's extra document matches the first
        // dense word, which is inside the retained 340-token prefix, so the row assertion is real.
        String dense = denseUnderTheGuard();
        assertThat(dense.codePointCount(0, dense.length())).isLessThanOrEqualTo(1_000);
        AgentNavigationResponse<RankedResult> response = serviceWithDenseMatch()
                .searchArtifactsForAgent(dense, null, null, bothFilters(null));

        assertThat(response.queryReduction()).as("arrived unreduced").isNull();
        assertThat(response.queryBounds()).containsExactly(
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED, 341, 193),
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED, 340, 1));
        assertThat(response.data()).extracting(RankedResult::id).contains("java.class:com.example.dense.AaAn");
    }

    private RelatedContextResponse relatedContext(String prompt, List<String> allowedKinds) {
        return service().assembleRelatedContext(new RelatedContextRequest(prompt, List.of(), null,
                20, 10, 3, 1_000_000, 5, 3, false, false, "standard", allowedKinds, List.of()));
    }

    @Test
    void theAssembleSeedSearchUnderAKindRestrictionReportsTheContentReCap() {
        // US2 AS4 / finding 9: allowedKinds is one parent clause on the seed search. At 388 a 1,200-token
        // prompt put the domain-core probe at exactly the ceiling, so 1,024 + 1 refused. Since 497 the
        // probe's wildcards are one nested conjunction that rewrite does not inline beside the parent, and
        // the engine's leaf count admits that one clause: the probe keeps its 385 record and no re-cap.
        // The content site's flat clauses are still inlined, so ITS re-cap is what this packet reports.
        RelatedContextResponse response = relatedContext(fourLetterWords(1_200), List.of("java.class"));

        assertThat(response.diagnostics()).extracting(d -> d.code())
                .contains(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED)
                .doesNotContain(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED);
        Map<String, Object> reCap = completenessBounds(response).stream()
                .filter(b -> SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED.equals(b.get("name")))
                .findFirst().orElseThrow();
        assertThat(reCap.get("retained")).isEqualTo(1_023);
        assertThat(reCap.get("dropped")).isEqualTo(1);
        Map<String, Object> construction = completenessBounds(response).stream()
                .filter(b -> SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED.equals(b.get("name")))
                .findFirst().orElseThrow();
        assertThat(construction.get("retained")).as("the 385 record keeps its own count").isEqualTo(1_020);
        assertThat(construction.get("dropped")).isEqualTo(180);
        // Ordering (339 FR-005b, found missing by the final review): within the search-extent bucket
        // names sort alphabetically, so a site's two records are ADJACENT (`…_filtered_capped` just
        // before `…_tokens_capped`), and every query-shape bound precedes the response-size controls —
        // an unlisted name would have sorted into the silent default bucket AFTER them, splitting the
        // site's report around an unrelated control.
        List<String> names = completenessBounds(response).stream().map(b -> (String) b.get("name")).toList();
        assertThat(names.indexOf(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED))
                .isEqualTo(names.indexOf(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED) - 1);
        // Precedence over the size controls is pinned non-vacuously in CompletenessRosterClosureTest;
        // this packet carries no size control, so asserting it here would run over an empty stream.
    }

    @Test
    void theAgentSearchUnderTwoFiltersCarriesTheProbeReCapOnTheRecordAndTheWire() {
        // Feature 497: one parent clause no longer refuses the identifier probe (its wildcards are a nested
        // conjunction, bounded by the engine's leaf count); two still do, and the re-cap keeps 1,021 - 2.
        // This is the served-surface pin of that site's pair, which the assemble test above can no longer
        // reach with its single kind restriction.
        AgentNavigationResponse<RankedResult> response = service()
                .searchArtifactsForAgent(fourLetterWords(1_200), null, null, bothFilters("verbatim"));

        assertThat(response.queryBounds()).contains(
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED, 1_020, 180),
                QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED, 1_019, 1));
        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED);
        String json = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));
        assertThat(json).contains("\"reason\":\"" + SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED + "\"");
        // Base emits the same reason with 1,018 / 2, so the values must be pinned on the wire too.
        assertThat(json).contains("\"retained\":1019");
        assertThat(json).doesNotContain("\"retained\":1018");
    }

    @Test
    void theSameAssemblePromptWithoutAKindRestrictionCarriesNoReCap() {
        RelatedContextResponse response = relatedContext(fourLetterWords(1_200), List.of());

        assertThat(response.diagnostics()).extracting(d -> d.code())
                .noneMatch(code -> code.endsWith("_filtered_capped"));
    }
}
