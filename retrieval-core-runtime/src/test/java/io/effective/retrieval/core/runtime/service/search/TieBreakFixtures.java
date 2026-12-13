package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 311 — shared graph fixtures for the tie-break suite.
 *
 * <p>Kept separate from {@code GraphExpansionRerankerTest}'s private helpers deliberately: those
 * belong to feature 280's suite, which this feature must leave byte-untouched so that suite stays a
 * meaningful regression oracle.
 */
final class TieBreakFixtures {

    /** Graph expansion on; the posture every tie-break fixture is measured under. */
    static final RetrievalControls ON = RetrievalControls.defaults().withGraphExpand(true);

    private TieBreakFixtures() {
    }

    static GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), TieBreakFixtures::artifact);
            artifacts.computeIfAbsent(l.targetId(), TieBreakFixtures::artifact);
        }
        return new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()), List.of(links));
    }

    static RankedResult seed(String artifactId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, score,
                List.of("id"), "src/Seed.java", true, "seed", Confidence.EXACT, List.of(),
                "java.class", "root", null, null, null);
    }

    static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", "src/" + name + ".java",
                Map.of(), "test", "generation-1",
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture", Confidence.EXACT)));
    }

    /**
     * A link with a per-link id, so two edges of the SAME type between the same pair are two distinct
     * links in the snapshot rather than one silently de-duplicated by id — which is what makes the
     * FR-004 same-type-collapse assertion meaningful rather than vacuous.
     */
    static Link link(String source, String target, String type, String discriminator) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", Confidence.EXACT);
        return new Link(source + "|" + type + "|" + target + "|" + discriminator, source, target, type,
                Confidence.EXACT, "fixture", Map.of(), "test", "generation-1", List.of(evidence));
    }

    static Link link(String source, String target, String type) {
        return link(source, target, type, "0");
    }
}
