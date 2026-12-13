package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.util.Optional;

/**
 * Feature 166 — delegating {@link GraphSnapshot} that THROWS on {@code linksUnboundedScan()} AND on
 * {@code artifacts()} (SC-009 / O-3). The bounded-reads proof must cover BOTH the full-link scan and the
 * full-artifact scan: a rule iterating every artifact (instead of bounded per-id reads) fails loudly.
 */
final class ThrowingScanSnapshot implements GraphSnapshot {

    private final GraphSnapshot delegate;

    ThrowingScanSnapshot(GraphSnapshot delegate) {
        this.delegate = delegate;
    }

    @Override
    public Iterable<Link> linksUnboundedScan() {
        throw new AssertionError("negative-constraints rule called linksUnboundedScan() (SC-009 violation)");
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
        throw new AssertionError("negative-constraints rule called artifacts() (SC-009 full-artifact-scan violation)");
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
