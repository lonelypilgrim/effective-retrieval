package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 091a service-level coverage: invalid-testScope diagnostic merge (C3), empty-result envelope,
 * omittedCount/hasMore under filter+maxResults (I3), filtered pagination round-trip (I2), and the
 * filter-aware cursor cross-filter rejection (C2).
 *
 * <p>Feature 091b (T014, T018): pathFilter narrowing, testScope∩pathFilter intersection,
 * unsatisfiable pathFilter envelope, paginated pathFilter total/returned/omitted, leading-slash/
 * all-malformed WARN + unsatisfiable bounded-empty, malformed-alongside-valid WARN + valid still applies.
 */
class RetrievalServiceQueryFilterTest {
    @TempDir
    Path projectRoot;

    private static final QueryFilters CLASS_ONLY =
            new QueryFilters(Set.of("java.class"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());
    private static final QueryFilters METHOD_ONLY =
            new QueryFilters(Set.of("java.method"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of());

    @Test
    void invalidTestScopeFlagMergesWarningDiagnosticAndComputesAnyResults() {
        RetrievalService service = service(classArtifacts(3, "generation-091a"));
        RetrievalControls anyControls = controls(20).withQueryFilters(QueryFilters.empty());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, "orders", anyControls, null, true);

        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_TEST_SCOPE);
        // Results equal the ANY computation (all three classes present).
        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.OrderService001",
                "java.class:com.example.OrderService002",
                "java.class:com.example.OrderService003");
    }

    @Test
    void unsatisfiableFilterReturnsEmptyBoundedEnvelopeWithoutError() {
        RetrievalService service = service(classArtifacts(3, "generation-091a"));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(20).withQueryFilters(METHOD_ONLY), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.pageInfo().total()).isZero();
        assertThat(response.pageInfo().returned()).isZero();
        assertThat(response.pageInfo().hasMore()).isFalse();
        assertThat(response.continuation()).isNull();
    }

    @Test
    void omittedCountAndHasMoreReflectFilteredSetUnderMaxResults() {
        // 5 classes + 5 methods indexed; filter to classes; page size 2 ⇒ total=5, returned=2, omitted=3.
        RetrievalService service = service(mixedArtifacts(5, "generation-091a"));

        AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(2).withQueryFilters(CLASS_ONLY), null);

        assertThat(page.pageInfo().total()).isEqualTo(5);
        assertThat(page.pageInfo().returned()).isEqualTo(2);
        assertThat(page.pageInfo().omittedCount()).isEqualTo(3);
        assertThat(page.pageInfo().hasMore()).isTrue();
        assertThat(page.data()).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.OrderService001", "java.class:com.example.OrderService002");
    }

    @Test
    void filteredPaginationRoundTripYieldsContiguousSliceOfFilteredSet() {
        RetrievalService service = service(mixedArtifacts(5, "generation-091a"));
        RetrievalControls controls = controls(2).withQueryFilters(CLASS_ONLY);

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls, null);
        AgentNavigationResponse<RankedResult> page2 = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls, page1.continuation().cursor());

        assertThat(page1.data()).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.OrderService001", "java.class:com.example.OrderService002");
        assertThat(page2.data()).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.OrderService003", "java.class:com.example.OrderService004");
        // No gap/dup between pages; both are class-only (no methods leaked in).
        assertThat(page1.data()).extracting(RankedResult::artifactId)
                .doesNotContainAnyElementsOf(page2.data().stream().map(RankedResult::artifactId).toList());
        assertThat(page2.data()).allSatisfy(r -> assertThat(r.artifactId()).startsWith("java.class:"));
    }

    @Test
    void cursorMintedUnderOneFilterSetIsRejectedUnderADifferentFilterSet() {
        RetrievalService service = service(mixedArtifacts(5, "generation-091a"));

        AgentNavigationResponse<RankedResult> classPage = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(2).withQueryFilters(CLASS_ONLY), null);
        String classCursor = classPage.continuation().cursor();

        // Replay the class cursor under method-only filters ⇒ mismatch, first page reset.
        AgentNavigationResponse<RankedResult> replayedDifferent = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(2).withQueryFilters(METHOD_ONLY), classCursor);
        assertThat(replayedDifferent.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(replayedDifferent.data()).extracting(RankedResult::artifactId).containsExactly(
                "java.method:com.example.OrderService001#m", "java.method:com.example.OrderService002#m");

        // Replay the class cursor with NO filters ⇒ also a mismatch.
        AgentNavigationResponse<RankedResult> replayedNone = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(2).withQueryFilters(QueryFilters.empty()), classCursor);
        assertThat(replayedNone.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);

        // Replay under the SAME filter set (reordered values) ⇒ accepted, honors offset.
        QueryFilters classReordered = new QueryFilters(Set.of("java.class"), Set.of(), Set.of(), Set.of(),
                TestScope.ANY, Set.of());
        AgentNavigationResponse<RankedResult> replayedSame = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(2).withQueryFilters(classReordered), classCursor);
        assertThat(replayedSame.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(replayedSame.data()).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.OrderService003", "java.class:com.example.OrderService004");
    }

    // ---- T014: pathFilter narrows agent response (091b) ----------------------------------------

    @Test
    void pathFilterNarrowsToGlobSurvivors() {
        // 3 classes: 2 in src/main/service/, 1 in src/main/repo/
        RetrievalService service = service(pathArtifacts("generation-091b"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/service/**"));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(20).withQueryFilters(filters), null);

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactlyInAnyOrder("java.class:service.A", "java.class:service.B");
        assertThat(response.pageInfo().total()).isEqualTo(2);
    }

    @Test
    void pathFilterAndTestScopeIntersect() {
        // 2 classes in service path (1 prod, 1 test), 1 class in repo path (prod).
        // pathFilter=**/service/** AND testScope=PROD ⇒ only the prod-service class.
        RetrievalService service = service(pathArtifactsWithTest("generation-091b"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.PROD,
                Set.of("**/service/**"));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(20).withQueryFilters(filters), null);

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:service.prod");
    }

    @Test
    void unsatisfiablePathFilterReturnsEmptyEnvelope() {
        RetrievalService service = service(pathArtifacts("generation-091b"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/nonexistent-subtree/**"));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(20).withQueryFilters(filters), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.pageInfo().total()).isZero();
        assertThat(response.pageInfo().returned()).isZero();
        assertThat(response.pageInfo().hasMore()).isFalse();
        assertThat(response.continuation()).isNull();
    }

    @Test
    void pathFilterPaginationYieldsCorrectTotalReturnedOmittedHasMore() {
        // 3 classes in service path: page size 2 ⇒ total=3, returned=2, omitted=1.
        RetrievalService service = service(pathArtifactsThreeService("generation-091b"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/service/**"));

        AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(2).withQueryFilters(filters), null);

        assertThat(page.pageInfo().total()).isEqualTo(3);
        assertThat(page.pageInfo().returned()).isEqualTo(2);
        assertThat(page.pageInfo().omittedCount()).isEqualTo(1);
        assertThat(page.pageInfo().hasMore()).isTrue();
    }

    // ---- T018: leading-slash / all-malformed WARN + bounded-empty (091b) -----------------------

    @Test
    void leadingSlashGlobEmitsWarnAndIsDropped() {
        // A leading-slash glob (/src/**) is MALFORMED ⇒ WARN + dropped.
        // With only malformed globs, the effective path set is unsatisfiable ⇒ total=0.
        RetrievalService service = service(pathArtifacts("generation-091b"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("/src/**"));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(20).withQueryFilters(filters), null);

        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_PATH_FILTER);
        // All-malformed non-empty pathFilter ⇒ unsatisfiable ⇒ NEVER match-all.
        assertThat(response.data()).isEmpty();
        assertThat(response.pageInfo().total()).isZero();
    }

    @Test
    void allMalformedPathFilterProducesUnsatisfiableBoundedEmpty() {
        RetrievalService service = service(pathArtifacts("generation-091b"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("/absolute/**", "/another/**"));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(20).withQueryFilters(filters), null);

        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_PATH_FILTER);
        assertThat(response.data()).isEmpty();
        assertThat(response.pageInfo().total()).isZero();
    }

    @Test
    void malformedGlobAlongsideValidGlobEmitsWarnAndValidStillApplies() {
        // /src/** (malformed) + **/service/** (valid) ⇒ WARN + only service-path artifacts survive.
        RetrievalService service = service(pathArtifacts("generation-091b"));
        QueryFilters filters = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("/absolute/**", "**/service/**"));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                null, "orders", controls(20).withQueryFilters(filters), null);

        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_PATH_FILTER);
        // Valid glob still applies ⇒ service-path artifacts survive.
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactlyInAnyOrder("java.class:service.A", "java.class:service.B");
    }

    private RetrievalService service(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, artifacts.getFirst().generationId());
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private List<Artifact> classArtifacts(int count, String generationId) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            artifacts.add(classArtifact(i, generationId));
        }
        return artifacts;
    }

    private List<Artifact> mixedArtifacts(int count, String generationId) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            artifacts.add(classArtifact(i, generationId));
            artifacts.add(methodArtifact(i, generationId));
        }
        return artifacts;
    }

    private Artifact classArtifact(int index, String generationId) {
        String suffix = String.format("%03d", index);
        String name = "OrderService" + suffix;
        Evidence evidence = new Evidence("filter-test", "src/main/" + name, index, index,
                "class " + name, "fixture", Confidence.EXACT);
        return new Artifact("java.class:com.example." + name, "java.class", "orders",
                name, "com.example." + name, "summary " + name, "OrderService " + name,
                "src/main/" + name + ".java:L" + index, Map.of(), "java-source", generationId, List.of(evidence));
    }

    private Artifact methodArtifact(int index, String generationId) {
        String suffix = String.format("%03d", index);
        String name = "OrderService" + suffix;
        Evidence evidence = new Evidence("filter-test", "src/main/" + name, index, index,
                "method " + name, "fixture", Confidence.EXACT);
        return new Artifact("java.method:com.example." + name + "#m", "java.method", "orders",
                name, "com.example." + name + ".m", "summary " + name, "OrderService " + name,
                "src/main/" + name + ".java:L" + index, Map.of(), "java-source", generationId, List.of(evidence));
    }

    private RetrievalControls controls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    // ---- pathFilter fixture helpers (T014/T018) ------------------------------------------------

    /** 2 classes in service path, 1 in repo path — all named "OrderService" for query match. */
    private List<Artifact> pathArtifacts(String generationId) {
        return List.of(
                pathArtifact("java.class:service.A", "java.class", "orders", "OrderServiceA",
                        "src/main/service/OrderServiceA.java", generationId),
                pathArtifact("java.class:service.B", "java.class", "orders", "OrderServiceB",
                        "src/main/service/OrderServiceB.java", generationId),
                pathArtifact("java.class:repo.C", "java.class", "orders", "OrderServiceC",
                        "src/main/repo/OrderServiceC.java", generationId));
    }

    /** 3 classes: prod-service, test-service, prod-repo (for testScope∩pathFilter). */
    private List<Artifact> pathArtifactsWithTest(String generationId) {
        return List.of(
                pathArtifact("java.class:service.prod", "java.class", "orders", "OrderServiceProd",
                        "src/main/service/OrderServiceProd.java", generationId),
                pathArtifact("java.class:service.test", "java.class", "orders", "OrderServiceTest",
                        "src/test/service/OrderServiceTest.java", generationId),
                pathArtifact("java.class:repo.prod", "java.class", "orders", "OrderServiceRepo",
                        "src/main/repo/OrderServiceRepo.java", generationId));
    }

    /** 3 classes in service path (for pathFilter pagination). */
    private List<Artifact> pathArtifactsThreeService(String generationId) {
        return List.of(
                pathArtifact("java.class:svc.1", "java.class", "orders", "OrderServiceOne",
                        "src/main/service/One.java", generationId),
                pathArtifact("java.class:svc.2", "java.class", "orders", "OrderServiceTwo",
                        "src/main/service/Two.java", generationId),
                pathArtifact("java.class:svc.3", "java.class", "orders", "OrderServiceThree",
                        "src/main/service/Three.java", generationId));
    }

    private Artifact pathArtifact(String id, String kind, String module, String name,
            String sourceLocation, String generationId) {
        Evidence evidence = new Evidence("path-filter-test", sourceLocation, 1, 1,
                "class " + name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, module, name, "com.example." + name, "summary " + name,
                "OrderService " + name, sourceLocation, Map.of(), "java-source", generationId,
                List.of(evidence));
    }
}
