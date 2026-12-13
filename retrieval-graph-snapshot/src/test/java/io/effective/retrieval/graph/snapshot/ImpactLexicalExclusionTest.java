package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 287 (AC-008/FR-020/FR-012/FR-010) — tier separation at the impact reverse-walk
 * chokepoint ({@code GraphTraversalService.findImpactedScoped}'s unrestricted branch).
 *
 * <p>Over a fixture graph carrying a {@code lexical.resolves_config_key} edge alongside a normal
 * {@code configures} edge: {@code includeLexical=false} MUST return a hop set byte-identical to the
 * SAME graph with the lexical edge removed. {@code includeLexical=true} MUST surface the lexical
 * neighbour.
 */
class ImpactLexicalExclusionTest {

    private final GraphTraversalService traversal = new GraphTraversalService();

    @Test
    void includeLexicalFalseIsByteIdenticalToGraphWithoutLexicalEdge() {
        GraphSnapshot withLexical = snapshot(List.of(
                link("java.class:Normal", "config.property:db.vfs.driver", "configures", Confidence.INFERRED),
                link("java.method:Dao#lookup()", "config.property:db.vfs.driver",
                        "lexical.resolves_config_key", Confidence.HEURISTIC)));
        GraphSnapshot withoutLexical = snapshot(List.of(
                link("java.class:Normal", "config.property:db.vfs.driver", "configures", Confidence.INFERRED)));

        ImpactTraversalResult withFlagOff = traversal.findImpacted(withLexical,
                "config.property:db.vfs.driver", 8, null, false);
        ImpactTraversalResult baseline = traversal.findImpacted(withoutLexical,
                "config.property:db.vfs.driver", 8, null, false);

        assertThat(withFlagOff.hops()).extracting(ImpactHop::artifactId)
                .containsExactlyElementsOf(baseline.hops().stream().map(ImpactHop::artifactId).toList());
        assertThat(withFlagOff.hops()).hasSize(1);
        assertThat(withFlagOff.hops().get(0).artifactId()).isEqualTo("java.class:Normal");
    }

    @Test
    void includeLexicalTrueSurfacesTheLexicalNeighbour() {
        GraphSnapshot withLexical = snapshot(List.of(
                link("java.class:Normal", "config.property:db.vfs.driver", "configures", Confidence.INFERRED),
                link("java.method:Dao#lookup()", "config.property:db.vfs.driver",
                        "lexical.resolves_config_key", Confidence.HEURISTIC)));

        ImpactTraversalResult result = traversal.findImpacted(withLexical,
                "config.property:db.vfs.driver", 8, null, true);

        assertThat(result.hops()).extracting(ImpactHop::artifactId)
                .containsExactlyInAnyOrder("java.class:Normal", "java.method:Dao#lookup()");
    }

    private GraphSnapshot snapshot(List<Link> links) {
        Set<String> seen = new LinkedHashSet<>();
        for (Link l : links) {
            seen.add(l.sourceId());
            seen.add(l.targetId());
        }
        List<Artifact> artifacts = seen.stream().map(MigrationFixtures::artifact).toList();
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts, links);
    }

    private Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("graph-test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                java.util.Map.of(), "graph-test", "generation-1", List.of(evidence));
    }
}
