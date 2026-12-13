package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.RelationshipSummary;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 230 (US2 / C1 / I4 / T021) — the additive relationshipSummary is tallied over the FULL pre-cap
 * relationship set (both directions) INSIDE collectDirection and attached LATE, so it survives BOTH the
 * per-direction subList truncation AND the byte-ceiling enforceResponseSize trim. Absent on empty.
 */
class ArtifactStructureServiceSummaryTest {

    private static final String GEN = "gen-summary";

    @Test
    void relationshipSummaryReflectsFullSetSurvivingPerDirectionSubListTruncation() {
        // 80 outgoing "calls" + 30 incoming "uses" = 110 relationships; per-direction caps (5/5) truncate the
        // flat list to 10, but the summary must report the FULL 110 with exact byKind (calls 80, uses 30).
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.a:Subject", "demo.a"));
        for (int i = 0; i < 80; i++) {
            snapshot.add(artifact("demo.b:Out" + i, "demo.b"))
                    .link(link("demo.a:Subject", "demo.b:Out" + i, "calls"));
        }
        for (int i = 0; i < 30; i++) {
            snapshot.add(artifact("demo.c:In" + i, "demo.c"))
                    .link(link("demo.c:In" + i, "demo.a:Subject", "uses"));
        }

        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("demo.a:Subject").withMaxOutgoingLinks(5).withMaxIncomingLinks(5), List.of());

        // flat list truncated to the per-direction caps...
        assertThat(result.relationships()).hasSize(10);
        // ...but the late-attached summary reflects the FULL 110.
        assertThat(result.relationshipSummary()).isNotNull();
        assertThat(result.relationshipSummary().total()).isEqualTo(110);
        assertThat(result.relationshipSummary().byKind()).containsExactly(
                new RelationshipSummary.KindCount("calls", 80),
                new RelationshipSummary.KindCount("uses", 30));
        int sum = result.relationshipSummary().byKind().stream()
                .mapToInt(RelationshipSummary.KindCount::count).sum();
        assertThat(sum).isEqualTo(result.relationshipSummary().total());
    }

    @Test
    void relationshipSummarySurvivesBothPerDirectionAndByteCeilingTruncation() {
        // A tiny maxResponseSize forces enforceResponseSize to trim the served relationships to (near) zero,
        // yet the LATE-attached summary (computed over the full pre-cap collector) must still report the FULL
        // set, surviving BOTH truncations (US2 AC1).
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.a:Subject", "demo.a"));
        for (int i = 0; i < 40; i++) {
            snapshot.add(artifact("demo.b:Out" + i, "demo.b"))
                    .link(link("demo.a:Subject", "demo.b:Out" + i, "calls"));
        }
        for (int i = 0; i < 20; i++) {
            snapshot.add(artifact("demo.c:In" + i, "demo.c"))
                    .link(link("demo.c:In" + i, "demo.a:Subject", "writes"));
        }

        ArtifactStructure result = service().describe(snapshot,
                StructureRequest.of("demo.a:Subject").withMaxResponseSize(1), List.of());

        // the byte ceiling trimmed the served relationships to empty...
        assertThat(result.relationships()).isEmpty();
        // ...but the summary survived and reflects the FULL 60 relationships.
        assertThat(result.relationshipSummary()).isNotNull();
        assertThat(result.relationshipSummary().total()).isEqualTo(60);
        assertThat(result.relationshipSummary().byKind()).containsExactly(
                new RelationshipSummary.KindCount("calls", 40),
                new RelationshipSummary.KindCount("writes", 20));
    }

    @Test
    void noRelationshipsLeavesSummaryNull() {
        FakeSnapshot snapshot = new FakeSnapshot().add(artifact("demo.a:Lonely", "demo.a"));

        ArtifactStructure result = service().describe(snapshot, StructureRequest.of("demo.a:Lonely"), List.of());

        assertThat(result.relationships()).isEmpty();
        assertThat(result.relationshipSummary()).isNull();
    }

    // ----- helpers (mirror ArtifactStructureServiceTest) -----

    private static ArtifactStructureService service() {
        return new ArtifactStructureService(new StructureProviderRegistry(List.of()));
    }

    private static Artifact artifact(String id, String kind) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "mod", name, id, "summary of " + id, "", "src/Main.java", Map.of(),
                "test-producer", GEN, List.of(evidence()));
    }

    private static Evidence evidence() {
        return new Evidence("test-producer", "src/Main.java", 1, 2, "snippet", "reason", Confidence.EXACT);
    }

    private static Link link(String source, String target, String type) {
        return new Link(type + ":" + source + "->" + target, source, target, type, Confidence.INFERRED,
                "reason " + type, Map.of(), "test-producer", GEN, List.of(evidence()));
    }

    private static final class FakeSnapshot implements GraphSnapshot {
        private final Map<String, Artifact> artifacts = new LinkedHashMap<>();
        private final List<Link> links = new ArrayList<>();

        FakeSnapshot add(Artifact artifact) {
            artifacts.put(artifact.id(), artifact);
            return this;
        }

        FakeSnapshot link(Link link) {
            links.add(link);
            return this;
        }

        @Override public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("describe must not call linksUnboundedScan() (FR-004)");
        }

        @Override public String schemaVersion() { return "1"; }
        @Override public String artifactGenerationId() { return GEN; }
        @Override public String graphGenerationId() { return GEN; }
        @Override public long artifactCount() { return artifacts.size(); }
        @Override public long linkCount() { return links.size(); }
        @Override public Optional<Artifact> artifact(String id) { return Optional.ofNullable(artifacts.get(id)); }
        @Override public boolean exists(String id) { return artifacts.containsKey(id); }
        @Override public Iterable<Artifact> artifacts() { return artifacts.values(); }

        @Override public Iterable<String> neighborsOut(String id) {
            List<String> out = new ArrayList<>();
            for (Link link : links) {
                if (link.sourceId().equals(id)) {
                    out.add(link.targetId());
                }
            }
            return out;
        }

        @Override public Iterable<String> neighborsIn(String id) {
            List<String> in = new ArrayList<>();
            for (Link link : links) {
                if (link.targetId().equals(id)) {
                    in.add(link.sourceId());
                }
            }
            return in;
        }

        @Override public Iterable<Link> linksFrom(String id) {
            List<Link> out = new ArrayList<>();
            for (Link link : links) {
                if (link.sourceId().equals(id)) {
                    out.add(link);
                }
            }
            return out;
        }

        @Override public Iterable<Link> linksTo(String id) {
            List<Link> in = new ArrayList<>();
            for (Link link : links) {
                if (link.targetId().equals(id)) {
                    in.add(link);
                }
            }
            return in;
        }
    }
}
