package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 (T005 / T005a / T008a / FR-010 / FR-012b): the dropped-link capture contract on
 * {@link InMemoryGraphSnapshot} and the shared {@link GraphSnapshot} abstraction. A link to an absent
 * target is captured with FULL fields (source/target/type/confidence/evidence) WITHOUT being added to the
 * resolved graph; a snapshot with no drops reports captured-but-empty; the default {@link GraphSnapshot}
 * abstraction reports capture-unavailable so the detector can distinguish "empty" from "no capture".
 */
class InMemoryGraphSnapshotDroppedLinksTest {

    @Test
    void dropsLinkToAbsentTargetWithFullFieldsAndWithoutChangingGraphCounts() {
        Link kept = MigrationFixtures.link("java.class:A", "java.class:B", "calls");
        Link danglingLink = new Link("mybatis.statement|reads|db.table:Absent", "java.class:A",
                "db.table:Absent", "reads", Confidence.INFERRED, "stmt", java.util.Map.of(), "p", "g268",
                List.of(new Evidence("p", "Mapper.xml", 42, 44, "select", "fixture", Confidence.INFERRED)));

        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("g268").graphGenerationId("g268")
                .addArtifact(MigrationFixtures.artifact("java.class:A"))
                .addArtifact(MigrationFixtures.artifact("java.class:B"))
                .addLink(kept)
                .addLink(danglingLink)
                .build();

        // The dropped link is NOT in the resolved graph: counts reflect only the surviving link.
        assertThat(snap.artifactCount()).isEqualTo(2);
        assertThat(snap.linkCount()).isEqualTo(1);

        assertThat(snap.hasDroppedLinkCapture()).isTrue();
        assertThat(snap.droppedLinks()).hasSize(1);
        Link captured = snap.droppedLinks().get(0);
        assertThat(captured.sourceId()).isEqualTo("java.class:A");
        assertThat(captured.targetId()).isEqualTo("db.table:Absent");
        assertThat(captured.type()).isEqualTo("reads");
        assertThat(captured.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(captured.evidence()).hasSize(1);
        assertThat(captured.evidence().get(0).sourcePath()).isEqualTo("Mapper.xml");
        assertThat(captured.evidence().get(0).lineStart()).isEqualTo(42);
        assertThat(captured.evidence().get(0).lineEnd()).isEqualTo(44);
    }

    @Test
    void noDropsYieldsCapturedButEmpty() {
        InMemoryGraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("g").graphGenerationId("g")
                .addArtifact(MigrationFixtures.artifact("java.class:A"))
                .addArtifact(MigrationFixtures.artifact("java.class:B"))
                .addLink(MigrationFixtures.link("java.class:A", "java.class:B", "calls"))
                .build();

        assertThat(snap.hasDroppedLinkCapture()).isTrue();
        assertThat(snap.droppedLinks()).isEmpty();
    }

    @Test
    void defaultGraphSnapshotAbstractionReportsCaptureUnavailable() {
        // A snapshot implementation that does NOT override the capture methods must report unavailable
        // (the default) so link.dangling emits dropped_set_unavailable rather than a misleading silent zero.
        GraphSnapshot nonCapturing = new NonCapturingSnapshot();
        assertThat(nonCapturing.hasDroppedLinkCapture()).isFalse();
        assertThat(nonCapturing.droppedLinks()).isEmpty();
    }

    /** A minimal GraphSnapshot that relies on the interface DEFAULTS for the capture methods. */
    private static final class NonCapturingSnapshot implements GraphSnapshot {
        @Override public String schemaVersion() {
            return "v1";
        }

        @Override public String artifactGenerationId() {
            return "g";
        }

        @Override public String graphGenerationId() {
            return "g";
        }

        @Override public long artifactCount() {
            return 0;
        }

        @Override public long linkCount() {
            return 0;
        }

        @Override public java.util.Optional<io.effective.retrieval.core.api.model.Artifact> artifact(String id) {
            return java.util.Optional.empty();
        }

        @Override public boolean exists(String id) {
            return false;
        }

        @Override public Iterable<io.effective.retrieval.core.api.model.Artifact> artifacts() {
            return List.of();
        }

        @Override public Iterable<String> neighborsOut(String id) {
            return List.of();
        }

        @Override public Iterable<String> neighborsIn(String id) {
            return List.of();
        }

        @Override public Iterable<Link> linksFrom(String id) {
            return List.of();
        }

        @Override public Iterable<Link> linksTo(String id) {
            return List.of();
        }

        @Override public Iterable<Link> linksUnboundedScan() {
            return List.of();
        }
    }
}
