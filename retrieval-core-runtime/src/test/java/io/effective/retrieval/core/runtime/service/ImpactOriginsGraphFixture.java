package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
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

/**
 * Feature 531: one small graph shared by the single-origin byte pins (T004) and the multi-origin payload tests.
 *
 * <pre>
 *   T declares a, b
 *   C1 -calls-> a      C2 -calls-> a      C2 -calls-> b      Z -calls-> b      D -calls-> C1
 *   L has no dependents
 * </pre>
 */
public final class ImpactOriginsGraphFixture {
    public static final String T = "java.class:p.T";
    public static final String A = "java.method:p.T#a()";
    public static final String B = "java.method:p.T#b()";
    public static final String C1 = "java.method:q.C1#c()";
    public static final String C2 = "java.method:q.C2#c()";
    public static final String Z = "java.method:q.Z#z()";
    public static final String D = "java.method:q.D#d()";
    public static final String L = "java.method:q.L#l()";

    private ImpactOriginsGraphFixture() {
    }

    public static RetrievalService indexed(Path projectRoot) {
        return indexed(projectRoot, List.of());
    }

    /** The fixture graph plus {@code extraLinks} (for paging and tie cases). */
    public static RetrievalService indexed(Path projectRoot, List<Link> extraLinks) {
        return indexed(projectRoot, List.of(), extraLinks);
    }

    /** The fixture graph plus {@code extraArtifacts} and {@code extraLinks}. */
    public static RetrievalService indexed(Path projectRoot, List<Artifact> extraArtifacts, List<Link> extraLinks) {
        return indexed(projectRoot, extraArtifacts, extraLinks, new LuceneArtifactSearch(),
                new GraphSnapshotStore(), "generation-1");
    }

    public static RetrievalService indexed(Path projectRoot, List<Artifact> extraArtifacts, List<Link> extraLinks,
            LuceneArtifactSearch lucene, GraphSnapshotStore graphStore, String generation) {
        List<Artifact> artifacts = new ArrayList<>(List.of(artifact(T, "java.class", "T"),
                artifact(A, "java.method", "a"), artifact(B, "java.method", "b"), artifact(C1, "java.method", "c"),
                artifact(C2, "java.method", "c"), artifact(Z, "java.method", "z"), artifact(D, "java.method", "d"),
                artifact(L, "java.method", "l")));
        artifacts.addAll(extraArtifacts);
        List<Link> links = new ArrayList<>(List.of(link(T, A, "declares"), link(T, B, "declares"),
                link(C1, A, "calls"), link(C2, A, "calls"), link(C2, B, "calls"), link(Z, B, "calls"),
                link(D, C1, "calls")));
        links.addAll(extraLinks);
        for (Link extra : extraLinks) {
            for (String id : List.of(extra.sourceId(), extra.targetId())) {
                if (artifacts.stream().noneMatch(a -> a.id().equals(id))) {
                    artifacts.add(artifact(id, "java.method", id.substring(id.indexOf('#') + 1).replace("()", "")));
                }
            }
        }
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, generation);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(generation, generation, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest(generation,
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-12-03T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id, String kind, String name) {
        String file = "src/" + id.substring(id.indexOf(':') + 1).split("#")[0].replace('.', '/') + ".java";
        Evidence evidence = new Evidence("origins-fixture", file, 3, 9, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "p", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, file + ":L3-L9", Map.of(), "origins-fixture", "generation-1", List.of(evidence));
    }

    /** A {@code db.table} artifact whose legacy id {@code db.table:<name>} resolves through the table resolver. */
    public static Artifact table(String schema, String tableName) {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified(null, schema, tableName, "test");
        Evidence evidence = new Evidence("origins-fixture", "db/schema.sql", 1, 1, tableName, "fixture",
                Confidence.EXACT);
        return new Artifact(identity.id(), "db.table", "orders", tableName, identity.qualifiedName(),
                "summary " + identity.qualifiedName(), identity.id() + " " + identity.legacyId(),
                "db/schema.sql:L1-L1", identity.fields(), "origins-fixture", "generation-1", List.of(evidence));
    }

    public static Link link(String sourceId, String targetId, String type) {
        return link(sourceId, targetId, type, Confidence.EXACT);
    }

    public static Link link(String sourceId, String targetId, String type, Confidence confidence) {
        Evidence evidence = new Evidence("origins-fixture", "src/link.java", 1, 1, type, "fixture", confidence);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, confidence,
                "fixture", Map.of(), "origins-fixture", "generation-1", List.of(evidence));
    }
}
