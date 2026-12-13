package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code --test-scope} must filter the GRAPH appendix, not only the lexical block.
 *
 * <p><b>Why.</b> ER's graph expansion is covering-test discovery: it seeds a {@code java.class} and
 * walks reverse {@code tests} edges. That is the right answer to "what tests cover this?" and the
 * wrong answer to "where is the bug?". Measured across the 43 Java tasks of SWE-bench Multilingual,
 * 72 of the 94 appendix rows resolve to TEST files. Once those rows began carrying a path they
 * consumed rank ahead of production code, and the paired MRR of a default search against
 * {@code --no-graph-expand} fell to 0 wins / 8 losses / 35 ties (p = 0.0078).
 *
 * <p>Before this change {@code --test-scope PROD} produced a byte-identical ranking with the
 * graph-injected test row still at rank 1: a documented filter that an entire result class ignored.
 *
 * <p>The filter runs BEFORE the appendix budget is spent, so a PROD-scoped query buys production
 * neighbours with the rows a test neighbour would otherwise have consumed.
 */
class GraphAppendixHonoursTestScopeTest {
    private final GraphExpansionReranker reranker = new GraphExpansionReranker(new GraphTraversalService());

    /** Subject with one production caller and one test caller. */
    private GraphSnapshot snapshot() {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        artifacts.put("java.class:Subject", artifact("java.class:Subject", "src/main/java/Subject.java"));
        artifacts.put("java.method:ProdCaller#call()",
                artifact("java.method:ProdCaller#call()", "src/main/java/ProdCaller.java"));
        artifacts.put("test.junit.method:SubjectTest#t()",
                artifact("test.junit.method:SubjectTest#t()", "src/test/java/SubjectTest.java"));
        List<Link> links = List.of(
                link("java.method:ProdCaller#call()", "java.class:Subject", "calls"),
                link("test.junit.method:SubjectTest#t()", "java.class:Subject", "tests"));
        return new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()), links);
    }

    private List<RankedResult> expand(TestScope scope) {
        RetrievalControls controls = RetrievalControls.defaults()
                .withGraphExpand(true)
                .withQueryFilters(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), scope, Set.of()));
        List<RankedResult> rows = List.of(seed("java.class:Subject", 0.9));
        return reranker.expand(rows, rows, Set.of(), null, snapshot(), controls).stream()
                .filter(r -> r.matchPhase() == MatchPhase.GRAPH)
                .toList();
    }

    @Test
    void prodScopeDropsTestScopedGraphRows() {
        List<RankedResult> graph = expand(TestScope.PROD);
        assertThat(graph).extracting(RankedResult::artifactId)
                .containsExactly("java.method:ProdCaller#call()");
    }

    @Test
    void testScopeKeepsOnlyTestScopedGraphRows() {
        List<RankedResult> graph = expand(TestScope.TEST);
        assertThat(graph).extracting(RankedResult::artifactId)
                .containsExactly("test.junit.method:SubjectTest#t()");
    }

    @Test
    void anyScopeKeepsBoth() {
        // The default is an explicit no-op: this is an opt-in filter, never a new default.
        List<RankedResult> graph = expand(TestScope.ANY);
        assertThat(graph).extracting(RankedResult::artifactId)
                .containsExactlyInAnyOrder("java.method:ProdCaller#call()",
                        "test.junit.method:SubjectTest#t()");
    }

    @Test
    void aNeighbourWithNoSourceLocationSurvivesProdScope() {
        // Absence of a location is not evidence of test scope; refusing it would silently drop
        // production neighbours that simply carry no coordinates.
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        artifacts.put("java.class:Subject", artifact("java.class:Subject", "src/main/java/Subject.java"));
        artifacts.put("java.method:Ghost#run()", artifact("java.method:Ghost#run()", ""));
        GraphSnapshot snap = new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()),
                List.of(link("java.method:Ghost#run()", "java.class:Subject", "calls")));
        RetrievalControls controls = RetrievalControls.defaults().withGraphExpand(true)
                .withQueryFilters(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(),
                        TestScope.PROD, Set.of()));
        List<RankedResult> rows = List.of(seed("java.class:Subject", 0.9));

        assertThat(reranker.expand(rows, rows, Set.of(), null, snap, controls))
                .filteredOn(r -> r.matchPhase() == MatchPhase.GRAPH)
                .extracting(RankedResult::artifactId)
                .containsExactly("java.method:Ghost#run()");
    }

    // ── fixtures ───────────────────────────────────────────────────────────────

    private static RankedResult seed(String artifactId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, score,
                List.of("id"), "src/main/java/Subject.java", true, "seed", Confidence.EXACT, List.of(),
                "java.class", "root", null, null, null);
    }

    private static Artifact artifact(String id, String sourceLocation) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", sourceLocation,
                Map.of(), "test", "generation-1",
                List.of(new Evidence("test", sourceLocation, null, null, id, "fixture", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", Confidence.EXACT);
        return new Link(source + "|" + type + "|" + target, source, target, type, Confidence.EXACT,
                "fixture", Map.of(), "test", "generation-1", List.of(evidence));
    }
}
