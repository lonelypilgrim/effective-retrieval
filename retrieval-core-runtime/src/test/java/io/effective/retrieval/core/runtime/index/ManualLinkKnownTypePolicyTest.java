package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ManualLinkDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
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
 * Feature 178 (T021/US3, FR-009/SC-005): with {@code emitManualLinks} sourcing its known-type set from
 * the {@link EdgeTypeRegistry} (the production wiring via
 * {@code IndexingCoordinator.setEdgeTypeRegistry}), the manual-link policy is IDENTICAL to pre-178: a
 * declared engine type is accepted, a {@code manual.*}-prefixed type is accepted, and an undeclared
 * non-{@code manual.} type is rejected with {@code manual_link.invalid_type}.
 */
class ManualLinkKnownTypePolicyTest {

    @TempDir
    Path tempDir;

    private RetrievalPlugin plugin(String id, List<String> linkTypes, List<String> artifactIds) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of(),
                        linkTypes, List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> artifactIds.stream()
                        .map(artifactId -> artifact(id, artifactId)).toList());
            }
        };
    }

    private Artifact artifact(String pluginId, String artifactId) {
        String kind = artifactId.contains(":") ? artifactId.substring(0, artifactId.indexOf(':')) : "node";
        Evidence evidence = new Evidence(pluginId, "src/" + artifactId, 1, 1, "x", "test artifact",
                Confidence.EXACT);
        return new Artifact(artifactId, kind, "root", artifactId, artifactId,
                "Artifact " + artifactId, artifactId, "src/" + artifactId, Map.of(), pluginId,
                "artifacts-1", List.of(evidence));
    }

    private IndexingManifest indexWithRegistry(List<RetrievalPlugin> plugins, String manualLinksYaml)
            throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), manualLinksYaml);
        IndexingCoordinator coordinator = new IndexingCoordinator(new LuceneArtifactSearch(),
                new GraphSnapshotStore(), new IndexingManifestStore(), plugins);
        // Wire the registry exactly as RetrievalRuntimeFactory.create(Path) does (FR-009).
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(
                plugins.stream().map(RetrievalPlugin::descriptor).toList(), new SchemaRegistry());
        coordinator.setEdgeTypeRegistry(registry);
        return coordinator.index(tempDir);
    }

    private List<Link> manualLinks() {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(tempDir));
        List<Link> links = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(l -> {
            if (l.confidence() == Confidence.MANUAL) {
                links.add(l);
            }
        });
        return links;
    }

    private List<Diagnostic> diagnostics(IndexingManifest manifest, String code) {
        return manifest.diagnostics().stream().filter(d -> code.equals(d.code())).toList();
    }

    @Test
    void declaredEngineTypeAndManualPrefixAcceptedUndeclaredRejected() throws Exception {
        RetrievalPlugin plugin = plugin("p", List.of("configures"), List.of(
                "a:1", "b:2", "c:3", "d:4", "e:5", "f:6"));
        IndexingManifest manifest = indexWithRegistry(List.of(plugin), """
                manualLinks:
                  - from: "a:1"
                    to: "b:2"
                    type: "configures"
                    rationale: "declared engine type accepted"
                  - from: "c:3"
                    to: "d:4"
                    type: "manual.owns"
                    rationale: "manual-prefixed accepted"
                  - from: "e:5"
                    to: "f:6"
                    type: "controls"
                    rationale: "undeclared non-manual rejected"
                """);

        assertThat(manualLinks()).extracting(Link::type)
                .containsExactlyInAnyOrder("configures", "manual.owns");
        assertThat(diagnostics(manifest, ManualLinkDiagnosticCodes.INVALID_TYPE)).hasSize(1);
    }
}
