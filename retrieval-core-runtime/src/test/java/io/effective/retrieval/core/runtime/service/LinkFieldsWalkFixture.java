package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 529: the one synthetic graph the read-model tests pin {@code linkFields} on. Core never names the link
 * types, so the projection here declares two invented HTTP types the way a plugin would.
 *
 * <ul>
 *   <li>{@code API} declares the endpoint {@code GET}.</li>
 *   <li>{@code FEIGN_CLIENT} → {@code GET} over {@link #FEIGN} (verb, clientPath, matchedPattern, plus the
 *       pipeline-stamped {@code architecturalRole}, which is never served).</li>
 *   <li>{@code REST_CLIENT} → {@code GET} over {@link #REST}, whose declaration omits {@code verb}.</li>
 *   <li>{@code DUAL} → {@code GET} over both types; the walk records the {@code FEIGN} link (links sort by source,
 *       then type).</li>
 *   <li>{@code MERGED} → {@code GET} over {@code FEIGN} twice (one INFERRED, one EXACT): the snapshot keeps the EXACT
 *       link's fields (Link.merge).</li>
 *   <li>{@code LEAF} → {@code GET} over {@code FEIGN} marked {@code defaultWalk: leaf} (feature 492's leaf row).</li>
 *   <li>{@code CALLER} calls {@code FEIGN_CLIENT} (a {@code calls} row at distance 2, no fields).</li>
 *   <li>{@code PLAIN} calls {@code GET} (a {@code calls} row at distance 1, no fields).</li>
 * </ul>
 */
public final class LinkFieldsWalkFixture {
    public static final String FEIGN = "acme.feign.invokes";
    public static final String REST = "acme.rest.invokes";

    public static final String API = "java.class:s.LoanApi";
    public static final String GET = "java.method:s.LoanApi#get()";
    public static final String FEIGN_CLIENT = "java.method:c.LoanClient#get()";
    public static final String REST_CLIENT = "java.method:c.RestCaller#call()";
    public static final String DUAL = "java.method:c.Dual#both()";
    public static final String MERGED = "java.method:c.Merged#twice()";
    public static final String LEAF = "java.method:c.Leaf#leaf()";
    public static final String CALLER = "java.method:c.Other#x()";
    public static final String PLAIN = "java.method:c.Plain#p()";

    public static final Map<String, Object> FEIGN_SERVED = ordered("verb", "GET", "clientPath", "/loans/{id}",
            "matchedPattern", "/loans/{id}");
    public static final Map<String, Object> REST_SERVED = ordered("clientPath", "/loans/7",
            "matchedPattern", "/loans/{id}");
    public static final Map<String, Object> DUAL_SERVED = ordered("verb", "PUT", "clientPath", "/a",
            "matchedPattern", "/loans/{id}");
    public static final Map<String, Object> MERGED_SERVED = ordered("verb", "GET", "clientPath", "/exact",
            "matchedPattern", "/loans/{id}");
    public static final Map<String, Object> LEAF_SERVED = ordered("verb", "DELETE", "clientPath", "/leaf",
            "matchedPattern", "/loans/{id}");

    public static final LinkFieldProjection PROJECTION = LinkFieldProjection.of(Map.of(
            FEIGN, List.of("verb", "clientPath", "matchedPattern"),
            REST, List.of("clientPath", "matchedPattern")));

    private LinkFieldsWalkFixture() {
    }

    public static List<Artifact> artifacts() {
        return List.of(artifact(API, "java.class", "LoanApi"), artifact(GET, "java.method", "get"),
                artifact(FEIGN_CLIENT, "java.method", "get"), artifact(REST_CLIENT, "java.method", "call"),
                artifact(DUAL, "java.method", "both"), artifact(MERGED, "java.method", "twice"),
                artifact(LEAF, "java.method", "leaf"), artifact(CALLER, "java.method", "x"),
                artifact(PLAIN, "java.method", "p"));
    }

    public static List<Link> links() {
        return List.of(
                link(API, GET, "declares", Confidence.EXACT, Map.of()),
                link(FEIGN_CLIENT, GET, FEIGN, Confidence.INFERRED, stored(FEIGN_SERVED)),
                link(REST_CLIENT, GET, REST, Confidence.INFERRED,
                        stored(ordered("verb", "POST", "clientPath", "/loans/7", "matchedPattern", "/loans/{id}"))),
                link(DUAL, GET, FEIGN, Confidence.INFERRED, stored(DUAL_SERVED)),
                link(DUAL, GET, REST, Confidence.INFERRED,
                        stored(ordered("clientPath", "/b", "matchedPattern", "/loans/{id}"))),
                link(MERGED, GET, FEIGN, Confidence.INFERRED,
                        stored(ordered("verb", "GET", "clientPath", "/inferred", "matchedPattern", "/loans/{id}"))),
                link(MERGED, GET, FEIGN, Confidence.EXACT, stored(MERGED_SERVED)),
                link(LEAF, GET, FEIGN, Confidence.INFERRED, leaf(stored(LEAF_SERVED))),
                link(CALLER, FEIGN_CLIENT, "calls", Confidence.EXACT, Map.of()),
                link(PLAIN, GET, "calls", Confidence.EXACT, Map.of()));
    }

    /** The fixture graph served with {@code projection} (the factory's wiring: one GraphTraversalService). */
    public static RetrievalService service(Path projectRoot, LinkFieldProjection projection) {
        List<Artifact> artifacts = artifacts();
        List<Link> links = links();
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), List.of(), "2026-12-03T00:00:00Z", Map.of(),
                Map.of(), links.size(), Map.of(), List.of(), 0L));
        return new RetrievalService(null, lucene, new GraphTraversalService(projection), graphStore, manifestStore,
                projectRoot);
    }

    /** What the extractor stores: the served keys plus the pipeline-stamped role core must never serve. */
    private static Map<String, Object> stored(Map<String, Object> served) {
        Map<String, Object> fields = new LinkedHashMap<>(served);
        fields.put("architecturalRole", "client");
        return fields;
    }

    private static Map<String, Object> leaf(Map<String, Object> fields) {
        Map<String, Object> marked = new LinkedHashMap<>(fields);
        marked.put("defaultWalk", "leaf");
        return marked;
    }

    public static Map<String, Object> ordered(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return java.util.Collections.unmodifiableMap(map);
    }

    static Link link(String sourceId, String targetId, String type, Confidence confidence,
            Map<String, Object> fields) {
        Evidence evidence = new Evidence("fixture", "src/link.java", 1, 1, type, "fixture", confidence);
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type, confidence,
                "fixture " + type, fields, "fixture", "generation-1", new ArrayList<>(List.of(evidence)));
    }

    static Artifact artifact(String id, String kind, String name) {
        String file = "src/main/java/" + id.substring(id.indexOf(':') + 1).split("#")[0].replace('.', '/')
                + ".java";
        Evidence evidence = new Evidence("fixture", file, 1, 9, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "m", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, file, Map.of(), "fixture", "generation-1", List.of(evidence));
    }
}
