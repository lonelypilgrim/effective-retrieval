package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 490 (T032): the one graph every walker decision W3–W7 and L1–L4 is pinned on. Core never names the link
 * type, so the links carry the java-source extractor's exact field shape ({@code sites}, {@code count},
 * {@code importOnly}, and {@code defaultWalk: "exclude"} iff import-only).
 *
 * <ul>
 *   <li>{@code T} declares {@code a()}; {@code C#use()} calls {@code a()}.</li>
 *   <li>{@code U#t} is a field of type {@code T} (a walkable reference, sites {@code [field]}).</li>
 *   <li>{@code V} only imports {@code T}, unused (an import-only reference).</li>
 *   <li>{@code W} only imports {@code Lone}, unused; neither has any other link.</li>
 * </ul>
 */
public final class ImportOnlyWalkFixture {
    public static final String T = "java.class:p.T";
    public static final String A = "java.method:p.T#a()";
    public static final String U = "java.field:q.U#t";
    public static final String V = "java.class:q.V";
    public static final String C = "java.class:q.C";
    public static final String USE = "java.method:q.C#use()";
    public static final String LONE = "java.class:p.Lone";
    public static final String W = "java.class:q.W";

    public static final String TYPE = "references_type";

    private ImportOnlyWalkFixture() {
    }

    public static List<Artifact> artifacts() {
        return List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"),
                artifact(U, "java.field", "t"), artifact(V, "java.class", "V"), artifact(C, "java.class", "C"),
                artifact(USE, "java.method", "use"), artifact(LONE, "java.class", "Lone"),
                artifact(W, "java.class", "W"));
    }

    public static List<Link> links() {
        return List.of(
                link(T, A, "declares", Map.of()),
                link(C, USE, "declares", Map.of()),
                link(USE, A, "calls", Map.of()),
                link(U, T, TYPE, referenceFields(List.of("field"))),
                link(V, T, TYPE, referenceFields(List.of("import-unused"))),
                link(W, LONE, TYPE, referenceFields(List.of("import-unused"))));
    }

    public static GraphSnapshot snapshot() {
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts(), links());
    }

    public static RetrievalService service(Path projectRoot) {
        return service(projectRoot, List.of(), List.of());
    }

    /** The fixture graph plus {@code extraArtifacts} and {@code extraLinks}, served from {@code projectRoot}. */
    public static RetrievalService service(Path projectRoot, List<Artifact> extraArtifacts, List<Link> extraLinks) {
        List<Artifact> artifacts = new java.util.ArrayList<>(artifacts());
        artifacts.addAll(extraArtifacts);
        List<Link> links = new java.util.ArrayList<>(links());
        links.addAll(extraLinks);
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), List.of(), "2026-11-22T00:00:00Z", Map.of(),
                Map.of(), links.size(), Map.of(), List.of(), 0L));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    static Map<String, Object> referenceFields(List<String> sites) {
        return referenceFields(sites, sites.size());
    }

    /** The java-source extractor's field shape: sites, count, importOnly, and defaultWalk iff importOnly. */
    static Map<String, Object> referenceFields(List<String> sites, int count) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("sites", sites);
        fields.put("count", count);
        boolean importOnly = sites.equals(List.of("import-unused"));
        fields.put("importOnly", importOnly);
        if (importOnly) {
            fields.put("defaultWalk", "exclude");
        }
        return fields;
    }

    static Link link(String sourceId, String targetId, String type, Map<String, Object> fields) {
        Evidence evidence = new Evidence("fixture", "src/link.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", fields, "fixture", "generation-1", List.of(evidence));
    }

    static Artifact artifact(String id, String kind, String name) {
        String file = "src/main/java/" + id.substring(id.indexOf(':') + 1).split("#")[0].replace('.', '/')
                + ".java";
        Evidence evidence = new Evidence("fixture", file, 1, 9, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "m", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, file, Map.of(), "fixture", "generation-1", List.of(evidence));
    }
}
