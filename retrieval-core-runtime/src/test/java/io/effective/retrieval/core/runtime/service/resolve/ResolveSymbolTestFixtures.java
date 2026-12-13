package io.effective.retrieval.core.runtime.service.resolve;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Shared index fixture helpers for resolve_symbol tests. */
public final class ResolveSymbolTestFixtures {

    private static final Map<String, List<StructuralAttribute>> PROJECTION = Map.of(
            "java.method", List.of(new StructuralAttribute("java.method", "containingType",
                    Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)),
            "java.constructor", List.of(new StructuralAttribute("java.constructor", "containingType",
                    Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)),
            "demo.widget_action", List.of(new StructuralAttribute("demo.widget_action", "containingType",
                    Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT)));

    private ResolveSymbolTestFixtures() {
    }

    public static RetrievalService service(Path projectRoot, List<Artifact> artifacts) {
        return service(projectRoot, artifacts, "gen-resolve-1");
    }

    /**
     * Feature 357: builds the service with the Lucene resolve-collector cap lowered on THIS call's own
     * {@link LuceneArtifactSearch} instance. Before 357 that cap was a {@code static volatile}, so
     * lowering it here also lowered it for every other test class running concurrently in this JVM.
     */
    public static RetrievalService serviceWithCollectorCap(Path projectRoot, List<Artifact> artifacts,
            int collectorCap) {
        return build(projectRoot, artifacts, "gen-resolve-1", collectorCap);
    }

    public static RetrievalService service(Path projectRoot, List<Artifact> artifacts, String generationId) {
        return build(projectRoot, artifacts, generationId, null);
    }

    /**
     * The single canonical wiring. {@code serviceWithCollectorCap} used to duplicate it, which meant a
     * later change to how the real fixture builds a service could silently leave the collector-honesty
     * test running on a stale path — it would still be green while no longer exercising what the rest
     * of the suite exercises. One builder, one place to change. *(Diff gate.)*
     */
    private static RetrievalService build(Path projectRoot, List<Artifact> artifacts, String generationId,
            Integer collectorCapOrNull) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(PROJECTION);
        if (collectorCapOrNull != null) {
            lucene.setResolveCollectorCapForTests(collectorCapOrNull);
        }
        if (artifacts != null && !artifacts.isEmpty()) {
            lucene.index(artifacts, generationId);
        }
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    public static LuceneArtifactSearch luceneWithProjection() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(PROJECTION);
        return lucene;
    }

    public static Artifact javaClass(String id, String simple, String qn) {
        return artifact(id, "java.class", simple, qn, Map.of());
    }

    public static Artifact javaConstructor(String id, String simple, String typeQn) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("containingType", typeQn);
        return artifact(id, "java.constructor", simple, typeQn + "#<init>", fields);
    }

    public static Artifact javaMethod(String id, String simple, String qn, String containingType) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("containingType", containingType);
        return artifact(id, "java.method", simple, qn, fields);
    }

    public static Artifact demoWidget(String id, String simple, String qn) {
        return artifact(id, "demo.widget", simple, qn, Map.of());
    }

    public static Artifact demoWidgetAction(String id, String simple, String qn, String widgetQn) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("containingType", widgetQn);
        return artifact(id, "demo.widget_action", simple, qn, fields);
    }

    private static Artifact artifact(String id, String kind, String name, String qn, Map<String, Object> fields) {
        Evidence evidence = new Evidence("resolve-fixture", "src/F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qn, "summary", name, "src/F.java:L1",
                fields, "resolve-fixture", "gen-resolve-1", List.of(evidence));
    }
}
