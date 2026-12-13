package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 152 test fixtures — a SYNTHETIC {@link GraphSnapshot} builder (no OpenMRS corpus data) mirroring the
 * REAL stored link directions: {@code calls} caller→callee; {@code same_method_as} test→sibling;
 * {@code tests} test→class/method (naming); {@code declares} type→member; {@code configured_as} bean→class;
 * {@code injects} injector→injected. Supports adversarial insertion order (the determinism test shuffles) and
 * a throwing {@code linksUnboundedScan} decorator (the bounded-path audit).
 *
 * <p>Coverage delegate recap: for a {@code java.method} subject, {@code coverage(methodId)} surfaces a
 * covering test via {@code test --calls--> method} (direct) OR
 * {@code test --same_method_as--> sibling --calls--> method} (the 118 join) as {@code call-evidence}, and via
 * {@code test --tests--> method} as {@code naming-only}; for a {@code java.class} subject,
 * {@code coverage(classId)} surfaces {@code test --tests--> class} as {@code naming-only}.
 */
final class RecommendTestsFixtures {

    static final String GEN = "generation-recommend";

    private RecommendTestsFixtures() {
    }

    static Builder builder() {
        return new Builder();
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Builder artifact(String id, String kind, String name, String sourceLocation) {
            Evidence ev = new Evidence("test", sourceLocation, 10, 20, "snippet", "fixture", Confidence.EXACT);
            artifacts.add(new Artifact(id, kind, "root", name, name, name, name, sourceLocation,
                    Map.of(), "test", GEN, List.of(ev)));
            return this;
        }

        /** A java.method artifact under api/src/main. */
        Builder method(String id, String name) {
            return artifact(id, "java.method", name, "api/src/main/java/Prod.java");
        }

        /** A java.class artifact. */
        Builder clazz(String id, String name) {
            return artifact(id, "java.class", name, "api/src/main/java/Prod.java");
        }

        /** A test.junit.method artifact (its test class FQN is the id between the kind prefix and '#'). */
        Builder testMethod(String id, String name, String sourceLocation) {
            return artifact(id, "test.junit.method", name, sourceLocation);
        }

        Builder link(String sourceId, String targetId, String type, Confidence confidence) {
            links.add(new Link(type + ":" + sourceId + "->" + targetId, sourceId, targetId, type, confidence,
                    "fixture", Map.of(), "test", GEN,
                    List.of(new Evidence("test", "Link.java", 1, 2, "x", "fixture", Confidence.EXACT))));
            return this;
        }

        Builder rawLink(Link link) {
            links.add(link);
            return this;
        }

        GraphSnapshot build() {
            return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
        }

        GraphSnapshot buildShuffled(long seed) {
            List<Link> shuffled = new ArrayList<>(links);
            java.util.Collections.shuffle(shuffled, new java.util.Random(seed));
            List<Artifact> shuffledArtifacts = new ArrayList<>(artifacts);
            java.util.Collections.shuffle(shuffledArtifacts, new java.util.Random(seed * 31 + 7));
            return new GraphSnapshotStore().build(GEN, GEN, shuffledArtifacts, shuffled);
        }

        GraphSnapshot buildNoUnboundedScan() {
            return new NoUnboundedScanSnapshot(build());
        }
    }

    /** Decorator: delegates every bounded accessor but THROWS on {@link #linksUnboundedScan()}. */
    static final class NoUnboundedScanSnapshot implements GraphSnapshot {
        private final GraphSnapshot delegate;

        NoUnboundedScanSnapshot(GraphSnapshot delegate) {
            this.delegate = delegate;
        }

        @Override
        public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("RecommendTestsReadModel called linksUnboundedScan() on the read path "
                    + "(bounded-path violation: recommend_tests MUST come from per-node artifact/linksFrom/"
                    + "linksTo + the delegated coverage walk)");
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
        public Optional<Artifact> artifact(String id) {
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
