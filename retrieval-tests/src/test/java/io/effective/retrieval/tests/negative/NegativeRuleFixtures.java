package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 166 graph-fixture builder for the per-rule FIRING tests (I2): MINIMAL, REALISTIC fixtures over the
 * public {@link GraphSnapshotStore} build path, plus a {@code compose(...)} convenience that runs the REAL
 * {@link NegativeConstraintsReadModel} (all five rules) against a subject id.
 *
 * <p>These integration fixtures — not the import-guard test — are what make a drifted namespaced STRING fail
 * loudly: each firing assertion pins the EXACT expected evidence id.
 */
final class NegativeRuleFixtures {

    static final String GEN = "generation-negative-rules";

    private NegativeRuleFixtures() {
    }

    static Builder builder() {
        return new Builder();
    }

    static NegativeConstraintsBlock compose(GraphSnapshot snapshot, String subjectId) {
        return compose(snapshot, subjectId, NegativeConstraintsConfig.DEFAULT, new ArrayList<>());
    }

    static NegativeConstraintsBlock compose(GraphSnapshot snapshot, String subjectId,
                                            NegativeConstraintsConfig config, List<String> diagnostics) {
        Artifact subject = snapshot.artifact(subjectId).orElseThrow(
                () -> new IllegalArgumentException("no subject: " + subjectId));
        return new NegativeConstraintsReadModel().compose(snapshot, subject, config, null, diagnostics);
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Builder artifact(String id, String kind, String name, String sourcePath, int line) {
            return artifact(id, kind, name, sourcePath, line, Map.of(), Confidence.EXACT);
        }

        Builder artifact(String id, String kind, String name, String sourcePath, int line,
                         Map<String, Object> fields, Confidence confidence) {
            artifacts.add(new Artifact(id, kind, "root", name, name, name, name, sourcePath, fields, "test", GEN,
                    List.of(new Evidence("test", sourcePath, line, line, "snippet", "fixture", confidence))));
            return this;
        }

        Builder link(String sourceId, String targetId, String type, Confidence confidence,
                     String file, int line) {
            String id = type + ":" + sourceId + "->" + targetId;
            links.add(new Link(id, sourceId, targetId, type, confidence, "fixture-link", Map.of(), "test", GEN,
                    List.of(new Evidence("test", file, line, line, "snippet", "fixture", confidence))));
            return this;
        }

        /** A {@code declares} edge ({@code type --declares--> member}). */
        Builder declares(String typeId, String memberId) {
            return link(typeId, memberId, "declares", Confidence.EXACT, "decl.java", 1);
        }

        GraphSnapshot build() {
            // ADVERSARIAL insertion order is irrelevant here (the read model sorts); build as-added.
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

    static Map<String, Object> annotations(String... names) {
        return fields("annotations", List.of(names));
    }
}
