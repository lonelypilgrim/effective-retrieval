package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LexicalLinkTypes;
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
 * Feature 287 (AC-015/FR-024) — {@code graphExpand} MUST NEVER cross a {@code lexical.*} edge.
 *
 * <p>Enforced structurally: {@link GraphExpansionReranker#SCOPED_LINK_TYPES} lists only pre-existing,
 * non-{@code lexical.} framework edge types, and the reranker's seed expansion is scoped to exactly that
 * set ({@code graphTraversal.findImpacted(snapshot, seed, MAX_HOPS, SCOPED_LINK_TYPES)}). A direct
 * assertion on the constant guards against a future edit silently adding a {@code lexical.*} member.
 */
class GraphExpandLexicalExclusionTest {

    private final GraphTraversalService traversal = new GraphTraversalService();
    private final GraphExpansionReranker reranker = new GraphExpansionReranker(traversal);
    private static final RetrievalControls ON = RetrievalControls.defaults().withGraphExpand(true);

    @Test
    void scopedLinkTypesNeverContainsALexicalMember() {
        assertThat(GraphExpansionReranker.SCOPED_LINK_TYPES)
                .noneMatch(type -> type.startsWith(LexicalLinkTypes.NAMESPACE));
    }

    @Test
    void appendixNeverCrossesALexicalEdgeEvenWhenOneIsReachableFromTheSeed() {
        // Seed S has BOTH a normal `calls` reverse edge (should surface) AND a `lexical.resolves_config_key`
        // reverse edge (must NOT surface, even though it is depth-1 reachable from the seed).
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:S", "calls", Confidence.EXACT),
                link("java.method:Dao#lookup()", "java.class:S",
                        LexicalLinkTypes.NAMESPACE + "resolves_config_key", Confidence.HEURISTIC));

        List<RankedResult> appendix = expand(seeds(seed("java.class:S", 1.0)), snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:Caller");
        assertThat(appendix).extracting(RankedResult::artifactId)
                .doesNotContain("java.method:Dao#lookup()");
    }

    private List<RankedResult> expand(List<RankedResult> rows, GraphSnapshot snapshot,
            RetrievalControls controls) {
        return reranker.expand(rows, rows, Set.of(), null, snapshot, controls);
    }

    private static List<RankedResult> seeds(RankedResult... rows) {
        return List.of(rows);
    }

    private static RankedResult seed(String artifactId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, score,
                List.of("id"), "src/Seed.java", true, "seed", Confidence.EXACT, List.of(),
                "java.class", "root", null, null, null);
    }

    private GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), GraphExpandLexicalExclusionTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), GraphExpandLexicalExclusionTest::artifact);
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

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", "generation-1", List.of(evidence));
    }
}
