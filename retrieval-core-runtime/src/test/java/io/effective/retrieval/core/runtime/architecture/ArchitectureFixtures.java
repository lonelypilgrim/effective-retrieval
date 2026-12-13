package io.effective.retrieval.core.runtime.architecture;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 111 test fixtures: a builder that constructs {@link GraphSnapshot}s in ADVERSARIAL (non-sorted)
 * insertion order so the determinism/tie-break assertions prove the SORT (not insertion order) drives the
 * result (PLAN-CRITIQUE M1), and the throwing {@code linksUnboundedScan} decorator (PLAN-CRITIQUE M3).
 */
final class ArchitectureFixtures {

    static final String GEN = "generation-test";
    private static final List<Evidence> EVIDENCE =
            List.of(new Evidence("test", "Fixture.java", 1, 1, "snippet", "fixture", Confidence.EXACT));

    private ArchitectureFixtures() {
    }

    static Artifact artifact(String id, String kind, String name, String role) {
        Map<String, Object> fields = role == null ? Map.of() : Map.of(ArchitecturalRole.FIELD, role);
        return new Artifact(id, kind, "root", name, name, name, name, "src/" + name + ".java",
                fields, "test", GEN, EVIDENCE);
    }

    static Link link(String sourceId, String targetId, String type) {
        return new Link(type + ":" + sourceId + "->" + targetId, sourceId, targetId, type,
                Confidence.EXACT, "fixture-link", Map.of(), "test", GEN, EVIDENCE);
    }

    /** A snapshot builder that records artifacts/links so callers can drive adversarial insertion order. */
    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Builder add(Artifact artifact) {
            artifacts.add(artifact);
            return this;
        }

        Builder add(String id, String kind, String name, String role) {
            return add(artifact(id, kind, name, role));
        }

        Builder link(String sourceId, String targetId, String type) {
            links.add(ArchitectureFixtures.link(sourceId, targetId, type));
            return this;
        }

        /** Returns the real snapshot (allows linksUnboundedScan). */
        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        }

        /** Wraps the built snapshot so any linksUnboundedScan call fails the test loudly (FR-012). */
        GraphSnapshot buildNoUnboundedScan() {
            return new NoUnboundedScanSnapshot(build());
        }
    }

    static Builder builder() {
        return new Builder();
    }

    static IndexingManifest manifest(int artifactCount, Map<String, Integer> kindCounts,
                                     Map<String, Integer> rootOriginCounts) {
        return new IndexingManifest(GEN, artifactCount, kindCounts, List.of(), List.of(),
                "2026-06-02T00:00:00Z", rootOriginCounts, Map.of());
    }

    /**
     * Decorator that delegates every bounded accessor but THROWS on {@link #linksUnboundedScan()}, mirroring
     * 059's {@code FakeClusterSnapshotService} disallowed-iteration guard. Any accidental unbounded scan on
     * the read path fails the test (FR-012, constitution VI).
     */
    static final class NoUnboundedScanSnapshot implements GraphSnapshot {
        private final GraphSnapshot delegate;

        NoUnboundedScanSnapshot(GraphSnapshot delegate) {
            this.delegate = delegate;
        }

        @Override
        public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("ArchitectureReadModel called linksUnboundedScan() on the read path "
                    + "(FR-012 violation: degree MUST come from per-node linksFrom/linksTo)");
        }

        @Override
        public String schemaVersion() {
            return delegate.schemaVersion();
        }

        @Override
        public String artifactGenerationId() {
            return delegate.artifactGenerationId();
        }

        @Override
        public String graphGenerationId() {
            return delegate.graphGenerationId();
        }

        @Override
        public long artifactCount() {
            return delegate.artifactCount();
        }

        @Override
        public long linkCount() {
            return delegate.linkCount();
        }

        @Override
        public java.util.Optional<Artifact> artifact(String id) {
            return delegate.artifact(id);
        }

        @Override
        public boolean exists(String id) {
            return delegate.exists(id);
        }

        @Override
        public Iterable<Artifact> artifacts() {
            return delegate.artifacts();
        }

        @Override
        public Iterable<String> neighborsOut(String id) {
            return delegate.neighborsOut(id);
        }

        @Override
        public Iterable<String> neighborsIn(String id) {
            return delegate.neighborsIn(id);
        }

        @Override
        public Iterable<Link> linksFrom(String id) {
            return delegate.linksFrom(id);
        }

        @Override
        public Iterable<Link> linksTo(String id) {
            return delegate.linksTo(id);
        }
    }
}
