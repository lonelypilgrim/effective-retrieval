package io.effective.retrieval.core.runtime.validate;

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
 * Feature 151 test fixtures: a SYNTHETIC {@link GraphSnapshot} builder (no OpenMRS corpus data) with
 * per-artifact source paths + per-link confidence, mirroring the REAL stored link directions verified against
 * the live corpus: {@code configured_as} bean→class; {@code injects} injector→injected; {@code web.handled_by}
 * servlet→class; {@code maps_to} entity→table; {@code changeset.creates_table} changeset→table; {@code calls}
 * caller→callee; {@code tests} test→class; {@code configures} config→class; {@code spring.endpoint.handled_by}
 * endpoint→method; {@code declares} type→member; {@code bean.backs_action} action→bean;
 * {@code class.implements_statement}/{@code renders_template} per their plugins.
 *
 * <p>Supports adversarial insertion order (the determinism test shuffles) and exposes a throwing
 * {@code linksUnboundedScan} decorator that fails any read-path unbounded scan loudly (O2 audit).
 */
final class ValidateRefactoringFixtures {

    static final String GEN = "generation-validate";

    private ValidateRefactoringFixtures() {
    }

    static Artifact artifact(String id, String kind, String name, String sourcePath, Confidence confidence) {
        Evidence ev = new Evidence("test", sourcePath, 10, 20, "snippet", "fixture", confidence);
        return new Artifact(id, kind, "root", name, name, name, name, sourcePath,
                Map.of(), "test", GEN, List.of(ev));
    }

    static Builder builder() {
        return new Builder();
    }

    static final class Builder {
        private final List<Artifact> artifacts = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Builder add(String id, String kind, String name, String sourcePath) {
            return add(id, kind, name, sourcePath, Confidence.EXACT);
        }

        Builder add(String id, String kind, String name, String sourcePath, Confidence confidence) {
            artifacts.add(artifact(id, kind, name, sourcePath, confidence));
            return this;
        }

        Builder link(String sourceId, String targetId, String type, Confidence confidence) {
            links.add(makeLink(sourceId, targetId, type, confidence, evidenceFor(type)));
            return this;
        }

        /** Direct {@link Link} append (for adversarial insertion-order tests). */
        Builder rawLink(Link link) {
            links.add(link);
            return this;
        }

        List<Link> links() {
            return List.copyOf(links);
        }

        List<Artifact> artifacts() {
            return List.copyOf(artifacts);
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

    static Link makeLink(String sourceId, String targetId, String type, Confidence confidence,
                         Evidence evidence) {
        return new Link(type + ":" + sourceId + "->" + targetId, sourceId, targetId, type, confidence,
                "fixture-link", Map.of(), "test", GEN, List.of(evidence));
    }

    /** The contract-declaration (edit) site evidence per link type (I-C). */
    private static Evidence evidenceFor(String type) {
        String path = switch (type) {
            case "injects", "configured_as" -> "spring/applicationContext.xml";
            case "web.handled_by" -> "WEB-INF/web.xml";
            case "changeset.creates_table" -> "liquibase/schema.xml";
            case "maps_to" -> "hibernate/Mapping.hbm.xml";
            case "spring.endpoint.handled_by" -> "Controller.java";
            case "configures" -> "config.properties";
            default -> "Link.java";
        };
        return new Evidence("test", path, 42, 44, "<element/>", "fixture", Confidence.EXACT);
    }

    /** Decorator: delegates every bounded accessor but THROWS on {@link #linksUnboundedScan()} (O2 audit). */
    static final class NoUnboundedScanSnapshot implements GraphSnapshot {
        private final GraphSnapshot delegate;

        NoUnboundedScanSnapshot(GraphSnapshot delegate) {
            this.delegate = delegate;
        }

        @Override
        public Iterable<Link> linksUnboundedScan() {
            throw new AssertionError("ValidateRefactoringReadModel called linksUnboundedScan() on the read "
                    + "path (O2 violation: validate_refactoring MUST come from per-node artifact/linksFrom/"
                    + "linksTo/exists)");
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

        // Feature 493 (research R1): a decorator must pass presence through, or the read path sees "not held".
        @Override
        public boolean holdsLinkField(String key) {
            return delegate.holdsLinkField(key);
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
