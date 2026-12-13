package io.effective.retrieval.core.runtime.stacktrace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Feature 193 test fixtures (T020, the UnreferencedFixtures pattern): handcrafted snapshot builder
 * with ADVERSARIAL (shuffleable) insertion order so determinism assertions prove the pinned sort
 * drives candidate order. Artifacts mirror the REAL java-source factory shapes: dotted nested-type
 * qualifiedNames, true {@code packageName} FIELD (C1), {@code containingType} = dotted typeFqn,
 * member qualifiedName {@code typeFqn#name(params)}, EXACT ranged vs HEURISTIC rangeless evidence.
 */
final class StackTraceFixtures {

    static final String GEN = "art-gen-1";
    static final String GRAPH_GEN = "graph-gen-1";

    private StackTraceFixtures() {
    }

    static Builder builder() {
        return new Builder();
    }

    static Evidence exactEvidence(String path, int lineStart, int lineEnd) {
        return new Evidence("test", path, lineStart, lineEnd, "decl", "fixture", Confidence.EXACT);
    }

    static Evidence rangelessEvidence(String path) {
        return new Evidence("test", path, null, null, "decl", "rangeless fixture", Confidence.HEURISTIC);
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();

        /** A Java TYPE artifact of any of the five kinds (A1) with the true packageName FIELD. */
        Builder type(String kind, String dottedFqn, String packageName, Evidence evidence) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("packageName", packageName);
            String simple = dottedFqn.substring(dottedFqn.lastIndexOf('.') + 1);
            artifacts.add(new Artifact(kind + ":" + dottedFqn, kind, "root", simple, dottedFqn,
                    "Java type " + dottedFqn, dottedFqn, evidence.sourcePath(), fields, "test", GEN,
                    List.of(evidence)));
            return this;
        }

        Builder javaClass(String dottedFqn, String packageName) {
            return type("java.class", dottedFqn, packageName,
                    exactEvidence(path(dottedFqn), 1, 200));
        }

        /** A java.method with containingType = dotted typeFqn and the given evidence. */
        Builder method(String typeFqn, String packageName, String name, String params,
                       Evidence evidence) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("containingType", typeFqn);
            fields.put("packageName", packageName);
            String qualified = typeFqn + "#" + name + "(" + params + ")";
            artifacts.add(new Artifact("java.method:" + qualified, "java.method", "root", name,
                    qualified, "Java method " + qualified, qualified, evidence.sourcePath(), fields,
                    "test", GEN, List.of(evidence)));
            return this;
        }

        /** A java.constructor ({@code typeFqn#<init>(params)}). */
        Builder constructor(String typeFqn, String packageName, String params, Evidence evidence) {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("containingType", typeFqn);
            fields.put("packageName", packageName);
            String qualified = typeFqn + "#<init>(" + params + ")";
            String simple = typeFqn.substring(typeFqn.lastIndexOf('.') + 1);
            artifacts.add(new Artifact("java.constructor:" + qualified, "java.constructor", "root",
                    simple, qualified, "Java constructor " + qualified, qualified,
                    evidence.sourcePath(), fields, "test", GEN, List.of(evidence)));
            return this;
        }

        /** Deterministically shuffle insertion order (adversarial; proves the sort, 173 lesson). */
        Builder shuffle(long seed) {
            Collections.shuffle(artifacts, new Random(seed));
            return this;
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GRAPH_GEN, artifacts, List.of());
        }

        private static String path(String dottedFqn) {
            return "src/main/java/" + dottedFqn.replace('.', '/') + ".java";
        }
    }
}
