package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 101 (FR-013/SC-006): when a MANUAL manual-link shares the {@code (sourceId,type,targetId)}
 * triple of an existing inferred link, the snapshot's {@code addLink} dedup merges them via
 * {@code Link.merge}: ONE link, MANUAL representative (precedence 4 > INFERRED 2), evidence
 * concatenated (inferred evidence retained), no parallel edge. The coordinator only APPENDS the
 * MANUAL link — it never calls {@code Link.merge} itself.
 */
class ManualLinkSameTripleMergeTest {

    private final GraphSnapshotStore store = new GraphSnapshotStore();

    private Artifact node(String id) {
        Evidence evidence = new Evidence("p", "src/" + id, 1, 1, "x", "n", Confidence.EXACT);
        String kind = id.substring(0, id.indexOf(':'));
        return new Artifact(id, kind, "root", id, id, id, id, "src/" + id, Map.of(), "p", "gen",
                List.of(evidence));
    }

    private Link inferred() {
        Evidence evidence = new Evidence("p", "src/a", 1, 1, "x", "inferred reason", Confidence.INFERRED);
        return new Link("inferred:n:a->n:b", "n:a", "n:b", "configures", Confidence.INFERRED, "inferred reason",
                Map.of(), "p", "gen", List.of(evidence));
    }

    private Link manual() {
        Evidence evidence = new Evidence("retrieval-profile", "retrieval-profile.yml", null, null, null,
                "manual reason", Confidence.MANUAL);
        return new Link("manual:configures:n:a->n:b", "n:a", "n:b", "configures", Confidence.MANUAL,
                "manual reason", Map.of("resolutionStrategy", "MANUAL", "candidateCount", 1),
                "retrieval-profile", "gen", List.of(evidence));
    }

    private List<Link> links(GraphSnapshot snapshot) {
        List<Link> result = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(result::add);
        return result;
    }

    @Test
    void sameTripleInferredAndManualMergeToOneManualLinkWithBothEvidences() {
        // Coordinator appends the manual link AFTER the inferred link (declaration/links-list order).
        GraphSnapshot snapshot = store.build("gen", "gen", List.of(node("n:a"), node("n:b")),
                List.of(inferred(), manual()));

        List<Link> merged = links(snapshot);
        assertThat(merged).hasSize(1);
        Link link = merged.get(0);
        assertThat(link.confidence()).isEqualTo(Confidence.MANUAL);
        assertThat(link.reason()).isEqualTo("manual reason");
        assertThat(link.evidence()).hasSize(2);
        // inferred evidence retained AND order is [inferred, manual] (links-list order is deterministic)
        assertThat(link.evidence()).extracting(Evidence::reason)
                .containsExactly("inferred reason", "manual reason");
        assertThat(link.evidence()).extracting(Evidence::confidence)
                .containsExactly(Confidence.INFERRED, Confidence.MANUAL);
    }

    @Test
    void mergeEvidenceOrderIsByteIdenticalAcrossTwoBuilds() {
        GraphSnapshot first = store.build("gen", "gen", List.of(node("n:a"), node("n:b")),
                List.of(inferred(), manual()));
        GraphSnapshot second = store.build("gen", "gen", List.of(node("n:a"), node("n:b")),
                List.of(inferred(), manual()));

        List<String> firstOrder = links(first).get(0).evidence().stream().map(Evidence::reason).toList();
        List<String> secondOrder = links(second).get(0).evidence().stream().map(Evidence::reason).toList();
        assertThat(firstOrder).isEqualTo(secondOrder).containsExactly("inferred reason", "manual reason");
    }
}
