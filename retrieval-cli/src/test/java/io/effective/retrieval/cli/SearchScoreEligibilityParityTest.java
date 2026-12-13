package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.GetArtifactTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real tool handling and CLI dispatch, with independent expected outcomes before wire parity. */
class SearchScoreEligibilityParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GEN = "gen-431-parity";
    private static final String PROBE_ID = "java.class:com.example.UserOrderService";
    private static final String FALLBACK_ID = "java.class:com.example.ListallArchive";
    private static final String DUPLICATE_ID = "java.class:com.example.LegacyOrderAdapter";
    private static final List<String> PAGE_IDS = List.of(
            "java.class:com.example.LegacyOrderAdapterA",
            "java.class:com.example.LegacyOrderAdapterB",
            "java.class:com.example.LegacyOrderAdapterC");

    @TempDir Path root;
    private LuceneArtifactSearch lucene;
    private RetrievalService service;

    @AfterEach
    void releaseOwnedFixture() {
        if (service != null) {
            service.release();
        } else if (lucene != null) {
            lucene.close();
        }
    }

    @Test
    void ineligibleMultiTokenProbeAllowsTheSameSupportedFallbackOnBothTransports() throws Exception {
        wire(List.of(
                artifact(PROBE_ID, "UserOrderService", "com.example.UserOrderService",
                        "listall " + "unrelated ".repeat(200)),
                artifact(FALLBACK_ID, "ListallArchive", "com.example.ListallArchive", "orderservice listall")));

        assertSearch("orderservice listall", 0.75, 20, null, PROBE_ID, MatchPhase.PROBE,
                0.75, Confidence.EXACT, 1, 1, List.of("nameNormalized", "searchableText"));
        assertSearch("orderservice listall", 0.80, 20, null, FALLBACK_ID, MatchPhase.BM25,
                1.0, Confidence.HEURISTIC, 1, 1, List.of("searchableText"));
        assertFollowup(PROBE_ID);
        assertFollowup(FALLBACK_ID);
    }

    @Test
    void eligibleBm25DuplicateSurvivesAndEligibleProbeStillWinsOnBothTransports() throws Exception {
        wire(List.of(artifact(DUPLICATE_ID, "LegacyOrderAdapter", "com.example.LegacyOrderAdapter", "order")));

        assertSearch("order", 0.85, 20, null, DUPLICATE_ID, MatchPhase.PROBE,
                0.85, Confidence.EXACT, 1, 1, List.of("name", "qualifiedName"));
        assertSearch("order", 0.90, 20, null, DUPLICATE_ID, MatchPhase.BM25,
                1.0, Confidence.HEURISTIC, 1, 1, List.of("searchableText"));
        assertFollowup(DUPLICATE_ID);
    }

    @Test
    void repairedDuplicatePagesRetainAllThreeKnownIdsAndResolvableFollowups() throws Exception {
        List<Artifact> artifacts = new ArrayList<>();
        for (String suffix : List.of("A", "B", "C")) {
            String name = "LegacyOrderAdapter" + suffix;
            artifacts.add(artifact("java.class:com.example." + name, name, "com.example." + name, "order"));
        }
        wire(artifacts);
        RetrievalControls zero = new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());

        // Identical populated BM25 fields give three equal scores; ID order is the independent oracle.
        assertThat(lucene.servedTokenizationMode()).isEqualTo("identifier-aware");
        assertThat(lucene.issuedQueryTokens("order")).containsExactly("order");
        assertThat(lucene.issuedQueryTokens("order!")).containsExactly("order");
        List<RankedResult> probes = lucene.search("order", null, null, zero);
        assertThat(probes).extracting(RankedResult::artifactId).containsExactlyElementsOf(PAGE_IDS);
        assertThat(probes).allSatisfy(row -> {
            assertThat(row.matchPhase()).isEqualTo(MatchPhase.PROBE);
            assertThat(row.score()).isEqualTo(0.85);
        });
        List<RankedResult> lexical = lucene.search("order!", null, null, zero);
        assertThat(lexical).extracting(RankedResult::artifactId).containsExactlyElementsOf(PAGE_IDS);
        assertThat(lexical).allSatisfy(row -> {
            assertThat(row.matchPhase()).isEqualTo(MatchPhase.BM25);
            assertThat(row.score()).isEqualTo(1.0);
            assertThat(row.matchedFields()).containsExactly("searchableText");
        });

        List<String> observed = new ArrayList<>();
        String cursor = null;
        for (int index = 0; index < PAGE_IDS.size(); index++) {
            AgentNavigationResponse<RankedResult> page = assertSearch("order", 0.90, 1, cursor,
                    PAGE_IDS.get(index), MatchPhase.BM25, 1.0, Confidence.HEURISTIC,
                    index + 1, 3, List.of("searchableText"));
            observed.add(page.data().getFirst().artifactId());
            cursor = page.pageInfo().cursor();
            if (index < 2) {
                assertThat(cursor).isNotBlank();
            } else {
                assertThat(cursor).isNull();
            }
            assertFollowup(PAGE_IDS.get(index));
        }
        assertThat(observed).containsExactlyElementsOf(PAGE_IDS).doesNotHaveDuplicates();
    }

    private AgentNavigationResponse<RankedResult> assertSearch(String query, double minScore,
            int maxResults, String cursor, String id, MatchPhase phase, double score,
            Confidence confidence, int rank, int total, List<String> fields) throws Exception {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("query", query);
        input.put("minScore", minScore);
        input.put("maxResults", maxResults);
        input.put("maxResponseSize", 32768);
        input.put("kindFilter", List.of("java.class"));
        input.put("moduleFilter", "orders");
        input.put("graphExpand", false);
        input.put("subjectSeed", false);
        input.put("detailLevel", "full");
        input.put("includeRankExplanation", true);
        List<String> args = new ArrayList<>(List.of("search", query,
                "--min-score", Double.toString(minScore), "--max-results", Integer.toString(maxResults),
                "--max-response-size", "32768", "--kind", "java.class", "--module", "orders",
                "--no-graph-expand", "--no-subject-seed", "--detailLevel", "full", "--explain",
                "--format", "json"));
        if (cursor != null) {
            input.put("cursor", cursor);
            args.addAll(List.of("--cursor", cursor));
        }

        var mcp = new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(input);
        var cli = CliTestFixture.run(new RetrievalCliFacade(service), args.toArray(String[]::new));
        assertThat(mcp.generationId()).isEqualTo(GEN);
        assertThat(mcp.data()).extracting(RankedResult::artifactId).containsExactly(id);
        RankedResult row = mcp.data().getFirst();
        assertThat(row.matchPhase()).isEqualTo(phase);
        assertThat(row.score()).isEqualTo(score);
        assertThat(row.confidence()).isEqualTo(confidence);
        assertThat(row.rank()).isEqualTo(rank);
        assertThat(row.matchedFields()).containsExactlyElementsOf(fields);
        assertThat(row.evidenceAvailable()).isTrue();
        assertThat(mcp.pageInfo().total()).isEqualTo(total);
        assertThat(mcp.pageInfo().returned()).isEqualTo(1);
        assertThat(mcp.pageInfo().hasMore()).isEqualTo(rank < total);
        assertThat(mcp.pageInfo().omittedCount()).isEqualTo(total - rank);
        assertThat(mcp.truncated()).isFalse();

        assertThat(cli.exitCode()).as(cli.stderr()).isZero();
        assertThat(cli.stderr()).isEmpty();
        JsonNode payload = JSON.readTree(cli.stdout());
        assertThat(payload.path("generationId").asText()).isEqualTo(GEN);
        assertThat(payload.path("data").size()).isEqualTo(1);
        JsonNode wireRow = payload.path("data").get(0);
        assertThat(wireRow.path("id").asText()).isEqualTo(id);
        assertThat(wireRow.path("matchPhase").asText()).isEqualTo(phase.name());
        assertThat(wireRow.path("score").asDouble()).isEqualTo(score);
        assertThat(wireRow.path("rank").asInt()).isEqualTo(rank);
        assertThat(wireRow.path("rankExplanation").path("confidence").asText()).isEqualTo(confidence.name());
        assertThat(payload.path("pageInfo").path("total").asInt()).isEqualTo(total);
        assertThat(payload.path("pageInfo").path("returned").asInt()).isEqualTo(1);
        assertThat(payload.path("pageInfo").path("hasMore").asBoolean()).isEqualTo(rank < total);
        assertThat(payload.path("pageInfo").path("cursor").asText(null)).isEqualTo(mcp.pageInfo().cursor());
        assertThat(cli.stdout().getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(32768);
        assertThat(cli.stdout().stripTrailing())
                .isEqualTo(ResponseJson.toJson(SearchArtifactsTool.toPayload(mcp, DetailLevel.FULL, true)));
        return mcp;
    }

    private void assertFollowup(String id) throws Exception {
        var mcp = new GetArtifactTool(new McpRetrievalFacade(service)).handle(Map.of("artifactId", id));
        assertThat(mcp.error()).isNull();
        assertThat(mcp.result().id()).isEqualTo(id);
        assertThat(mcp.result().generationId()).isEqualTo(GEN);
        assertThat(mcp.generation().artifactGenerationId()).isEqualTo(GEN);
        assertThat(mcp.generation().graphGenerationId()).isEqualTo(GEN);
        var cli = CliTestFixture.run(new RetrievalCliFacade(service), "get", id, "--format", "json");
        assertThat(cli.exitCode()).as(cli.stderr()).isZero();
        assertThat(cli.stderr()).isEmpty();
        JsonNode payload = JSON.readTree(cli.stdout());
        assertThat(payload.path("result").path("id").asText()).isEqualTo(id);
        assertThat(payload.path("result").path("generationId").asText()).isEqualTo(GEN);
        assertThat(payload.path("generation").path("artifactGenerationId").asText()).isEqualTo(GEN);
        assertThat(payload.path("generation").path("graphGenerationId").asText()).isEqualTo(GEN);
        assertThat(cli.stdout().stripTrailing()).isEqualTo(ResponseJson.toJson(GetArtifactTool.toPayload(mcp)));
    }

    private void wire(List<Artifact> artifacts) {
        lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GEN);
        GraphSnapshotStore graph = new GraphSnapshotStore();
        graph.save(IndexingCoordinator.graphSnapshotPath(root), graph.build(GEN, GEN, artifacts, List.of()));
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest(GEN, artifacts.size(),
                Map.of(), List.of(), List.of(), "2026-11-10T00:00:00Z"));
        service = new RetrievalService(null, lucene, new GraphTraversalService(), graph, manifests, root);
    }

    private static Artifact artifact(String id, String name, String qualifiedName, String text) {
        String path = "src/main/java/" + qualifiedName.replace('.', '/') + ".java";
        Evidence evidence = new Evidence("eligibility-fixture", path, 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, qualifiedName, "summary " + name,
                text, path + ":L1", Map.of(), "eligibility-fixture", GEN, List.of(evidence));
    }
}
