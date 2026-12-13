package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 101 Phase 4: surfacing (SC-004) via the GENERIC edge-walkers (no per-tool change) on
 * NON-{@code java.method} endpoints, and the additive-drift gate (SC-007): additive-ZERO on the
 * canonical OpenMRS sample profile, additive-NONZERO on a {@code manualLinks}-bearing fixture.
 */
class IndexingCoordinatorManualLinkSurfacingTest {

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

    // ---- T021: surfacing via the generic edge-walkers (SC-004) --------------------------------

    @Test
    void manualLinkBetweenNonJavaMethodArtifactsSurfacesInTheGenericEdgeWalkers() throws Exception {
        // Both endpoints are NON-java.method artifacts (config.property / spring.bean / db.table).
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"),
                List.of("config.property:db.timeout", "spring.bean:dataSource", "db.table:patients"));
        index(List.of(plugin), """
                manualLinks:
                  - from: "config.property:db.timeout"
                    to: "spring.bean:dataSource"
                    type: "configures"
                    rationale: "timeout read by dataSource on startup"
                """);
        GraphSnapshot snapshot = loadSnapshot();

        // (a) traverse <from> --link-types configures returns <to> — i.e. linksFrom (the shared mechanism
        //     traverse/impact walk) filtered by type yields exactly the manual edge.
        List<Link> fromConfigures = StreamSupport.stream(snapshot.linksFrom(
                        "config.property:db.timeout").spliterator(), false)
                .filter(l -> "configures".equals(l.type())).toList();
        assertThat(fromConfigures).singleElement().satisfies(l -> {
            assertThat(l.targetId()).isEqualTo("spring.bean:dataSource");
            assertThat(l.confidence()).isEqualTo(Confidence.MANUAL);
            // (b) impact/trace read the rationale off Link.reason — no confidence floor, no per-tool change.
            assertThat(l.reason()).isEqualTo("timeout read by dataSource on startup");
        });

        // trace: the generic shortest-path walker finds from→to over the manual edge.
        assertThat(new GraphTraversalService().findPath(snapshot,
                "config.property:db.timeout", "spring.bean:dataSource", 5)).isPresent();
        // linksTo (reverse walk used by impact-callers) also sees the manual edge.
        List<Link> toBean = StreamSupport.stream(snapshot.linksTo("spring.bean:dataSource").spliterator(), false)
                .toList();
        assertThat(toBean).anySatisfy(l -> assertThat(l.sourceId()).isEqualTo("config.property:db.timeout"));
    }

    // ---- TQ-006(a): surfacing via the REAL impact mechanism (findImpacted) --------------------

    @Test
    void manualLinkSurfacesViaFindImpactedTheLoadBearingImpactMechanism() throws Exception {
        // findImpacted(origin) walks neighborsIn (reverse): it returns the artifacts that point AT the
        // origin. For the MANUAL edge config.property:db.timeout --configures--> spring.bean:dataSource,
        // impact-of(spring.bean:dataSource) must include config.property:db.timeout, reached via the
        // manual edge — proving the load-bearing impact walker (not just raw linksFrom/linksTo or
        // findPath) traverses the manual link. Both endpoints are NON-java.method artifacts.
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"),
                List.of("config.property:db.timeout", "spring.bean:dataSource", "db.table:patients"));
        index(List.of(plugin), """
                manualLinks:
                  - from: "config.property:db.timeout"
                    to: "spring.bean:dataSource"
                    type: "configures"
                    rationale: "timeout read by dataSource on startup"
                """);
        GraphSnapshot snapshot = loadSnapshot();

        ImpactTraversalResult impacted = new GraphTraversalService()
                .findImpacted(snapshot, "spring.bean:dataSource", 5);

        // Exact membership: the impacted-id set is EXACTLY {config.property:db.timeout} — the artifact
        // reached over the MANUAL edge, and nothing else.
        assertThat(impacted.hops()).extracting(ImpactHop::artifactId)
                .containsExactly("config.property:db.timeout");
        // The single hop is carried by the manual edge: type=configures, confidence=MANUAL, depth 1.
        assertThat(impacted.hops()).singleElement().satisfies(h -> {
            assertThat(h.linkType()).isEqualTo("configures");
            assertThat(h.confidence()).isEqualTo(Confidence.MANUAL);
            assertThat(h.hopDistance()).isEqualTo(1);
        });
    }

    // ---- T022: additive-drift gate (SC-007) --------------------------------------------------

    @Test
    void canonicalSampleProfileEmitsZeroManualLinksAndZeroDiagnostics() throws Exception {
        // additive-ZERO: the canonical samples/retrieval-profile.yml declares no manualLinks. user.dir is
        // the module dir during surefire; the repo samples/ is one level up.
        Path repoSamples = Path.of(System.getProperty("user.dir")).getParent()
                .resolve("samples").resolve("retrieval-profile.yml");
        Files.copy(repoSamples, tempDir.resolve("retrieval-profile.yml"));

        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfileLoader.LoadedProfile loaded = new ProjectProfileLoader().loadProfile(tempDir, sink);

        assertThat(loaded.manualLinks()).isEmpty();
        assertThat(sink).noneMatch(d -> d.code().startsWith("manual_link"));
    }

    @Test
    void manualLinksBearingFixtureProfileEmitsNonZeroManualLinks() throws Exception {
        // additive-NONZERO: a fixture profile that DECLARES a valid manualLinks block.
        Path fixture = Path.of(Objects.requireNonNull(
                getClass().getResource("/fixtures/profile/manual-links.yml")).toURI());
        String yaml = Files.readString(fixture);
        RetrievalPlugin plugin = artifactPlugin("p", List.of("configures"),
                List.of("config.property:db.timeout", "spring.bean:dataSource", "db.table:patients"));

        index(List.of(plugin), yaml);

        List<Link> manualLinks = new ArrayList<>();
        loadSnapshot().linksUnboundedScan().forEach(l -> {
            if (l.confidence() == Confidence.MANUAL) {
                manualLinks.add(l);
            }
        });
        assertThat(manualLinks).extracting(Link::type)
                .containsExactlyInAnyOrder("configures", "manual.writes");
    }
}
