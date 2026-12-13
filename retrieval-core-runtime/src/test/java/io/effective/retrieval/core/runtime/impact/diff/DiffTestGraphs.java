package io.effective.retrieval.core.runtime.impact.diff;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;

/** Feature 531: small snapshots for the span-index and diff-seed tests. */
final class DiffTestGraphs {

    private DiffTestGraphs() {
    }

    static GraphSnapshot snapshot(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts, links);
    }

    /** An artifact whose primary evidence spans {@code start..end} in {@code path}. */
    static Artifact withEvidence(String id, String kind, String path, int start, int end) {
        return new Artifact(id, kind, "p", id, id, "summary", "search", null, Map.of(), "diff-test",
                "generation-1", List.of(new Evidence("diff-test", path, start, end, id, "fixture",
                        Confidence.EXACT)));
    }

    /** An artifact whose evidence names {@code path} (or no path) but no lines, and no line-bearing location. */
    static Artifact withoutLines(String id, String kind, String path) {
        return new Artifact(id, kind, "p", id, id, "summary", "search", path, Map.of(), "diff-test",
                "generation-1", List.of(new Evidence("diff-test", path, null, null, id, "fixture",
                        Confidence.EXACT)));
    }
}
