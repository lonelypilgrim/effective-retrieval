package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 327 — the graph shapes behind the impact seam guards (FR-010 ×2, FR-011).
 *
 * <p>Deliberately local to this package rather than reusing
 * {@code io.effective.retrieval.core.runtime.integration.ImpactKindFixture}: that type is
 * package-private in another package, and the guards live beside 326's
 * {@code TraceNodeBudgetMutabilityGuardTest} by the spec's resolved test-home decision. The
 * duplication is ~40 lines and buys self-contained guards, which matters for tests whose whole
 * purpose is to be readable as evidence.
 *
 * <p>Every service is built with the declared-kind vocabulary left <b>unset</b>, because the guards
 * need to inject it <i>after</i> the first {@code impact} call — see
 * {@link ImpactDeclaredArtifactKindsMutabilityGuardTest}.
 */
final class ImpactGuardFixture {

    static final String ORIGIN_ID = "java.class:fixture.Origin";

    /**
     * The kind-tier pair for the FR-010 kinds guard, chosen so the tier key and the artifact-id
     * tie-break <b>disagree</b> (plan D5a step 4).
     *
     * <p>{@code "config.property:…"} sorts BEFORE {@code "custom.widget:…"} (`o` &lt; `u`), while
     * {@code config.property} is the kind that the post-construction vocabulary declares — so it
     * scores tier 2 (after) under a per-call read and tier 1 (tie, then id order) under a captured
     * null vocabulary. Without that disagreement both implementations emit the same sequence and
     * the guard proves nothing.
     */
    static final String DECLARED_CALLER_ID = "config.property:fixture.aaa";

    static final String UNDECLARED_CALLER_ID = "custom.widget:fixture.zzz";

    static final String DECLARED_KIND = "config.property";

    private final List<Artifact> artifacts = new ArrayList<>();
    private final List<Link> links = new ArrayList<>();

    private ImpactGuardFixture() {
        artifacts.add(artifact(ORIGIN_ID, "java.class", "Origin"));
    }

    static ImpactGuardFixture origin() {
        return new ImpactGuardFixture();
    }

    /** A direct (hop-1) caller of the origin. */
    ImpactGuardFixture caller(String id, String kind) {
        return dependsOn(id, kind, ORIGIN_ID);
    }

    /** An artifact one hop farther than {@code targetId}. */
    ImpactGuardFixture dependsOn(String id, String kind, String targetId) {
        artifacts.add(artifact(id, kind, simpleName(id)));
        links.add(link(id, targetId, "calls"));
        return this;
    }

    /**
     * The two same-distance callers the kinds guard needs: both at hop 1, so {@code hopDistance}
     * (the PRIMARY comparator key) cannot decide the order and the kind tier actually binds.
     */
    ImpactGuardFixture kindTierPair() {
        return caller(DECLARED_CALLER_ID, DECLARED_KIND).caller(UNDECLARED_CALLER_ID, "custom.widget");
    }

    /** A reverse chain deep enough that a node-visit budget of 1 cannot walk it. */
    ImpactGuardFixture chain(int depth) {
        String previous = ORIGIN_ID;
        for (int i = 1; i <= depth; i++) {
            String id = "java.class:fixture.Caller" + i;
            dependsOn(id, "java.class", previous);
            previous = id;
        }
        return this;
    }

    /** Indexes with NO declared-kind vocabulary — the guards inject it later, on purpose. */
    RetrievalService index(Path projectRoot) {
        return index(projectRoot, new GraphSnapshotStore());
    }

    /**
     * Indexes, then hands the service a possibly-different store instance. The snapshot file is
     * always written by a REAL store first, so a load failure under test is the LOAD failing and
     * not the file being absent — a {@code resolveActiveSnapshot()}-shaped wrapper returns null for
     * both, and the two causes must stay distinguishable (326's lesson).
     */
    RetrievalService index(Path projectRoot, GraphSnapshotStore serviceStore) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        GraphSnapshotStore realStore = new GraphSnapshotStore();
        realStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                realStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("generation-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-12T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), serviceStore,
                manifestStore, projectRoot);
    }

    /**
     * Indexes with the MANIFEST at a different generation than Lucene and the snapshot.
     *
     * <p>Exists to reach impact's first stale arm — the one driven by {@code impactFreshness(status)}
     * — in isolation. With the snapshot generation matching Lucene, {@code snapshotIsStale} is false,
     * so the second arm cannot fire and cover for the first. Both arms emit the SAME diagnostic code
     * ({@code retrieval.stale_generation}), which is exactly why the pre-existing suite could not
     * tell them apart.
     */
    RetrievalService indexWithManifestGeneration(Path projectRoot, String manifestGeneration) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        GraphSnapshotStore realStore = new GraphSnapshotStore();
        realStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                realStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(manifestGeneration, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-12T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), realStore,
                manifestStore, projectRoot);
    }

    private static String simpleName(String id) {
        int idx = id.lastIndexOf('.');
        return idx < 0 ? id : id.substring(idx + 1);
    }

    private static Artifact artifact(String id, String kind, String name) {
        Evidence evidence = new Evidence("guard-fixture", "src/fixture/" + name + ".java", 1, 1, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "fixture", name, "fixture." + name, "summary " + name,
                "search " + name, "src/fixture/" + name + ".java:L1-L9", Map.of(), "guard-fixture",
                "fixture-generation", List.of(evidence));
    }

    private static Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("guard-fixture", "src/link.java", 1, 1, type, "fixture",
                Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "guard-fixture", "fixture-generation", List.of(evidence));
    }
}
