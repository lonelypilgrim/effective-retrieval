package io.effective.retrieval.core.runtime.smells;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 268 (T025/T026/T026a — US2 artifact.orphan, FR-012/FR-012b). Zero-inbound non-entrypoint /
 * non-role.entry nodes fire one finding; a registered-entrypoint-kind OR role.entry zero-inbound node and a
 * node WITH inbound references do NOT (the exclusion-driven negative controls); worst-of confidence is the
 * artifact's own confidence + any confidence-bearing role provenance.
 */
class OrphanDetectorTest {

    private final GraphSmellService service = new GraphSmellService();

    @Test
    void zeroInboundNonEntrypointNodeFiresWithExactSubjectsMetricsEvidence() {
        List<Artifact> arts = new ArrayList<>();
        // A referenced class (has inbound from caller) and an orphan class (zero inbound).
        arts.add(Smell268Fixtures.javaClass("java.class:Caller", "Caller", "root"));
        arts.add(Smell268Fixtures.javaClass("java.class:Referenced", "Referenced", "root"));
        arts.add(Smell268Fixtures.javaClass("java.class:Orphan", "Orphan", "root"));
        List<Link> links = List.of(Smell268Fixtures.calls("java.class:Caller", "java.class:Referenced"));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("artifact.orphan"), 50, null, null), null,
                EntrypointKindRegistry.empty());

        // Caller (zero inbound) AND Orphan (zero inbound) both fire; Referenced (has inbound) does NOT.
        assertThat(r.findings()).extracting(f -> f.subjects().get(0))
                .containsExactlyInAnyOrder("java.class:Caller", "java.class:Orphan");
        SmellFinding orphan = r.findings().stream()
                .filter(f -> f.subjects().contains("java.class:Orphan")).findFirst().orElseThrow();
        assertThat(orphan.smellKind()).isEqualTo("artifact.orphan");
        assertThat(orphan.smellId()).isEqualTo("artifact.orphan:java.class:Orphan");
        assertThat(orphan.metrics()).containsEntry("kind", "java.class").containsEntry("inboundCount", 0);
        assertThat(orphan.severityBand()).isEqualTo("info");
        assertThat(orphan.evidence()).hasSize(1);
        assertThat(orphan.evidence().get(0).structural()).isFalse();
        assertThat(orphan.evidence().get(0).path()).isEqualTo("Orphan.java");
        assertThat(orphan.evidence().get(0).lineStart()).isEqualTo(10);
    }

    @Test
    void zeroInboundRegisteredEntrypointKindIsNotFlagged() {
        List<Artifact> arts = List.of(
                Smell268Fixtures.node("http.endpoint:E", "http.endpoint", "E", "root"));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, List.of());
        EntrypointKindRegistry registry = entrypointRegistryFor("http.endpoint");

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("artifact.orphan"), 50, null, null), null, registry);
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void zeroInboundRoleEntryNodeIsNotFlagged() {
        List<Artifact> arts = List.of(Smell268Fixtures.roleEntry("java.class:Entry", "java.class", "Entry"));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, List.of());

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("artifact.orphan"), 50, null, null), null,
                EntrypointKindRegistry.empty());
        assertThat(r.findings()).isEmpty();
    }

    @Test
    void nodeWithInboundReferencesDoesNotFire() {
        List<Artifact> arts = List.of(
                Smell268Fixtures.javaClass("java.class:Src", "Src", "root"),
                Smell268Fixtures.javaClass("java.class:Tgt", "Tgt", "root"));
        List<Link> links = List.of(Smell268Fixtures.calls("java.class:Src", "java.class:Tgt"));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest("artifactId:java.class:Tgt", Set.of("artifact.orphan"), 50, null, null),
                null, EntrypointKindRegistry.empty());
        assertThat(r.findings()).isEmpty(); // Tgt has inbound → not an orphan.
    }

    @Test
    void worstOfConfidenceCombinesArtifactOwnAndRoleProvenance() {
        // EXACT artifact evidence but a HEURISTIC confidence-bearing role provenance → HEURISTIC worst-of.
        List<Artifact> arts = List.of(
                Smell268Fixtures.roleClassified("java.class:R", "java.class", "R", "role.service",
                        Confidence.HEURISTIC));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, List.of());

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("artifact.orphan"), 50, null, null), null,
                EntrypointKindRegistry.empty());
        assertThat(r.findings()).hasSize(1);
        assertThat(r.findings().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void worstOfIsExactWhenArtifactExactAndNoConfidenceBearingRole() {
        // EXACT artifact evidence, no confidence-bearing role provenance (the kind eligibility is a pure
        // boolean and contributes no band) → EXACT.
        List<Artifact> arts = List.of(Smell268Fixtures.javaClass("java.class:E", "E", "root"));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, List.of());

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("artifact.orphan"), 50, null, null), null,
                EntrypointKindRegistry.empty());
        assertThat(r.findings()).hasSize(1);
        assertThat(r.findings().get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void orphanScanWalksTheFullArtifactUniverseAcrossKinds() {
        // A non-java zero-inbound, non-entrypoint node IS in the orphan universe (eligibility is exclusion-
        // driven, not a fixed should-be-referenced kind-set): a config.bean orphan fires.
        List<Artifact> arts = List.of(Smell268Fixtures.node("config.bean:B", "config.bean", "B", "root"));
        GraphSnapshot g = new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, List.of());

        DetectSmellsResult r = service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of("artifact.orphan"), 50, null, null), null,
                EntrypointKindRegistry.empty());
        assertThat(r.findings()).hasSize(1);
        assertThat(r.findings().get(0).subjects()).containsExactly("config.bean:B");
        assertThat(r.findings().get(0).metrics()).containsEntry("kind", "config.bean");
    }

    private static EntrypointKindRegistry entrypointRegistryFor(String kind) {
        RetrievalPlugin plugin = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("p", "1", List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return List.of(new EntrypointKindDeclaration(kind, List.of(), false));
            }
        };
        return EntrypointKindRegistry.build(List.of(plugin));
    }
}
