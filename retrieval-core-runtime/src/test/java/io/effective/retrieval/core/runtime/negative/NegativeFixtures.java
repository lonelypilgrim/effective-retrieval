package io.effective.retrieval.core.runtime.negative;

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
 * Feature 166 core-runtime test fixtures: a SYNTHETIC graph builder (no large corpus data) over the public
 * {@link GraphSnapshotStore} build path, plus a {@code rule(...)} factory for injecting a deterministic stub
 * rule into {@link NegativeConstraintsReadModel} (so severity/ordering/cap/determinism logic is testable in
 * isolation of the real evaluators).
 */
final class NegativeFixtures {

    static final String GEN = "generation-negative";

    private NegativeFixtures() {
    }

    static Evidence evidence(String sourcePath, int line, Confidence confidence) {
        return new Evidence("test", sourcePath, line, line, "snippet", "fixture", confidence);
    }

    static Artifact artifact(String id, String kind, String name, String sourcePath, int line,
                             Map<String, Object> fields, Confidence confidence) {
        return new Artifact(id, kind, "root", name, name, name, name, sourcePath, fields, "test", GEN,
                List.of(evidence(sourcePath, line, confidence)));
    }

    static Builder builder() {
        return new Builder();
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Builder add(String id, String kind, String name, String sourcePath, int line) {
            return add(id, kind, name, sourcePath, line, Map.of(), Confidence.EXACT);
        }

        Builder add(String id, String kind, String name, String sourcePath, int line,
                    Map<String, Object> fields, Confidence confidence) {
            artifacts.add(artifact(id, kind, name, sourcePath, line, fields, confidence));
            return this;
        }

        Builder link(String sourceId, String targetId, String type, Confidence confidence,
                     String file, int line) {
            String id = type + ":" + sourceId + "->" + targetId;
            links.add(new Link(id, sourceId, targetId, type, confidence, "fixture-link", Map.of(), "test", GEN,
                    List.of(new Evidence("test", file, line, line, "snippet", "fixture", confidence))));
            return this;
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        }

        GraphSnapshot buildNoUnboundedScan() {
            return new ThrowingGraphSnapshotTestSupport(build());
        }
    }

    static Map<String, Object> fields(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }

    /** A stub rule that always emits the supplied raw constraints for any subject (test injection). */
    static NegativeConstraintRule stubRule(String code, List<RawConstraint> constraints) {
        return new NegativeConstraintRule() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public boolean appliesTo(Artifact subject) {
                return true;
            }

            @Override
            public List<RawConstraint> evaluate(GraphSnapshot snapshot, Artifact subject,
                                                NegativeConstraintsConfig config, List<String> diagnostics) {
                return constraints;
            }
        };
    }
}
