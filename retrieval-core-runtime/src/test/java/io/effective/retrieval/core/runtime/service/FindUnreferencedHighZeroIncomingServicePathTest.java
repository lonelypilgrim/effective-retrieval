package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 255 (FR-005, US2 — LIVE service path). Proves the plugin-contributed
 * {@link EntrypointKindRegistry} actually REACHES {@link FindUnreferencedReadModel} through the real
 * {@link RetrievalService#findUnreferenced} call (on-disk snapshot + manifest resolved exactly once),
 * not merely through canned {@code FindUnreferencedResult} serialization in the MCP/CLI parity tests.
 *
 * <p>The fixture indexes 6 {@code framework.entrypoint} artifacts (all zero-incoming) plus 4 eligible
 * {@code java.class} artifacts and one caller {@code java.method}, ALL of which carry an inbound
 * {@code calls} edge (so the only zero-incoming artifacts are the 6 entrypoints). Over a {@code kind}-free
 * {@code no_incoming} aggregate:
 * <ul>
 *   <li>with the registry that declares {@code framework.entrypoint} an entrypoint kind, those 6 are
 *       excluded from BOTH numerator and denominator, leaving 5 eligible (4 classes + the caller) /
 *       0 zero-incoming (0.0%) -&gt; the high-zero-incoming caveat does NOT fire;</li>
 *   <li>with an EMPTY registry the 6 entrypoints are counted, giving 6/11 = 54.5% over the
 *       MIN_ELIGIBLE_POPULATION (4) floor -&gt; the caveat FIRES.</li>
 * </ul>
 * The divergent verdict on the SAME on-disk index, toggled ONLY by the injected registry, is the
 * end-to-end proof that production registry injection threads through to the read model.
 */
class FindUnreferencedHighZeroIncomingServicePathTest {

    private static final String CODE = FindUnreferencedReadModel.HIGH_ZERO_INCOMING_FRACTION;
    private static final String GEN = "gen-1";
    private static final FindUnreferencedRequest NO_INCOMING_AGGREGATE =
            new FindUnreferencedRequest("no_incoming", null, null, null, null, null, null, null);

    @TempDir
    Path projectRoot;

    @Test
    void injectedEntrypointRegistryReachesReadModelAndSuppressesCaveatEndToEnd() {
        // 6 framework.entrypoint artifacts, all zero-incoming.
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            artifacts.add(artifact("framework.entrypoint:com.example.Entry" + i, "framework.entrypoint",
                    "Entry" + i));
        }
        // One caller java.method + 4 eligible java.class, each class with an inbound `calls` edge; the
        // caller itself receives an inbound edge from an entrypoint so the ONLY zero-incoming artifacts
        // are the 6 entrypoints (no stray zero-incoming method confounds the eligible math).
        String caller = "java.method:com.example.Caller#run()";
        artifacts.add(artifact(caller, "java.method", "Caller"));
        List<Link> links = new ArrayList<>();
        links.add(link("framework.entrypoint:com.example.Entry0", caller, "calls")); // caller is referenced.
        for (int i = 0; i < 4; i++) {
            String id = "java.class:com.example.Eligible" + i;
            artifacts.add(artifact(id, "java.class", "Eligible" + i));
            links.add(link(caller, id, "calls"));
        }

        // With the entrypoint registry: framework.entrypoint excluded -> 5 eligible / 0 zero-incoming -> NO caveat.
        FindUnreferencedResult withRegistry = serviceWith(entrypointRegistry("framework.entrypoint"),
                artifacts, links).findUnreferenced(NO_INCOMING_AGGREGATE);
        assertThat(withRegistry.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(caveat(withRegistry)).isEmpty();
        // The 6 entrypoints are still LISTED in the result (exclusion is the caveat's eligible pass only).
        assertThat(withRegistry.totalMatched()).isEqualTo(6);

        // With an EMPTY registry on the SAME on-disk index: 6 entrypoints counted -> 6/11 = 54.5% -> FIRES.
        // The ONLY difference is the injected registry, so its reaching the read model is what changed the verdict.
        FindUnreferencedResult withoutRegistry = serviceWith(EntrypointKindRegistry.empty(), artifacts, links)
                .findUnreferenced(NO_INCOMING_AGGREGATE);
        Diagnostic fired = caveat(withoutRegistry).orElseThrow();
        assertThat(fired.code()).isEqualTo(CODE);
        assertThat(fired.message()).isEqualTo("6 of 11 eligible in-scope artifacts (54.5%) have zero "
                + "incoming edges; callers may live in unindexed sources or unmodeled config/DSL; "
                + "verify before treating as dead.");
        // Same result list either way — only the eligible pass (and thus the diagnostic) changed.
        assertThat(withoutRegistry.totalMatched()).isEqualTo(6);
        assertThat(withoutRegistry.entries()).isEqualTo(withRegistry.entries());
    }

    private static Optional<Diagnostic> caveat(FindUnreferencedResult result) {
        return result.diagnostics().stream().filter(d -> CODE.equals(d.code())).findFirst();
    }

    /** A live {@link RetrievalService} over an on-disk index (snapshot + manifest) with {@code registry} injected. */
    private RetrievalService serviceWith(EntrypointKindRegistry registry, List<Artifact> artifacts,
                                         List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-19T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot).withEntrypointKindRegistry(registry);
    }

    /**
     * An {@link EntrypointKindRegistry} built through the SAME {@code build(List&lt;RetrievalPlugin&gt;)}
     * boot path production uses (the factory call), declaring {@code kinds} as entrypoint kinds.
     */
    private static EntrypointKindRegistry entrypointRegistry(String... kinds) {
        List<EntrypointKindDeclaration> declarations = new ArrayList<>();
        for (String kind : kinds) {
            declarations.add(new EntrypointKindDeclaration(kind, List.of()));
        }
        RetrievalPlugin plugin = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("entrypoint-fixture", "1.0.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return declarations;
            }
        };
        return EntrypointKindRegistry.build(List.of(plugin));
    }

    private static Artifact artifact(String id, String kind, String name) {
        return new Artifact(id, kind, "root", name, name + ".qualified", "summary " + name, name,
                "src/" + name + ".java", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, "", "fixture",
                        Confidence.EXACT)));
    }

    private static Link link(String sourceId, String targetId, String type) {
        return new Link(type + ":" + sourceId + "->" + targetId, sourceId, targetId, type,
                Confidence.INFERRED, "fixture-link", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/link.java", 1, 1, "", "fixture", Confidence.EXACT)));
    }
}
