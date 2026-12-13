package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.CallsFacetPolicy;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Feature 492 (T015, pin): the search graph expansion walks {@link GraphExpansionReranker#SCOPED_LINK_TYPES}, a
 * scoped walk, so the leaf marking is not read there and a {@code references_type} link outside the scope is not
 * crossed. Adding leaf links to a graph leaves its expansion byte-identical.
 *
 * <p>The scope check is the load-bearing assertion: the scoped walk drops out-of-scope links before the leaf branch,
 * so the graph half cannot fail on its own today. It stays as the end-to-end statement of the property for the
 * day the expansion's scope or its walk changes.
 */
class GraphExpansionLeafScopeTest {

    private static final String SEED = "java.method:p.S#seed()";

    private static final List<Evidence> EVIDENCE = List.of(new Evidence("fixture", "src/F.java", 1, 1, "", "fixture",
            Confidence.EXACT));

    private static Link link(String source, String target, String type, Map<String, Object> fields) {
        return new Link(source + ":" + type + ":" + target, source, target, type, Confidence.EXACT, "fixture",
                fields, "fixture", "g", EVIDENCE);
    }

    private static GraphSnapshot snapshot(List<Link> links) {
        List<Artifact> artifacts = links.stream().flatMap(l -> Stream.of(l.sourceId(), l.targetId())).distinct()
                .map(id -> new Artifact(id, id.substring(0, id.indexOf(':')), "fixture", id, id, id, "",
                        "src/F.java", Map.of(), "fixture", "g", EVIDENCE))
                .toList();
        return new GraphSnapshotStore().build("g", "g", artifacts, links);
    }

    @Test
    void leafLinksOutsideTheScopeLeaveTheExpansionUnchanged() {
        assertThat(GraphExpansionReranker.SCOPED_LINK_TYPES).doesNotContain("references_type");
        String scopedType = GraphExpansionReranker.SCOPED_LINK_TYPES.stream().sorted().findFirst().orElseThrow();
        List<Link> plain = List.of(link("java.method:p.A#a()", SEED, scopedType, Map.of()),
                link("java.method:p.B#b()", "java.method:p.A#a()", scopedType, Map.of()));
        List<Link> withLeaves = new ArrayList<>(plain);
        Map<String, Object> leaf = Map.of("defaultWalk", "leaf", "sites", List.of("field"), "members",
                List.of("java.field:p.L#f"));
        withLeaves.add(link("java.class:p.L", SEED, "references_type", leaf));
        withLeaves.add(link("java.class:p.M", "java.method:p.A#a()", "references_type", leaf));

        GraphTraversalService traversal = new GraphTraversalService();
        CallsFacetPolicy policy = new CallsFacetPolicy(false, false);
        ImpactTraversalResult before = traversal.findImpacted(snapshot(plain), SEED, 2,
                GraphExpansionReranker.SCOPED_LINK_TYPES, policy);
        ImpactTraversalResult after = traversal.findImpacted(snapshot(withLeaves), SEED, 2,
                GraphExpansionReranker.SCOPED_LINK_TYPES, policy);

        assertThat(before.hops()).hasSize(2);
        assertThat(after.hops()).isEqualTo(before.hops());
        assertThat(after.leafRows()).isEmpty();
        assertThat(after.cycleDetected()).isEqualTo(before.cycleDetected());
    }
}
