package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.util.Optional;

/**
 * Feature 166 (T005/SC-009) — a {@link GraphSnapshot} decorator that delegates every BOUNDED accessor but
 * THROWS on {@link #linksUnboundedScan()}. The {@code GraphSnapshot} interface is read-only (no mutators), so
 * "no mutation" is structurally guaranteed; this double makes any unbounded-scan call on the read path fail
 * loudly (FR-004/SC-009).
 */
final class ThrowingGraphSnapshotTestSupport implements GraphSnapshot {

    private final GraphSnapshot delegate;

    ThrowingGraphSnapshotTestSupport(GraphSnapshot delegate) {
        this.delegate = delegate;
    }

    @Override
    public Iterable<Link> linksUnboundedScan() {
        throw new AssertionError("NegativeConstraintsReadModel called linksUnboundedScan() on the read path "
                + "(FR-004/SC-009 violation: negative-constraints MUST come from bounded "
                + "artifact/linksFrom/linksTo reads)");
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
