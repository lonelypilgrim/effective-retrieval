package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 113 test fixtures: a builder that constructs {@link GraphSnapshot}s in ADVERSARIAL (non-sorted)
 * insertion order so the determinism/tie-break assertions prove the SORT drives the result, plus a throwing
 * {@code linksUnboundedScan} decorator that fails any read-path unbounded scan loudly (FR-013).
 */
final class CoverageFixtures {

    static final String GEN = "generation-test";
    private static final List<Evidence> EVIDENCE =
            List.of(new Evidence("test", "Fixture.java", 1, 1, "snippet", "fixture", Confidence.EXACT));

    private CoverageFixtures() {
    }

    static Artifact artifact(String id, String kind, String name) {
        return new Artifact(id, kind, "root", name, name, name, name, "src/" + name + ".java",
                Map.of(), "test", GEN, EVIDENCE);
    }

    static Link link(String sourceId, String targetId, String type, Confidence confidence) {
        return new Link(type + ":" + sourceId + "->" + targetId, sourceId, targetId, type, confidence,
                "fixture-link", Map.of(), "test", GEN, EVIDENCE);
    }

    static Builder builder() {
        return new Builder();
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Builder add(String id, String kind, String name) {
            artifacts.add(artifact(id, kind, name));
            return this;
        }

        Builder calls(String sourceId, String targetId, Confidence confidence) {
            links.add(link(sourceId, targetId, "calls", confidence));
            return this;
        }

        Builder tests(String sourceId, String targetId, Confidence confidence) {
            links.add(link(sourceId, targetId, "tests", confidence));
            return this;
        }

        Builder declares(String typeId, String memberId) {
            links.add(link(typeId, memberId, "declares", Confidence.EXACT));
            return this;
        }

        Builder rawLink(Link link) {
            links.add(link);
            return this;
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        }

        GraphSnapshot buildNoUnboundedScan() {
            return new NoUnboundedScanSnapshot(build());
        }
    }

    /** Decorator: delegates every bounded accessor but THROWS on {@link #linksUnboundedScan()} (FR-013). */
    static final class NoUnboundedScanSnapshot implements GraphSnapshot {
        private final GraphSnapshot delegate;

        NoUnboundedScanSnapshot(GraphSnapshot delegate) {
            this.delegate = delegate;
        }

        @Override
        public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("TestCoverageReadModel called linksUnboundedScan() on the read path "
                    + "(FR-013 violation: coverage MUST come from per-node linksFrom/linksTo)");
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
