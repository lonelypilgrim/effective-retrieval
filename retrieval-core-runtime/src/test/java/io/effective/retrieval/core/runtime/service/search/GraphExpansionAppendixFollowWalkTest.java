package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 526 (FR-003, FR-006; US1 AS6, AS7): the appendix walks a plugin-declared link in reverse, from a handler seed
 * to its routes, with the algorithm unchanged: the per-seed quota, the 319 budget fill, the global cap, the seed window
 * and the kind guard all apply to the new rows exactly as to any other candidate.
 */
class GraphExpansionAppendixFollowWalkTest {

    private static final String HANDLED_BY = "acme.route.handled_by";
    private static final String HANDLER = "java.method:com.acme.OrderEvents#onOrder()";
    private static final RetrievalControls ON = RetrievalControls.defaults().withGraphExpand(true);

    private final GraphTraversalService traversal = new GraphTraversalService();
    private final GraphExpansionReranker following = new GraphExpansionReranker(traversal, Set.of(HANDLED_BY));
    private final GraphExpansionReranker frozenOnly = new GraphExpansionReranker(traversal, Set.of());

    private static String route(int i) {
        return "acme.route:src/main/resources/routes.xml#order-" + i;
    }

    private static List<Link> sixRoutes() {
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            links.add(link(route(i), HANDLER, HANDLED_BY, Confidence.INFERRED));
        }
        return links;
    }

    @Test
    void aHandlerSeedServesAllSixRoutesThroughTheQuotaAndTheBudgetFill() {
        List<RankedResult> rows = List.of(seed(HANDLER, 1.0));

        List<RankedResult> appendix = following.expand(rows, rows, Set.of(), null, snapshot(sixRoutes()), ON);

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly(route(0), route(1), route(2), route(3), route(4), route(5));
        assertThat(appendix).extracting(RankedResult::score).containsOnly(0.85);
        assertThat(appendix).extracting(RankedResult::matchPhase).containsOnly(MatchPhase.GRAPH);
        assertThat(appendix).extracting(RankedResult::explanation)
                .containsOnly("graph-expanded from " + HANDLER + " via " + HANDLED_BY + " (INFERRED)");
    }

    @Test
    void withoutTheDeclarationTheSameSeedServesNothing() {
        List<RankedResult> rows = List.of(seed(HANDLER, 1.0));

        assertThat(frozenOnly.expand(rows, rows, Set.of(), null, snapshot(sixRoutes()), ON)).isEmpty();
    }

    @Test
    void graphExpandOffServesNothingEvenWithTheDeclaration() {
        List<RankedResult> rows = List.of(seed(HANDLER, 1.0));

        assertThat(following.expand(rows, rows, Set.of(), null, snapshot(sixRoutes()),
                RetrievalControls.defaults().withGraphExpand(false))).isEmpty();
    }

    @Test
    void aHandlerOutsideTheSeedWindowServesNothing() {
        List<RankedResult> rows = new ArrayList<>();
        for (int i = 0; i < GraphExpansionReranker.MAX_SEEDS; i++) {
            rows.add(seed("java.class:com.acme.Lexical" + (char) ('A' + i), 1.0));
        }
        rows.add(seed(HANDLER, 0.5));

        assertThat(following.expand(rows, rows, Set.of(), null, snapshot(sixRoutes()), ON)).isEmpty();
    }

    @Test
    void anActiveKindFilterWithoutTheRouteKindDropsTheRoutes() {
        List<RankedResult> rows = List.of(seed(HANDLER, 1.0));

        assertThat(following.expand(rows, rows, Set.of("java.method"), null, snapshot(sixRoutes()), ON)).isEmpty();
        assertThat(following.expand(rows, rows, Set.of("acme.route"), null, snapshot(sixRoutes()), ON))
                .hasSize(6);
    }

    @Test
    void exactNeighboursThatFillTheGlobalCapPushAnInferredRouteOut() {
        List<Link> links = new ArrayList<>();
        List<RankedResult> rows = new ArrayList<>();
        int callerSeeds = GraphExpansionReranker.MAX_INJECTED / GraphExpansionReranker.MAX_PER_SEED;
        for (int s = 0; s < callerSeeds; s++) {
            String target = "java.method:com.acme.Svc" + s + "#run()";
            rows.add(seed(target, 1.0));
            for (int c = 0; c < GraphExpansionReranker.MAX_PER_SEED; c++) {
                links.add(link("java.method:com.acme.Caller" + s + c + "#call()", target, "calls", Confidence.EXACT));
            }
        }
        rows.add(seed(HANDLER, 1.0));
        links.add(link(route(0), HANDLER, HANDLED_BY, Confidence.INFERRED));

        List<RankedResult> capped = following.expand(rows, rows, Set.of(), null, snapshot(links), ON);
        List<RankedResult> roomy = following.expand(rows.subList(1, rows.size()), rows.subList(1, rows.size()),
                Set.of(), null, snapshot(links), ON);

        assertThat(capped).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(capped).extracting(RankedResult::artifactId).doesNotContain(route(0));
        assertThat(capped).extracting(RankedResult::score).containsOnly(1.0);
        assertThat(roomy).extracting(RankedResult::artifactId).contains(route(0));
        assertThat(roomy).hasSize(GraphExpansionReranker.MAX_INJECTED - GraphExpansionReranker.MAX_PER_SEED + 1);
    }

    private static RankedResult seed(String artifactId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, score,
                List.of("id"), "src/Seed.java", true, "seed", Confidence.EXACT, List.of(),
                artifactId.substring(0, artifactId.indexOf(':')), "root", null, null, null);
    }

    private static GraphSnapshot snapshot(List<Link> links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), GraphExpansionAppendixFollowWalkTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), GraphExpansionAppendixFollowWalkTest::artifact);
        }
        return new GraphSnapshotStore().build("generation-1", "generation-1", new ArrayList<>(artifacts.values()),
                links);
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        String path = kind.equals("acme.route") ? "src/main/resources/routes.xml" : "src/main/java/Fixture.java";
        return new Artifact(id, kind, "root", name, name, "summary", "", path, Map.of(), "test", "generation-1",
                List.of(new Evidence("test", path, 1, 1, id, "fixture", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/main/resources/routes.xml", 3, 3, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", "generation-1", List.of(evidence));
    }
}
