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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 530: the synthetic graph the reverse-hop tests walk. Each scenario is its own component, and every link has
 * its own evidence line, so an evidence record names exactly one link.
 *
 * <ul>
 *   <li>{@code CALLER → CALLEE} {@code calls} EXACT, {@code direct}/{@code must}; {@code VIRTUAL → CALLEE}
 *       {@code calls} INFERRED, {@code virtual}/{@code may}.</li>
 *   <li>{@code USER → TYPE} {@code references_type} with sites {@code field, parameter}.</li>
 *   <li>{@code CLIENT → ENDPOINT} over {@link LinkFieldsWalkFixture#FEIGN} with served fields.</li>
 *   <li>Chain {@code P1 → P2 → P3 → P4}: EXACT, INFERRED, INFERRED (no facets on the last).</li>
 *   <li>V-shape {@code M1 → M2 ← M3}: EXACT, INFERRED (a both path forward then reversed).</li>
 *   <li>{@code N2 → N1} INFERRED and {@code N2 → N3} EXACT (a both path reversed then forward).</li>
 *   <li>Antiparallel {@code Q1 → Q2} EXACT and {@code Q2 → Q1} INFERRED, one type.</li>
 *   <li>Diamond behind a reversed link: {@code R2 → R1}, {@code R2 → R3a → R4}, {@code R2 → R3b → R4}.</li>
 * </ul>
 */
public final class ReverseHopWalkFixture {
    public static final String CALLER = "java.method:r.Caller#call()";
    public static final String CALLEE = "java.method:r.Callee#run()";
    public static final String VIRTUAL = "java.method:r.Virtual#v()";
    public static final String USER = "java.class:r.User";
    public static final String TYPE = "java.class:r.Type";
    public static final String CLIENT = "java.method:r.Client#get()";
    public static final String ENDPOINT = "java.method:r.Api#get()";
    public static final String P1 = "java.method:r.P#one()";
    public static final String P2 = "java.method:r.P#two()";
    public static final String P3 = "java.method:r.P#three()";
    public static final String P4 = "java.method:r.P#four()";
    public static final String M1 = "java.method:r.M#one()";
    public static final String M2 = "java.method:r.M#two()";
    public static final String M3 = "java.method:r.M#three()";
    public static final String N1 = "java.method:r.N#one()";
    public static final String N2 = "java.method:r.N#two()";
    public static final String N3 = "java.method:r.N#three()";
    public static final String Q1 = "java.method:r.Q#one()";
    public static final String Q2 = "java.method:r.Q#two()";
    public static final String R1 = "java.method:r.R#one()";
    public static final String R2 = "java.method:r.R#two()";
    public static final String R3A = "java.method:r.R#threeA()";
    public static final String R3B = "java.method:r.R#threeB()";
    public static final String R4 = "java.method:r.R#four()";

    public static final String REFERENCES_TYPE = "references_type";
    public static final String FEIGN = LinkFieldsWalkFixture.FEIGN;
    public static final Map<String, Object> FEIGN_SERVED = LinkFieldsWalkFixture.FEIGN_SERVED;
    public static final LinkFieldProjection PROJECTION = LinkFieldsWalkFixture.PROJECTION;

    /** The evidence file every link cites; the line number identifies the link. */
    public static final String LINK_FILE = "src/main/java/r/Links.java";

    private ReverseHopWalkFixture() {
    }

    public static List<Link> links() {
        return List.of(
                link(CALLER, CALLEE, "calls", Confidence.EXACT, facets("direct", "must"), 11),
                link(VIRTUAL, CALLEE, "calls", Confidence.INFERRED, facets("virtual", "may"), 12),
                link(USER, TYPE, REFERENCES_TYPE, Confidence.EXACT,
                        Map.of("sites", List.of("field", "parameter")), 13),
                link(CLIENT, ENDPOINT, FEIGN, Confidence.INFERRED, withRole(FEIGN_SERVED), 14),
                link(P1, P2, "calls", Confidence.EXACT, facets("direct", "must"), 21),
                link(P2, P3, "calls", Confidence.INFERRED, facets("virtual", "must"), 22),
                link(P3, P4, "calls", Confidence.INFERRED, Map.of(), 23),
                link(M1, M2, "calls", Confidence.EXACT, facets("direct", "must"), 31),
                link(M3, M2, "calls", Confidence.INFERRED, facets("virtual", "must"), 32),
                link(N2, N1, "calls", Confidence.INFERRED, facets("virtual", "must"), 41),
                link(N2, N3, "calls", Confidence.EXACT, facets("direct", "must"), 42),
                link(Q1, Q2, "calls", Confidence.EXACT, facets("direct", "must"), 51),
                link(Q2, Q1, "calls", Confidence.INFERRED, facets("virtual", "must"), 52),
                link(R2, R1, "calls", Confidence.EXACT, facets("direct", "must"), 61),
                link(R2, R3A, "calls", Confidence.EXACT, facets("direct", "must"), 62),
                link(R2, R3B, "calls", Confidence.EXACT, facets("direct", "must"), 63),
                link(R3A, R4, "calls", Confidence.EXACT, facets("direct", "must"), 64),
                link(R3B, R4, "calls", Confidence.EXACT, facets("direct", "must"), 65));
    }

    public static List<Artifact> artifacts() {
        Set<String> ids = new LinkedHashSet<>();
        for (Link link : links()) {
            ids.add(link.sourceId());
            ids.add(link.targetId());
        }
        List<Artifact> artifacts = new ArrayList<>();
        for (String id : ids) {
            artifacts.add(LinkFieldsWalkFixture.artifact(id, id.substring(0, id.indexOf(':')),
                    id.substring(id.lastIndexOf('.') + 1)));
        }
        return artifacts;
    }

    /** The fixture graph served with {@code projection} (the factory's wiring: one GraphTraversalService). */
    public static RetrievalService service(Path projectRoot, LinkFieldProjection projection) {
        return service(projectRoot, projection, links());
    }

    /** 539 adds a one-hop shortcut and an antiparallel decoy only to the scoped-walk fixture. */
    public static RetrievalService withShortcuts(Path projectRoot) {
        List<Link> graph = new ArrayList<>(links());
        graph.add(link(P1, P3, FEIGN, Confidence.EXACT, Map.of(), 71));
        graph.add(link(P2, P1, FEIGN, Confidence.EXACT, Map.of(), 72));
        return service(projectRoot, PROJECTION, graph);
    }

    private static RetrievalService service(Path projectRoot, LinkFieldProjection projection, List<Link> links) {
        List<Artifact> artifacts = artifacts();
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

    /** The stored link {@code source -type-> target} of this fixture. */
    public static Link stored(String sourceId, String type, String targetId) {
        return links().stream()
                .filter(l -> l.sourceId().equals(sourceId) && l.type().equals(type) && l.targetId().equals(targetId))
                .findFirst().orElseThrow();
    }

    private static Map<String, Object> facets(String invocationForm, String targetResolution) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("invocationForm", invocationForm);
        fields.put("targetResolution", targetResolution);
        return fields;
    }

    private static Map<String, Object> withRole(Map<String, Object> served) {
        Map<String, Object> fields = new LinkedHashMap<>(served);
        fields.put("architecturalRole", "client");
        return fields;
    }

    private static Link link(String sourceId, String targetId, String type, Confidence confidence,
            Map<String, Object> fields, int line) {
        Evidence evidence = new Evidence("fixture", LINK_FILE, line, line, type + "@" + line, "fixture", confidence);
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type, confidence,
                "fixture " + type, fields, "fixture", "generation-1", new ArrayList<>(List.of(evidence)));
    }
}
