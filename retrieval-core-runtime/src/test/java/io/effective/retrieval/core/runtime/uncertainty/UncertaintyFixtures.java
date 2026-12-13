package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 167 core-runtime test fixtures: a SYNTHETIC graph builder (no large corpus data) over the public
 * {@link GraphSnapshotStore} build path, with {@code calls} links in every confidence band, a
 * {@code declaring-class-fallback} callee with {@code candidateCount > 1}, an interface-declaring-type
 * callee, and a null-discovery-link impact hop. Mirrors the 166 {@code NegativeFixtures} layout.
 */
final class UncertaintyFixtures {

    static final String GEN = "generation-uncertainty";
    static final String LINK_CALLS = "calls";
    static final String LINK_DECLARES = "declares";
    static final String KIND_JAVA_METHOD = "java.method";
    static final String KIND_JAVA_CLASS = "java.class";
    static final String KIND_JAVA_INTERFACE = "java.interface";
    static final String FIELD_RESOLUTION_STRATEGY = "resolutionStrategy";
    static final String FIELD_CANDIDATE_COUNT = "candidateCount";
    static final String STRATEGY_DECLARING_CLASS_FALLBACK = "declaring-class-fallback";

    private UncertaintyFixtures() {
    }

    static Evidence evidence(String sourcePath, int line, Confidence confidence) {
        return new Evidence("test", sourcePath, line, line, "snippet", "fixture", confidence);
    }

    static Artifact artifact(String id, String kind, String name, String sourcePath, int line) {
        return new Artifact(id, kind, "root", name, name, name, name, sourcePath, Map.of(), "test", GEN,
                List.of(evidence(sourcePath, line, Confidence.EXACT)));
    }

    static Builder builder() {
        return new Builder();
    }

    /** Build an impact hop directly (impact subset path operates on hops, not the snapshot). */
    static ImpactHop hop(String id, int distance, String linkType, Confidence confidence) {
        return new ImpactHop(id, KIND_JAVA_METHOD, id, distance, linkType, null, confidence);
    }

    /**
     * The structural null-discovery-link hop: {@code GraphTraversalService.confidence(null)} defaults to
     * HEURISTIC and {@code linkType(null)} defaults to {@code "unknown"} (I-2). It is a lookup MISS, not doubt.
     */
    static ImpactHop nullDiscoveryHop(String id, int distance) {
        return hop(id, distance, "unknown", Confidence.HEURISTIC);
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        /** The {@code id} MUST be kind-prefixed (e.g. {@code java.method:S}) per the Artifact id contract. */
        Builder add(String id, String kind, String name) {
            artifacts.add(artifact(id, kind, name, "src/" + name + ".java", 1));
            return this;
        }

        Builder calls(String sourceId, String targetId, Confidence confidence) {
            return calls(sourceId, targetId, confidence, Map.of());
        }

        Builder calls(String sourceId, String targetId, Confidence confidence, Map<String, Object> fields) {
            String id = LINK_CALLS + ":" + sourceId + "->" + targetId;
            links.add(new Link(id, sourceId, targetId, LINK_CALLS, confidence, "fixture-call", fields, "test",
                    GEN, List.of(new Evidence("test", "src/call.java", 1, 1, "snippet", "fixture", confidence))));
            return this;
        }

        /** A {@code declaring-class-fallback} callee: the member is unpinned among {@code candidateCount}. */
        Builder fallbackCall(String sourceId, String targetId, Confidence confidence, int candidateCount) {
            return calls(sourceId, targetId, confidence,
                    fields(FIELD_RESOLUTION_STRATEGY, STRATEGY_DECLARING_CLASS_FALLBACK,
                            FIELD_CANDIDATE_COUNT, candidateCount));
        }

        /** A {@code declares} edge: {@code declaringType --declares--> member}. */
        Builder declares(String declaringTypeId, String memberId) {
            String id = LINK_DECLARES + ":" + declaringTypeId + "->" + memberId;
            links.add(new Link(id, declaringTypeId, memberId, LINK_DECLARES, Confidence.EXACT, "fixture-declares",
                    Map.of(), "test", GEN,
                    List.of(new Evidence("test", "src/decl.java", 1, 1, "snippet", "fixture", Confidence.EXACT))));
            return this;
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        }
    }

    static Map<String, Object> fields(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}
