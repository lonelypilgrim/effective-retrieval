package io.effective.retrieval.tests.uncertainty;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 167 cross-module test fixtures: a synthetic graph (over the public {@link GraphSnapshotStore} build
 * path) for the describe + parity tests. Same idiom set the core-runtime fixtures use, expressed via the public
 * API only.
 */
final class UncertaintyCrossModuleFixtures {

    static final String GEN = "generation-uncertainty-xm";
    static final String SUBJECT = "java.method:com.acme.Svc#m()";

    private UncertaintyCrossModuleFixtures() {
    }

    private static Evidence ev(String path, int line, Confidence confidence) {
        return new Evidence("test", path, line, line, "snippet", "fixture", confidence);
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Builder add(String id, String kind, String name) {
            artifacts.add(new Artifact(id, kind, "root", name, name, name, name, "src/" + name + ".java",
                    Map.of(), "test", GEN, List.of(ev("src/" + name + ".java", 1, Confidence.EXACT))));
            return this;
        }

        Builder calls(String from, String to, Confidence confidence) {
            return calls(from, to, confidence, Map.of());
        }

        Builder calls(String from, String to, Confidence confidence, Map<String, Object> fields) {
            String id = "calls:" + from + "->" + to;
            links.add(new Link(id, from, to, "calls", confidence, "fixture-call", fields, "test", GEN,
                    List.of(ev("src/call.java", 1, confidence))));
            return this;
        }

        Builder fallbackCall(String from, String to, Confidence confidence, int candidateCount) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("resolutionStrategy", "declaring-class-fallback");
            f.put("candidateCount", candidateCount);
            return calls(from, to, confidence, f);
        }

        Builder declares(String typeId, String memberId) {
            String id = "declares:" + typeId + "->" + memberId;
            links.add(new Link(id, typeId, memberId, "declares", Confidence.EXACT, "fixture-declares", Map.of(),
                    "test", GEN, List.of(ev("src/decl.java", 1, Confidence.EXACT))));
            return this;
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        }
    }

    static Builder builder() {
        return new Builder();
    }

    /** A mixed-confidence subject: 1 HEURISTIC caller + 1 INFERRED callee + 1 declaring-class-fallback callee. */
    static GraphSnapshot mixedConfidence() {
        return builder()
                .add(SUBJECT, "java.method", "m")
                .add("java.method:com.acme.H#h()", "java.method", "h")
                .add("java.method:com.acme.I#i()", "java.method", "i")
                .add("java.class:com.acme.Base", "java.class", "Base")
                .calls("java.method:com.acme.H#h()", SUBJECT, Confidence.HEURISTIC)
                .calls(SUBJECT, "java.method:com.acme.I#i()", Confidence.INFERRED)
                .fallbackCall(SUBJECT, "java.class:com.acme.Base", Confidence.HEURISTIC, 3)
                .build();
    }

    /**
     * I-3 (167 remediation) stressing fixture: a subject with MANY HEURISTIC callees carrying LONG ids, so the
     * full uncertainty block alone is large (well past the per-list cap and near the byte budget). Used to prove
     * the describe surface trims the block to its remaining headroom so block + envelope co-reside ≤ the ceiling.
     */
    static GraphSnapshot manyLongHeuristicCallees(int count) {
        Builder b = builder().add(SUBJECT, "java.method", "m");
        String longSuffix = "X".repeat(900); // long ids → each heuristicLink row is large.
        for (int i = 0; i < count; i++) {
            String callee = "java.method:com.acme.very.long.pkg." + longSuffix + ".Callee" + i + "#deepMethod()";
            b.add(callee, "java.method", "c" + i)
                    .calls(SUBJECT, callee, Confidence.HEURISTIC,
                            Map.of("resolutionStrategy", "declaring-class-fallback"));
        }
        return b.build();
    }

    /** An only-EXACT subject: 1 EXACT caller + 1 EXACT callee → clean block. */
    static GraphSnapshot allExact() {
        return builder()
                .add(SUBJECT, "java.method", "m")
                .add("java.method:com.acme.E#e()", "java.method", "e")
                .add("java.method:com.acme.F#f()", "java.method", "f")
                .calls("java.method:com.acme.E#e()", SUBJECT, Confidence.EXACT)
                .calls(SUBJECT, "java.method:com.acme.F#f()", Confidence.EXACT)
                .build();
    }
}
