package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371, T-030 — a row reached through a NEWLY-followed link type carries exactly the evidence a
 * row reached through a frozen one does.
 *
 * <p>Constitution Principle III requires every retrieved artifact to carry its producer, path, line and
 * confidence. This feature changes only <b>which</b> edges are followed, never how a followed edge is
 * explained — but "only" is a claim. An appendix row arriving through the tier-derived scope with a
 * degraded or differently-shaped provenance string would be a real regression that no scope test would
 * notice, because scope tests assert set membership and never look at the row.
 *
 * <p>It lives in {@code retrieval-tests} rather than beside the reranker because the widened arm needs
 * the REAL plugin classpath: {@code jaxrs.endpoint.mounted_under} enters the scope only because the jaxrs
 * plugin declares it {@code STRUCTURAL_MEDIUM}. (Until feature 527 the widened type was
 * {@code jaxrs.endpoint.handled_by}; 527 makes that one a declared appendix follow, so the shipped default follows it
 * and it no longer separates the control's two states.) In {@code retrieval-core-runtime} the ServiceLoader finds no
 * plugins, so the widened arm would silently be an empty scope and the comparison would be vacuous.
 *
 * <p>The oracle is a COMPARISON, not a literal: the same graph shape is walked twice — once through a
 * frozen type, once through a widened one — and the two rows must differ only in the link type named.
 */
class SemanticGroupEvidencePreservationTest {

    private final GraphExpansionReranker reranker = new GraphExpansionReranker(new GraphTraversalService());

    /** In the frozen appendix scope. */
    private static final String FROZEN_TYPE = "injects";
    /** Reachable ONLY via a plugin-declared followed tier, and only when the control is on. */
    private static final String WIDENED_TYPE = "jaxrs.endpoint.mounted_under";

    private static final RetrievalControls OFF = RetrievalControls.defaults().withGraphExpand(true);
    private static final RetrievalControls ON = OFF.withSemanticGroupExpand(true);

    @Test
    @DisplayName("a widened-scope row carries the same provenance as a frozen-scope row")
    void widenedRowsCarryTheSameProvenance() {
        RankedResult frozen = single(expand(FROZEN_TYPE, OFF));
        RankedResult widened = single(expand(WIDENED_TYPE, ON));

        assertThat(widened.matchPhase())
                .as("a widened row is still a GRAPH row, not a weaker phase")
                .isEqualTo(frozen.matchPhase())
                .isEqualTo(MatchPhase.GRAPH);
        assertThat(widened.confidence())
                .as("confidence comes from the EDGE, not from how the edge entered the scope")
                .isEqualTo(frozen.confidence())
                .isEqualTo(Confidence.EXACT);
        assertThat(widened.score()).isEqualTo(frozen.score());
        assertThat(widened.artifactId()).isEqualTo(frozen.artifactId());
        assertThat(widened.sourceLocation()).isEqualTo(frozen.sourceLocation());
    }

    @Test
    @DisplayName("the explanation differs ONLY by the link type it names")
    void explanationDiffersOnlyByLinkType() {
        String frozen = single(expand(FROZEN_TYPE, OFF)).explanation();
        String widened = single(expand(WIDENED_TYPE, ON)).explanation();

        assertThat(frozen).isEqualTo("graph-expanded from java.class:Target via injects (EXACT)");
        assertThat(widened)
                .as("substituting the widened type back must reproduce the frozen string exactly; any "
                        + "other difference is a provenance regression this feature would have shipped "
                        + "invisibly, since scope tests never read the row")
                .isEqualTo(frozen.replace(FROZEN_TYPE, WIDENED_TYPE));
    }

    @Test
    @DisplayName("with the control OFF the widened type yields NO row — the control is what admits it")
    void widenedTypeIsInertWhenTheControlIsOff() {
        // Pairs with both cells above. Without it they would pass against a reranker that appended
        // every reverse edge regardless of scope, and "the widened scope reaches it" would mean nothing.
        assertThat(expand(WIDENED_TYPE, OFF))
                .as("jaxrs.endpoint.mounted_under is outside the frozen eight and declared by no plugin's "
                        + "appendixFollows(), so the shipped default must return nothing")
                .isEmpty();
    }

    private static RankedResult single(List<RankedResult> rows) {
        assertThat(rows).as("the arm must produce exactly one row or the comparison is vacuous").hasSize(1);
        return rows.getFirst();
    }

    private List<RankedResult> expand(String linkType, RetrievalControls controls) {
        GraphSnapshot snapshot = snapshot(link("java.class:Source", "java.class:Target", linkType));
        List<RankedResult> seeds = List.of(seed("java.class:Target"));
        return reranker.expand(seeds, seeds, Set.of(), null, snapshot, controls);
    }

    private static GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), SemanticGroupEvidencePreservationTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), SemanticGroupEvidencePreservationTest::artifact);
        }
        return new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()), List.of(links));
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String simple = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", simple, id, simple, simple, "src/Fixture.java",
                Map.of(), "producer", "generation-1",
                List.of(new Evidence("test", "src/Fixture.java", 1, 1, id, "fixture", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", Confidence.EXACT);
        return new Link(source + "|" + type + "|" + target, source, target, type, Confidence.EXACT,
                "producer", Map.of(), "test", "generation-1", List.of(evidence));
    }

    private static RankedResult seed(String artifactId) {
        String kind = artifactId.substring(0, artifactId.indexOf(':'));
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, 0.9,
                List.of("id"), "src/Seed.java", true, "seed", Confidence.EXACT, List.of(),
                kind, "root", null, null, null);
    }
}
