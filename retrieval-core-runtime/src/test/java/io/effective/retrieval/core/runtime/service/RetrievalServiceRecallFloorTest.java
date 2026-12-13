package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 295 (FR-008/FR-009/SC-002): end-to-end recall floor through {@link RetrievalService}.
 */
class RetrievalServiceRecallFloorTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-295";
    private static final String QUERY = "NoSuchOpenmrsMethodXYZ";

    @Test
    void mainPathFlooredEmitsDiagnosticWhenWouldBeEmpty() {
        RetrievalService service = wired(floorFixture());
        RetrievalControls floored = controls().withRecallFloor(true);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(QUERY, null, null, floored);

        assertThat(response.data()).hasSize(2);
        assertThat(response.data()).allSatisfy(r ->
                assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC));
        assertThat(response.diagnostics())
                .containsExactly(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED,
                        "retrieval.bm25_false_positive_risk");
        assertThat(response.refinementHints()).extracting(RefinementHint::reason)
                .contains(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
        RefinementHint hint = response.refinementHints().stream()
                .filter(h -> SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED.equals(h.reason()))
                .findFirst()
                .orElseThrow();
        // Feature 390 (FR-011a): the issued-term reference, never the raw query text.
        assertThat(hint.suggestedPatch())
                // The ISSUED terms: the lowercased token plus its camelCase constituents, in issue order.
                .containsEntry("queryTerms", java.util.List.of("nosuchopenmrsmethodxyz", "no", "such", "openmrs", "method", "xyz"))
                .containsEntry("keptCount", 2)
                .doesNotContainKeys("query", "queryTermsOmitted");
    }

    @Test
    void recallFloorPlusMinConfidenceReEmptiesHonestlyWithoutDiagnostic() {
        RetrievalService service = wired(floorFixture());
        RetrievalControls controls = controls().withRecallFloor(true).withMinConfidence(Confidence.INFERRED);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(QUERY, null, null, controls);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
        assertThat(response.refinementHints()).extracting(RefinementHint::reason)
                .doesNotContain(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
    }

    @Test
    void recallFloorFalseIsByteIdenticalToDefault() {
        RetrievalService service = wired(floorFixture());

        AgentNavigationResponse<RankedResult> defaultOff =
                service.searchArtifactsForAgent(QUERY, null, null, controls());
        AgentNavigationResponse<RankedResult> explicitOff =
                service.searchArtifactsForAgent(QUERY, null, null, controls().withRecallFloor(false));

        assertThat(explicitOff.data()).isEqualTo(defaultOff.data());
        assertThat(explicitOff.diagnostics()).isEqualTo(defaultOff.diagnostics());
        assertThat(explicitOff.refinementHints()).isEqualTo(defaultOff.refinementHints());
        assertThat(defaultOff.data()).isEmpty();
        assertThat(defaultOff.diagnostics()).containsExactly("retrieval.bm25_suppressed");
    }

    @Test
    void recallFloorWithSurvivorsEmitsNoRecallFloorDiagnostic() {
        RetrievalService service = wired(mixedSupportFixture());
        RetrievalControls floored = controls().withRecallFloor(true);

        AgentNavigationResponse<RankedResult> off =
                service.searchArtifactsForAgent("savePatient", null, null, controls());
        AgentNavigationResponse<RankedResult> on =
                service.searchArtifactsForAgent("savePatient", null, null, floored);

        assertThat(on.data()).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(off.data().stream().map(RankedResult::artifactId).toList());
        assertThat(on.diagnostics()).isEqualTo(off.diagnostics());
        assertThat(on.refinementHints()).extracting(RefinementHint::reason)
                .doesNotContain(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED);
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, java.util.Set.of(), java.util.Set.of());
    }

    private RetrievalService wired(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GEN);
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-07-05T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                manifestStore, projectRoot);
    }

    @Test
    void recallFloorDoesNotApplyToPathExcludedAllProbe() {
        RetrievalService service = indexedForProbe(floorFixture());
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("src/test/**"));
        RetrievalControls floored = controls().withRecallFloor(true).withQueryFilters(filters);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(QUERY, null, null, floored);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics())
                .as("FR-009: probe must not pass recallFloor=true (would falsely claim path_excluded_all)")
                .doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(response.diagnostics())
                .as("BM25-only matches suppressed on probe without floor — not a path-exclusion signal")
                .containsExactly("retrieval.no_results");
    }

    @Test
    void recallFloorDoesNotApplyToGraphSeedReSearch() {
        // FR-009 (graph-seed sibling of the probe test): with a kindFilter active, the graph-expansion
        // seed re-search (RetrievalService :1443) strips the kind and re-suppresses; it MUST pass
        // recallFloor=false. The seed here is a suppressible java.method BM25 match for QUERY whose reverse
        // `tests` neighbour is a test.junit.method. With the floor correctly OFF at the seed, the seed
        // suppresses to empty ⇒ nothing to expand from ⇒ no injected neighbour. If recallFloor leaked to
        // the seed (true), the seed would be rescued to HEURISTIC and its neighbour would be graph-injected
        // — so this asserts the absence of that injection (fails if the seed site is reverted to
        // effective.recallFloor()).
        Artifact seed = method("java.method:com.acme.security.AccessGuard#authorizeUser()", "authorizeUser",
                "authorize user lookup method handle", "src/main/java/AccessGuard.java");
        Artifact neighbour = new Artifact("test.junit.method:com.acme.AccessGuardTest#verifiesGuard()",
                "test.junit.method", "module", "verifiesGuard", "com.acme.AccessGuardTest.verifiesGuard",
                "summary verifiesGuard", "coverage probe junit verifies guard",
                "src/test/java/AccessGuardTest.java", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/test/java/AccessGuardTest.java", 1, 1, "", "fixture",
                        Confidence.EXACT)));
        Link tests = new Link(
                "test.junit.method:com.acme.AccessGuardTest#verifiesGuard()|tests|" + seed.id(),
                "test.junit.method:com.acme.AccessGuardTest#verifiesGuard()", seed.id(), "tests",
                Confidence.EXACT, "fixture", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/test/java/AccessGuardTest.java", 1, 1, "", "fixture",
                        Confidence.EXACT)));
        RetrievalService service = wiredWithGraph(List.of(seed, neighbour), List.of(tests));
        RetrievalControls floored = controls().withRecallFloor(true).withGraphExpand(true);

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent(QUERY, "test.junit.method", null, floored);

        assertThat(response.data())
                .as("FR-009: graph-seed re-search must not floor — the suppressed seed injects no neighbour")
                .isEmpty();
        assertThat(response.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.GRAPH);
    }

    private RetrievalService wiredWithGraph(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-07-05T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private RetrievalService indexedForProbe(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GEN);
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-07-05T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                manifestStore, projectRoot).withFreshness("CURRENT");
    }

    /** All-BM25 unsupported rows — default suppresses to empty; recall floor keeps them. */
    private static List<Artifact> floorFixture() {
        return List.of(
                method("java.method:com.acme.security.AccessGuard#authorizeUser()", "authorizeUser",
                        "authorize user lookup method handle", "src/main/java/AccessGuard.java"),
                method("java.method:com.acme.security.AccessGuard#hasPrivilege()", "hasPrivilege",
                        "check privilege lookup method guard", "src/main/java/AccessGuard.java"));
    }

    /** One supported + one unsupported BM25 row — floor is a no-op (US3). */
    private static List<Artifact> mixedSupportFixture() {
        return List.of(
                method("java.method:com.acme.security.AccessGuard#authorizeUser()", "authorizeUser",
                        "authorize user lookup method handle", "src/main/java/AccessGuard.java"),
                method("java.method:com.acme.api.PatientServiceImpl#savePatient(Patient)", "savePatient",
                        "persist patient aggregate savePatient", "src/main/java/PatientServiceImpl.java"));
    }

    private static Artifact method(String id, String name, String searchableText, String sourceLocation) {
        String qualified = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.method", "module", name, qualified, "summary " + name,
                searchableText, sourceLocation, Map.of(), "test", GEN,
                List.of(new Evidence("test", sourceLocation, 1, 1, "", "fixture", Confidence.EXACT)));
    }
}
