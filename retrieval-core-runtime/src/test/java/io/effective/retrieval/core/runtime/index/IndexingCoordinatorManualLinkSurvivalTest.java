package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ManualLinkDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 101 Phase 3: aggregate emitted-count (O1/Q3), manifest survival on a REAL round-trip
 * (SC-008), the O3 snapshot no-drop guard, and determinism across two indexes (SC-005).
 */
class IndexingCoordinatorManualLinkSurvivalTest {

    @TempDir
    Path tempDir;

    private RetrievalPlugin artifactPlugin(String id, List<String> linkTypes, List<String> artifactIds) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(),
                        linkTypes, List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> artifactIds.stream()
                        .map(artifactId -> artifact(id, artifactId, context.projectProfile().profileHash()))
                        .toList());
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of();
            }
        };
    }

    private Artifact artifact(String pluginId, String artifactId, String generationId) {
        String kind = artifactId.substring(0, artifactId.indexOf(':'));
        Evidence evidence = new Evidence(pluginId, "src/" + artifactId, 1, 1, "x", "n", Confidence.EXACT);
        return new Artifact(artifactId, kind, "root", artifactId, artifactId, artifactId, artifactId,
                "src/" + artifactId, Map.of(), pluginId, generationId, List.of(evidence));
    }

    private IndexingManifest index(List<RetrievalPlugin> plugins, String yaml) throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), yaml);
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(tempDir);
    }

    private GraphSnapshot loadSnapshot() {
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(tempDir));
    }

    private long manualLinkCount(GraphSnapshot snapshot) {
        List<Link> links = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(links::add);
        return links.stream().filter(l -> l.confidence() == Confidence.MANUAL).count();
    }

    private List<String> manualLinkIds(GraphSnapshot snapshot) {
        List<Link> links = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(links::add);
        return links.stream().filter(l -> l.confidence() == Confidence.MANUAL)
                .map(Link::id).sorted().toList();
    }

    // ---- T016: aggregate emitted count (O1/Q3) -----------------------------------------------

    @Test
    void aggregateEmittedInfoCountEqualsAppendedLinksAndAgreesWithManifestCounts() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"),
                List.of("a:1", "b:2", "c:3"));
        // Three valid distinct triples → emitted count == 3.
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "one"
                  - from: "b:2"
                    to: "c:3"
                    type: "configures"
                    rationale: "two"
                  - from: "a:1"
                    to: "c:3"
                    type: "manual.owns"
                    rationale: "three"
                """);

        assertThat(manifest.diagnostics().stream()
                .filter(d -> ManualLinkDiagnosticCodes.EMITTED.equals(d.code())).toList())
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
                    assertThat(d.message()).contains("3 manual link");
                });
        // manifest link-type counts include the manual links; manual links land in the snapshot too.
        assertThat(manifest.linkTypeCounts()).containsEntry("configures", 2).containsEntry("manual.owns", 1);
        assertThat(manualLinkCount(loadSnapshot())).isEqualTo(3);
    }

    @Test
    void manualLinkThatMergesIntoAnInferredTripleStillCountsAsEmitted() throws Exception {
        // A plugin emits an INFERRED link a:1->b:2 (type configures); the profile declares the SAME triple.
        RetrievalPlugin plugin = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("p", "0.1.0", List.of(), List.of(), List.of(),
                        List.of("configures"), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((projectRoot, context) -> List.of(
                        artifact("p", "a:1", context.projectProfile().profileHash()),
                        artifact("p", "b:2", context.projectProfile().profileHash())));
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> List.of(new Link("inferred:a:1->b:2", "a:1", "b:2", "configures",
                        Confidence.INFERRED, "inferred reason", Map.of(), "p",
                        context.projectProfile().profileHash(), List.of(new Evidence("p", "src/a:1", 1, 1, "x",
                                "inferred reason", Confidence.INFERRED)))));
            }
        };
        IndexingManifest manifest = index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "manual reason"
                """);

        // The manual link was APPENDED (count 1) even though it merges into the inferred triple downstream.
        assertThat(manifest.diagnostics().stream()
                .filter(d -> ManualLinkDiagnosticCodes.EMITTED.equals(d.code())).toList())
                .singleElement()
                .satisfies(d -> assertThat(d.message()).contains("1 manual link"));
        // Snapshot merged to ONE link with MANUAL confidence + both evidences.
        List<Link> snapshotLinks = new ArrayList<>();
        loadSnapshot().linksUnboundedScan().forEach(snapshotLinks::add);
        assertThat(snapshotLinks).singleElement().satisfies(l -> {
            assertThat(l.confidence()).isEqualTo(Confidence.MANUAL);
            assertThat(l.evidence()).hasSize(2);
        });
    }

    // ---- T017: manifest survival (SC-008) ----------------------------------------------------

    @Test
    void manualLinkDiagnosticSurvivesOnTheLoadedManifestAfterRealRoundTrip() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1"));
        index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "ghost:99"
                    type: "configures"
                    rationale: "unresolved on purpose"
                """);

        // Reload the on-disk manifest (NOT the in-memory return, NOT RetrievalService.diagnostics()).
        IndexingManifest reloaded = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(tempDir)).orElseThrow();
        assertThat(reloaded.diagnostics())
                .filteredOn(d -> ManualLinkDiagnosticCodes.UNRESOLVED.equals(d.code()))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
                    assertThat(d.message()).contains("ghost:99");
                    assertThat(d.recommendedAction()).isNotBlank();
                });
    }

    // ---- T018: O3 snapshot no-drop guard -----------------------------------------------------

    @Test
    void everyEmittedManualLinkIsPresentInTheSnapshotLinkCount() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"),
                List.of("a:1", "b:2", "c:3", "d:4"));
        index(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "one"
                  - from: "c:3"
                    to: "d:4"
                    type: "manual.owns"
                    rationale: "two"
                """);

        // Assert on the BUILT snapshot's link count (the real no-silent-System.err-drop guard).
        assertThat(manualLinkCount(loadSnapshot())).isEqualTo(2);
    }

    // ---- T019: determinism (SC-005) ----------------------------------------------------------

    @Test
    void indexingTheSameProfileTwiceYieldsByteIdenticalManualLinkIds() throws Exception {
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"), List.of("a:1", "b:2", "c:3"));
        String yaml = """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "one"
                  - from: "b:2"
                    to: "c:3"
                    type: "manual.owns"
                    rationale: "two"
                """;

        index(List.of(plugin), yaml);
        List<String> firstIds = manualLinkIds(loadSnapshot());
        index(List.of(plugin), yaml);
        List<String> secondIds = manualLinkIds(loadSnapshot());

        assertThat(secondIds).isEqualTo(firstIds);
        assertThat(firstIds).containsExactly(
                "manual:configures:a:1->b:2", "manual:manual.owns:b:2->c:3");
    }
}
