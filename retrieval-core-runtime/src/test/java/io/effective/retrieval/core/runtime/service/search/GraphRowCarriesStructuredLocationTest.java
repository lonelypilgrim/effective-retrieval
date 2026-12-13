package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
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
 * A GRAPH row must carry the STRUCTURED {@link RankedResult#location()}, not only the flat
 * {@code sourceLocation} string.
 *
 * <p><b>Why this is not cosmetic.</b> Every rendered surface builds its {@code location} object
 * through {@link ArtifactRefFactory#compactRef(RankedResult)}, which reads {@code r.location()} and
 * ignores the flat string. The reranker populated the flat field and left the structured one null,
 * so every graph-expansion hit serialized as
 * {@code {"rangePrecision":"UNKNOWN","coordinateSource":"NONE"}} — no {@code path} — while the same
 * row asserted {@code evidenceAvailable: true}. A row cannot both claim evidence and publish no
 * coordinates.
 *
 * <p>Measured consequence: across the 43 Java tasks of SWE-bench Multilingual, all 94 GRAPH-phase
 * hits (52 {@code test.junit.method} + 42 {@code java.method}) carried no path, so graph expansion
 * contributed ZERO file-level results and an ER-graph-only arm scored 0.000 on every metric.
 */
class GraphRowCarriesStructuredLocationTest {
    private final GraphTraversalService traversal = new GraphTraversalService();
    private final GraphExpansionReranker reranker = new GraphExpansionReranker(traversal);
    private static final RetrievalControls ON = RetrievalControls.defaults().withGraphExpand(true);

    @Test
    void graphRowExposesItsPathThroughTheStructuredLocation() {
        GraphSnapshot snapshot = snapshot(
                link("java.method:Caller#run()", "java.class:Subject", "calls", Confidence.EXACT));
        List<RankedResult> rows = List.of(seed("java.class:Subject", 0.9));

        List<RankedResult> out = reranker.expand(rows, rows, Set.of(), null, snapshot, ON);

        RankedResult graphRow = out.stream()
                .filter(r -> r.matchPhase() == MatchPhase.GRAPH)
                .findFirst()
                .orElseThrow(() -> new AssertionError("expansion produced no GRAPH row"));

        assertThat(graphRow.sourceLocation()).isNotBlank();
        assertThat(graphRow.location())
                .as("the structured location is what every renderer reads")
                .isNotNull();
        assertThat(graphRow.location().path()).isEqualTo("src/Caller#run().java");
        assertThat(graphRow.location().coordinateSource()).isNotEqualTo(CoordinateSource.NONE);

        // The end-to-end guarantee: the rendered ref actually carries a path.
        Map<String, Object> rendered = ArtifactRefFactory.compactRef(graphRow);
        @SuppressWarnings("unchecked")
        Map<String, Object> location = (Map<String, Object>) rendered.get("location");
        assertThat(location).containsKey("path");
    }

    @Test
    void aGraphRowWithoutASourceLocationStaysHonestlyUnknown() {
        // No fabrication: a neighbour with no location must NOT gain one.
        Link l = link("java.method:Ghost#run()", "java.class:Subject", "calls", Confidence.EXACT);
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-1", "generation-1",
                List.of(artifact("java.class:Subject"), unlocatedArtifact("java.method:Ghost#run()")),
                List.of(l));
        List<RankedResult> rows = List.of(seed("java.class:Subject", 0.9));

        List<RankedResult> out = reranker.expand(rows, rows, Set.of(), null, snapshot, ON);

        RankedResult ghost = out.stream().filter(r -> r.matchPhase() == MatchPhase.GRAPH)
                .findFirst().orElseThrow();
        assertThat(ghost.evidenceAvailable()).isFalse();
        @SuppressWarnings("unchecked")
        Map<String, Object> loc = (Map<String, Object>) ArtifactRefFactory.compactRef(ghost).get("location");
        assertThat(loc).doesNotContainKey("path");
        assertThat(loc).containsEntry("coordinateSource", CoordinateSource.NONE.name());
    }

    // ── fixture helpers (copied verbatim from the sibling reranker tests) ──────

    private static RankedResult seed(String artifactId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, score,
                List.of("id"), "src/Seed.java", true, "seed", Confidence.EXACT, List.of(),
                "java.class", "root", null, null, null);
    }

    private GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), GraphRowCarriesStructuredLocationTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), GraphRowCarriesStructuredLocationTest::artifact);
        }
        return new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()), List.of(links));
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", "src/" + name + ".java",
                Map.of(), "test", "generation-1",
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture", Confidence.EXACT)));
    }

    /** Same shape, but with NO source location — the honest-unknown control. */
    private static Artifact unlocatedArtifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", "",
                Map.of(), "test", "generation-1",
                List.of(new Evidence("test", "", null, null, id, "no-location", Confidence.INFERRED)));
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", "generation-1", List.of(evidence));
    }
}
