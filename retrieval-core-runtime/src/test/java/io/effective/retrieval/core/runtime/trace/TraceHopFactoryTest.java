package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 — direct unit tests for {@link TraceHopFactory}: the producing link's band is carried
 * verbatim (never upgraded), evidence is read from the artifact (preferred) or the link, and the
 * {@code :Lstart-end} source-location format is parsed to a 1-based line.
 */
class TraceHopFactoryTest {

    private static Artifact artifact(String id, String kind, String sourceLocation, Integer line) {
        Evidence evidence = line == null ? null
                : new Evidence("art-producer", "src/A.java", line, line, "snippet", "reason", Confidence.EXACT);
        return new Artifact(id, kind, "root", "A", "com.x.A", "summary", "search", sourceLocation, Map.of(),
                "art-producer", "gen", evidence == null ? List.of(noLineEvidence()) : List.of(evidence));
    }

    private static Evidence noLineEvidence() {
        // No source path and no line -> the factory must fall back to the link evidence.
        return new Evidence("art-producer", null, null, null, "snippet", "reason", Confidence.EXACT);
    }

    private static Link link(String source, String target, String type, Confidence band) {
        Evidence evidence = new Evidence("link-producer", "src/link.txt", 7, 9, "snip", "reason", band);
        return new Link(source + "|" + type + "|" + target, source, target, type, band, "link reason",
                Map.of(), "link-producer", "gen", List.of(evidence));
    }

    @Test
    void fromLinkCarriesTheLinkBandVerbatimAndNeverUpgrades() {
        TraceHopFactory factory = new TraceHopFactory(id ->
                Optional.of(artifact(id, "java.method", "src/A.java:L21-L28", 21)));
        TraceHop hop = factory.fromLink("java.method:A.b", link("x", "java.method:A.b", "calls",
                Confidence.INFERRED));

        assertThat(hop.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(hop.advisory()).isTrue();
        assertThat(hop.linkType()).isEqualTo("calls");
    }

    @Test
    void fromLinkPrefersTheArtifactEvidenceSourcePathAndLine() {
        TraceHopFactory factory = new TraceHopFactory(id ->
                Optional.of(artifact(id, "java.method", "src/A.java:L21-L28", 21)));
        TraceHop hop = factory.fromLink("java.method:A.b", link("x", "java.method:A.b", "calls",
                Confidence.EXACT));

        assertThat(hop.sourcePath()).isEqualTo("src/A.java");
        assertThat(hop.sourceLine()).isEqualTo(21);
        assertThat(hop.producer()).isEqualTo("link-producer");
    }

    @Test
    void fromLinkFallsBackToTheLinkEvidenceWhenTheArtifactHasNone() {
        // Artifact with no line-bearing evidence and no parseable sourceLocation -> use the link evidence.
        TraceHopFactory factory = new TraceHopFactory(id ->
                Optional.of(artifact(id, "java.method", "", null)));
        TraceHop hop = factory.fromLink("java.method:A.b", link("x", "java.method:A.b", "calls",
                Confidence.EXACT));

        assertThat(hop.sourcePath()).isEqualTo("src/link.txt");
        assertThat(hop.sourceLine()).isEqualTo(7);
    }

    @Test
    void unknownArtifactStillProducesAHopWithKindDerivedFromTheIdPrefix() {
        TraceHopFactory factory = new TraceHopFactory(id -> Optional.empty());
        TraceHop hop = factory.fromLink("mybatis.statement:M.s", link("x", "mybatis.statement:M.s",
                "table.read_by", Confidence.INFERRED));
        assertThat(hop.kind()).isEqualTo("mybatis.statement");
        assertThat(hop.confidence()).isEqualTo(Confidence.INFERRED);
    }
}
