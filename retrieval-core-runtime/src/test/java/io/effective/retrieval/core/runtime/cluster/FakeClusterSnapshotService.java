package io.effective.retrieval.core.runtime.cluster;

import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshotService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Hand-rolled audit double for the 059 no-unbounded-iteration guard. Mirrors
 * 058's {@code FakeSnapshot.linksUnboundedScan} pattern (FR-004).
 *
 * <p>Configurable per call path: tests choose what is allowed via the audit
 * mode set at construction time. Disallowed operations throw
 * {@link AssertionError} immediately so the test fails loudly on accidental
 * unbounded iteration.
 *
 * <p>Construction modes:
 * <ul>
 *   <li>{@link Mode#MEMBERSHIP_ONLY} (for {@code cluster_for_artifact} and the
 *       058 {@code FETCH_CLUSTER} emission path): allows
 *       {@link #membershipFor(String)} + a single {@link #findById(String)};
 *       FORBIDS {@link #all()} entirely.</li>
 *   <li>{@link Mode#DESCRIBE_CLUSTER}: allows
 *       {@link #findById(String)} (once) for the subject + bounded subsequent
 *       calls for neighbor resolution; FORBIDS {@link #all()}.</li>
 *   <li>{@link Mode#LIST_CLUSTERS}: allows {@link #all()} once; FORBIDS
 *       {@link #membershipFor(String)} (a list-page call has no artifact
 *       context).</li>
 *   <li>{@link Mode#UNRESTRICTED}: allows everything — for happy-path setup
 *       tests where only correctness, not audit, is under test.</li>
 * </ul>
 */
public final class FakeClusterSnapshotService implements ClusterSnapshotService {

    public enum Mode { MEMBERSHIP_ONLY, DESCRIBE_CLUSTER, LIST_CLUSTERS, UNRESTRICTED }

    private final Map<String, ClusterRecord> byId = new HashMap<>();
    private final Map<String, ClusterMembership> byArtifact = new HashMap<>();
    private final List<ClusterRecord> ordered;
    private final boolean stale;
    private final Mode mode;
    private int findByIdCalls;
    private int allCalls;
    private int membershipCalls;

    public FakeClusterSnapshotService(List<ClusterRecord> clusters,
                                     List<ClusterMembership> memberships,
                                     boolean stale,
                                     Mode mode) {
        this.ordered = List.copyOf(clusters);
        this.stale = stale;
        this.mode = mode;
        for (ClusterRecord record : clusters) {
            byId.put(record.id(), record);
        }
        for (ClusterMembership membership : memberships) {
            byArtifact.put(membership.artifactId(), membership);
        }
    }

    @Override
    public Optional<ClusterRecord> findById(String clusterId) {
        findByIdCalls++;
        return Optional.ofNullable(byId.get(clusterId));
    }

    @Override
    public Optional<ClusterMembership> membershipFor(String artifactId) {
        if (mode == Mode.LIST_CLUSTERS) {
            throw new AssertionError(
                    "membershipFor must not be called from a list_clusters path (FR-004 audit)");
        }
        membershipCalls++;
        return Optional.ofNullable(byArtifact.get(artifactId));
    }

    @Override
    public List<ClusterRecord> all() {
        if (mode == Mode.MEMBERSHIP_ONLY || mode == Mode.DESCRIBE_CLUSTER) {
            throw new AssertionError("all() must not be called on a "
                    + mode + " path (FR-004 audit — use membershipFor / findById)");
        }
        allCalls++;
        return ordered;
    }

    @Override
    public boolean isStale() {
        return stale;
    }

    public int findByIdCalls() { return findByIdCalls; }
    public int allCalls() { return allCalls; }
    public int membershipCalls() { return membershipCalls; }
}
