package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Feature 413: the trivial path is known from the pinned snapshot, not from an edge or a budget. */
class TraverseSelfTargetTest {
    private static final String ID = "java.method:p.A#a()";
    private static final String LOCATION = "src/A.java:L3-L6";
    private static final Artifact ARTIFACT = new Artifact(ID, "java.method", "p", "a", "p.A#a()",
            "fixture", "fixture", LOCATION, Map.of(), "test", "g", List.of(
                    new Evidence("test", "src/A.java", 3, 6, "a", "fixture", Confidence.EXACT)));

    @ParameterizedTest
    @EnumSource(RetrievalService.TraverseDirection.class)
    void knownIsolatedSelfIgnoresEdgeScopeAndZeroWorkBudget(RetrievalService.TraverseDirection direction) {
        Harness h = new Harness();
        RetrievalService.TraverseResult result = h.run(ID, direction);
        assertSelf(result, LOCATION);
        assertThat(result.freshness()).isEqualTo("FRESH");
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.callerVia()).isEmpty();
        assertThat(result.callerConfidences()).isEmpty();
        assertThat(h.adjacencyReads).isZero();
        assertThat(h.loads).isEqualTo(1);
    }

    @Test
    void knownSelfWithWorkAvailableStillDoesNotOpenAdjacency() {
        Harness h = new Harness();
        h.budget = 100;
        assertSelf(h.run(ID), LOCATION);
        assertThat(h.adjacencyReads).isZero();
    }

    @Test
    void pinnedGraphPresenceWinsOverMissingArtifactLookup() {
        Harness h = new Harness();
        h.lookupPresent = false;
        assertSelf(h.run(ID), "");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 10})
    void lookupPresenceCannotFabricateASelfPathMissingFromTheSnapshot(int budget) {
        Harness h = new Harness();
        h.graph = new GraphSnapshotStore().build("g", "g", List.of(), List.of());
        h.budget = budget;
        RetrievalService.TraverseResult result = h.run(ID);
        assertThat(result.paths()).isEmpty();
        assertThat(result.truncated()).isEqualTo(budget == 0);
        assertThat(result.diagnostics()).isEqualTo(budget == 0
                ? List.of("trace.search_budget_exhausted") : List.of());
        assertThat(result.whyNot().code()).isEqualTo("missing_endpoint");
    }

    @Test
    void driftReadThroughRetainsFreshnessAndItsDiagnostic() {
        Harness h = new Harness();
        h.freshness = "PARTIAL";
        h.drift = true;
        RetrievalService.TraverseResult result = h.run(ID);
        assertSelf(result, LOCATION);
        assertThat(result.freshness()).isEqualTo("PARTIAL");
        assertThat(result.diagnostics()).containsExactly("chain.generation_drift");
    }

    @ParameterizedTest
    @ValueSource(strings = {IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM, IndexDiagnosticCodes.CENSUS_MISSING})
    void readThroughPosturesDoNotPromoteFreshness(String code) {
        Harness h = new Harness();
        h.freshness = code.equals(IndexDiagnosticCodes.CENSUS_MISSING) ? "INVALID" : "PARTIAL";
        h.diagnostics = List.of(diagnostic(code));
        RetrievalService.TraverseResult result = h.run(ID);
        assertSelf(result, LOCATION);
        assertThat(result.freshness()).isEqualTo(h.freshness);
        assertThat(result.diagnostics()).containsExactly(code);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOT_INDEXED", "STALE"})
    void freshnessShortCircuitsStillRunBeforeTheSelfShortcut(String freshness) {
        Harness h = new Harness();
        h.freshness = freshness;
        RetrievalService.TraverseResult result = h.run(ID);
        assertThat(result.paths()).isEmpty();
        assertThat(result.freshness()).isEqualTo(freshness);
        assertThat(result.diagnostics()).containsExactly(freshness.equals("NOT_INDEXED")
                ? "retrieval.not_indexed" : "retrieval.stale_generation");
        assertThat(h.loads).isZero();
    }

    @Test
    void unwiredAndBlankQueriesDoNotLoadTheSnapshot() {
        Harness h = new Harness();
        h.wired = false;
        assertThat(h.run(ID).paths()).isEmpty();
        assertThat(h.run(ID).diagnostics()).containsExactly("retrieval.not_indexed");
        assertThat(h.run(" ").diagnostics()).containsExactly("traverse.invalid_artifact_id");
        assertThat(h.loads).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM, IndexDiagnosticCodes.CENSUS_MISSING})
    void failedReadThroughLoadsDegradeBeforeReturningASelfPath(String code) {
        Harness h = new Harness();
        h.freshness = code.equals(IndexDiagnosticCodes.CENSUS_MISSING) ? "INVALID" : "PARTIAL";
        h.diagnostics = List.of(diagnostic(code));
        h.failLoad = true;
        RetrievalService.TraverseResult result = h.run(ID);
        assertThat(result.paths()).isEmpty();
        assertThat(result.freshness()).isEqualTo(h.freshness);
        assertThat(result.diagnostics()).isEqualTo(code.equals(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM)
                ? List.of("retrieval.stale_generation", code) : List.of(code));
    }

    @Test
    void aFreshLoadFailureStillPropagates() {
        Harness h = new Harness();
        h.failLoad = true;
        assertThatThrownBy(() -> h.run(ID)).isInstanceOf(IllegalStateException.class)
                .hasMessage("unreadable snapshot");
    }

    @Test
    void publicServiceReturnsTheSamePathFromARealSavedIsolatedArtifact(@TempDir Path root) {
        RetrievalService service = TraverseGolden326Fixture.healthy(root).withTraceNodeBudget(0);
        String isolated = TraverseGolden326Fixture.ISOLATED;
        RetrievalService.TraverseResult result = service.traverse(new RetrievalService.TraverseQuery(
                isolated, isolated, 1, 1, Set.of(), RetrievalService.TraverseDirection.FORWARD));
        assertThat(result.paths()).hasSize(1);
        assertThat(result.paths().getFirst().artifactIds()).containsExactly(isolated);
        assertThat(result.paths().getFirst().hopCount()).isZero();
        assertThat(result.paths().getFirst().totalConfidence()).isEqualTo(1.0);
        assertThat(result.truncated()).isFalse();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.whyNot()).isNull();
    }

    private static void assertSelf(RetrievalService.TraverseResult result, String location) {
        assertThat(result.paths()).containsExactly(new RetrievalService.TraversePath(
                List.of(ID), List.of(), 0, 1.0, List.of(location), List.of()));
        assertThat(result.truncated()).isFalse();
        assertThat(result.whyNot()).isNull();
        assertThat(result.diagnostics()).doesNotContain("trace.search_budget_exhausted");
    }

    private static Diagnostic diagnostic(String code) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "fixture diagnostic", List.of(), null,
                List.of(), null, "g", "test");
    }

    private static final class Harness implements TraverseReadModel.ServiceCallbacks {
        GraphSnapshot graph = new GraphSnapshotStore().build("g", "g", List.of(ARTIFACT), List.of());
        String freshness = "FRESH";
        List<Diagnostic> diagnostics = List.of();
        boolean wired = true;
        boolean drift;
        boolean lookupPresent = true;
        boolean failLoad;
        int budget;
        int loads;
        int adjacencyReads;

        RetrievalService.TraverseResult run(String id) {
            return run(id, RetrievalService.TraverseDirection.FORWARD);
        }

        RetrievalService.TraverseResult run(String id, RetrievalService.TraverseDirection direction) {
            return new TraverseReadModel(this).traverseWithSnapshot(new RetrievalService.TraverseQuery(
                    id, id, 1, 1, Set.of("no_matching_relation"), direction)).result();
        }

        public boolean isWired() { return wired; }
        public RetrievalStatus status() { return new RetrievalStatus("g", "g", freshness, diagnostics); }
        public String freshness() { return freshness; }
        public List<String> freshnessDiagnostics() { return List.of("retrieval.not_indexed"); }
        public boolean driftDetectedOnLoad() { return drift; }
        public int traceNodeBudget() { return budget; }
        public Optional<Artifact> artifactById(String id) {
            return lookupPresent && ID.equals(id) ? Optional.of(ARTIFACT) : Optional.empty();
        }
        public GraphSnapshot loadGraphSnapshot() {
            loads++;
            if (failLoad) throw new IllegalStateException("unreadable snapshot");
            return (GraphSnapshot) Proxy.newProxyInstance(GraphSnapshot.class.getClassLoader(),
                    new Class<?>[] {GraphSnapshot.class}, (proxy, method, args) -> {
                        if (Set.of("linksFrom", "linksTo", "neighborsIn", "neighborsOut").contains(method.getName())) {
                            adjacencyReads++;
                        }
                        return method.invoke(graph, args);
                    });
        }
    }
}
