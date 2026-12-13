package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchContentTokens;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.review.LuceneReviewTargetSearch;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real shared consumers of the score-eligibility repair, including their later precision policies. */
class SearchScoreEligibilityServiceTest {
    private static final String GEN = "gen-431-service";
    private static final String QUERY = "orderservice listall";
    private static final String PROBE_ID = "java.class:com.example.UserOrderService";
    private static final String ARCHIVE_ID = "java.class:com.example.ListallArchive";
    private static final String BACKUP_ID = "java.class:com.example.ListallBackup";
    @TempDir Path projectRoot;
    private final List<RetrievalService> services = new ArrayList<>();

    @AfterEach
    void releaseServices() {
        services.forEach(RetrievalService::release);
    }

    @Test
    void rejectedMultiTokenProbeReachesSupportedBm25WithHonestServedConfidence() {
        Fixture fixture = wired(laneArtifacts(false), 0.7);
        var eligibleProbe = fixture.service().searchArtifactsForAgent(QUERY, null, null, controls(0.75));
        assertSingle(eligibleProbe, PROBE_ID, MatchPhase.PROBE, 0.75, Confidence.EXACT);
        assertThat(eligibleProbe.data().getFirst().explanation()).contains("type CONTAINS");

        var response = fixture.service().searchArtifactsForAgent(QUERY, null, null, controls(0.80));

        assertSingle(response, ARCHIVE_ID, MatchPhase.BM25, 1.0, Confidence.HEURISTIC);
        assertThat(response.data().getFirst().matchedFields()).containsExactly("searchableText");
        assertThat(fixture.lucene().search(QUERY, null, null, controls(0.80)))
                .singleElement().satisfies(row -> assertThat(row.confidence()).isEqualTo(Confidence.EXACT));
    }

    @Test
    void eligibleDuplicateKeepsItsRouteAndLaterConfidenceAndPhaseFiltersRemainAuthoritative() {
        String id = "java.class:com.example.LegacyOrderAdapter";
        Fixture fixture = wired(List.of(javaType("com.example.LegacyOrderAdapter", "LegacyOrderAdapter",
                "order", "src/main/java/LegacyOrderAdapter.java")), 0.7);

        assertSingle(fixture.service().searchArtifactsForAgent("order", null, null, controls(0.85)),
                id, MatchPhase.PROBE, 0.85, Confidence.EXACT);
        var repaired = fixture.service().searchArtifactsForAgent("order", null, null, controls(0.90));
        assertSingle(repaired, id, MatchPhase.BM25, 1.0, Confidence.HEURISTIC);
        assertThat(repaired.data().getFirst().matchedFields()).containsExactly("searchableText");
        assertThat(fixture.service().searchArtifactsForAgent("order", null, null,
                controls(0.90).withMinConfidence(Confidence.INFERRED)).data()).isEmpty();
        assertThat(fixture.service().searchArtifactsForAgent("order", null, null,
                controls(0.90).withPhaseFilter(Set.of(MatchPhase.BM25))).data()).isEmpty();
    }

    @Test
    void contentRowDoesNotSuppressFallbackOrGrantBm25ItsIntrinsicConfidence() {
        List<Artifact> artifacts = new ArrayList<>(laneArtifacts(false));
        artifacts.add(artifact("liquibase.changeset:schema", "liquibase.changeset", "SchemaEntry",
                "schema.entry", "unrelated schema text", "db/schema.xml",
                Map.of(SearchContentTokens.FIELD, List.of("orderservice"))));
        Fixture fixture = wired(artifacts, 0.7);

        var response = fixture.service().searchArtifactsForAgent(QUERY, null, null, controls(0.80));

        assertThat(response.generationId()).isEqualTo(GEN);
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("liquibase.changeset:schema", ARCHIVE_ID);
        assertThat(response.data()).extracting(RankedResult::matchPhase)
                .containsExactly(MatchPhase.CONTENT, MatchPhase.BM25);
        assertThat(response.data()).extracting(RankedResult::rank).containsExactly(1, 2);
        assertThat(response.data()).extracting(RankedResult::score).containsExactly(1.0, 1.0);
        assertThat(response.data()).extracting(RankedResult::confidence)
                .containsExactly(Confidence.EXACT, Confidence.HEURISTIC);
        assertThat(response.data().getFirst().matchedFields()).containsExactly("contentToken");
        assertThat(response.data().getFirst().matchedTokens()).containsExactly("orderservice");
        assertThat(fixture.service().searchArtifactsForAgent(QUERY, null, null,
                controls(0.80).withMinConfidence(Confidence.INFERRED)).data())
                .extracting(RankedResult::artifactId).containsExactly("liquibase.changeset:schema");
    }

    @Test
    void rescuedGenericOnlyDuplicateStillNeedsRecallFloorAndCanBeRemovedAfterTheFloor() {
        String id = "java.class:com.example.LegacyMethodAdapter";
        Fixture fixture = wired(List.of(javaType("com.example.LegacyMethodAdapter", "LegacyMethodAdapter",
                "method", "src/main/java/LegacyMethodAdapter.java")), 0.7);
        assertSingle(fixture.service().searchArtifactsForAgent("method", null, null, controls(0.85)),
                id, MatchPhase.PROBE, 0.85, Confidence.EXACT);

        var suppressed = fixture.service().searchArtifactsForAgent("method", null, null, controls(0.90));
        assertThat(suppressed.data()).isEmpty();
        assertThat(suppressed.diagnostics()).contains("retrieval.bm25_suppressed");
        var floored = fixture.service().searchArtifactsForAgent("method", null, null,
                controls(0.90).withRecallFloor(true));
        assertSingle(floored, id, MatchPhase.BM25, 1.0, Confidence.HEURISTIC);
        assertThat(floored.diagnostics()).contains(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
        var filtered = fixture.service().searchArtifactsForAgent("method", null, null,
                controls(0.90).withRecallFloor(true).withMinConfidence(Confidence.INFERRED));
        assertThat(filtered.data()).isEmpty();
        assertThat(filtered.diagnostics()).doesNotContain(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
    }

    @Test
    void excludingAnEligibleProbeLaterDoesNotStartAnotherSearchLane() {
        Fixture fixture = wired(laneArtifacts(false), 0.7);
        assertSingle(fixture.service().searchArtifactsForAgent(QUERY, null, null, controls(0.75)),
                PROBE_ID, MatchPhase.PROBE, 0.75, Confidence.EXACT);

        var excluded = fixture.service().searchArtifactsForAgent(QUERY, null, null,
                controls(0.75).withPhaseFilter(Set.of(MatchPhase.PROBE)));

        assertThat(excluded.data()).isEmpty();
        assertThat(excluded.pageInfo().total()).isZero();
    }

    @Test
    void eligibleDefaultProbeStillOwnsSeedDiscoveryAndReviewTargetResolution() {
        Fixture fixture = wired(seedArtifacts(false), 0.7);

        var seeds = fixture.service().seedSearch(QUERY, 1, Set.of("java.class"));
        assertThat(seeds.postPolicyHits()).extracting(RankedResult::artifactId).containsExactly(PROBE_ID);
        assertThat(seeds.postPolicyHits().getFirst().matchPhase()).isEqualTo(MatchPhase.PROBE);
        assertThat(seeds.postPolicyHits().getFirst().score()).isEqualTo(0.75);
        var packet = fixture.service().assembleRelatedContext(RelatedContextRequest.builder(QUERY)
                .maxArtifacts(1).allowedKinds(List.of("java.class")).build());
        assertThat(packet.generationId()).isEqualTo(GEN);
        assertThat(seedIds(packet)).containsExactly(PROBE_ID);
        assertThat(new LuceneReviewTargetSearch(fixture.lucene()).byName(QUERY, 5))
                .containsExactly(new Candidate(PROBE_ID, "java.class", "com.example.UserOrderService",
                        "src/main/java/UserOrderService.java", 1));
    }

    @Test
    void adjustedBelowDefaultProbeRevealsBoundedSupportedSeedsAndRealRelatedContext() {
        Fixture fixture = wired(seedArtifacts(true), 0.2);
        assertThat(RetrievalControls.defaults().minScore()).isEqualTo(0.25);
        var lowThreshold = fixture.lucene().search(QUERY, null, null, controls(0.0));
        assertThat(lowThreshold).extracting(RankedResult::artifactId).containsExactly(PROBE_ID);
        assertThat(lowThreshold.getFirst().score()).isEqualTo(0.75 * 0.2);

        var seeds = fixture.service().seedSearch(QUERY, 1, Set.of("java.class"));
        assertThat(seeds.postPolicyHits()).extracting(RankedResult::artifactId).containsExactly(ARCHIVE_ID);
        assertThat(seeds.postPolicyHits().getFirst().confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(seeds.postPolicyHits().getFirst().score()).isEqualTo(1.0);
        assertThat(fixture.service().seedSearch(QUERY, 2, Set.of("java.class")).postPolicyHits())
                .extracting(RankedResult::artifactId).containsExactly(ARCHIVE_ID, BACKUP_ID);
        assertThat(fixture.service().seedSearch(QUERY, 2, Set.of("java.method")).postPolicyHits()).isEmpty();
        var packet = fixture.service().assembleRelatedContext(RelatedContextRequest.builder(QUERY)
                .maxArtifacts(1).allowedKinds(List.of("java.class")).build());
        assertThat(packet.generationId()).isEqualTo(GEN);
        assertThat(seedIds(packet)).containsExactly(ARCHIVE_ID);
        assertThat(packet.rankedResources()).hasSize(1);
        assertThat(new LuceneReviewTargetSearch(fixture.lucene()).byName(QUERY, 1))
                .containsExactly(new Candidate(ARCHIVE_ID, "java.class", "com.example.ListallArchive",
                        "src/main/java/ListallArchive.java", 1));
    }

    private Fixture wired(List<Artifact> artifacts, double testFactor) {
        Path root = projectRoot.resolve("fixture-" + services.size());
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.configure(new ProjectProfile("fixture", root, List.of(), List.of(),
                Map.of("search", Map.of("testDerankingFactor", testFactor)), List.of(), Map.of(), null),
                diagnostic -> { throw new AssertionError("Unexpected fixture diagnostic: " + diagnostic); });
        lucene.index(artifacts, GEN);
        GraphSnapshotStore graphs = new GraphSnapshotStore();
        graphs.save(IndexingCoordinator.graphSnapshotPath(root), graphs.build(GEN, GEN, artifacts, List.of()));
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest(GEN, artifacts.size(),
                Map.of(), List.of(), List.of(), "2026-11-10T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                graphs, manifests, root).withFreshness("CURRENT");
        services.add(service);
        return new Fixture(lucene, service);
    }

    private static List<Artifact> laneArtifacts(boolean testProbe) {
        return List.of(javaType("com.example.UserOrderService", "UserOrderService",
                        "listall " + "unrelated ".repeat(200),
                        "src/" + (testProbe ? "test" : "main") + "/java/UserOrderService.java"),
                javaType("com.example.ListallArchive", "ListallArchive", "orderservice listall",
                        "src/main/java/ListallArchive.java"));
    }

    private static List<Artifact> seedArtifacts(boolean testProbe) {
        List<Artifact> artifacts = new ArrayList<>(laneArtifacts(testProbe));
        artifacts.add(javaType("com.example.ListallBackup", "ListallBackup", "orderservice listall",
                "src/main/java/ListallBackup.java"));
        return artifacts;
    }

    private static Artifact javaType(String qualifiedName, String name, String text, String path) {
        return artifact("java.class:" + qualifiedName, "java.class", name, qualifiedName, text, path, Map.of());
    }

    private static Artifact artifact(String id, String kind, String name, String qualifiedName, String text,
            String path, Map<String, Object> attributes) {
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name, text,
                path + ":L1", attributes, "fixture", GEN,
                List.of(new Evidence("fixture", path, 1, 1, name, "fixture declaration", Confidence.EXACT)));
    }

    private static RetrievalControls controls(double minScore) {
        return new RetrievalControls(minScore, 20, 32768, 8, 8, 200, true, Set.of(), Set.of())
                .withGraphExpand(false).withSubjectSeed(false);
    }

    private static void assertSingle(AgentNavigationResponse<RankedResult> response, String id,
            MatchPhase phase, double score, Confidence confidence) {
        assertThat(response.generationId()).isEqualTo(GEN);
        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly(id);
        assertThat(response.data().getFirst().matchPhase()).isEqualTo(phase);
        assertThat(response.data().getFirst().score()).isEqualTo(score);
        assertThat(response.data().getFirst().confidence()).isEqualTo(confidence);
        assertThat(response.data().getFirst().rank()).isEqualTo(1);
        assertThat(response.pageInfo().total()).isEqualTo(1);
        assertThat(response.pageInfo().returned()).isEqualTo(1);
        assertThat(response.pageInfo().hasMore()).isFalse();
    }

    private static List<String> seedIds(RelatedContextResponse packet) {
        return packet.rankedResources().stream()
                .filter(row -> row.whyRelated().contains("Discovered seed matching the prompt."))
                .map(row -> row.artifactId()).toList();
    }

    private record Fixture(LuceneArtifactSearch lucene, RetrievalService service) {}
}
