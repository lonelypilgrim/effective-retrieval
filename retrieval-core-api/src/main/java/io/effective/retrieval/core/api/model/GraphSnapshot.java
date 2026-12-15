package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Optional;

/**
 * Read-only view of a generation's graph snapshot (Feature 055 interface
 * refactor; replaces the prior Java {@code record GraphSnapshot}).
 *
 * <p>Backends implement this interface to expose the structural backbone of a
 * single indexing generation. {@code InMemoryGraphSnapshot} (in
 * {@code retrieval-graph-snapshot}) is the first concrete implementation;
 * future mmap / RocksDB / incremental backends plug in behind the same
 * surface.
 *
 * <p>Schema-version constant: see {@link GraphSnapshotSchemaVersions#GRAPH_SNAPSHOT_V1}.
 *
 * <h2>Behavioral contracts (pinned by {@code GraphSnapshotInterfaceContractTest})</h2>
 *
 * <ul>
 *   <li><b>Unknown id (FR-005)</b>: {@link #linksFrom(String)},
 *       {@link #linksTo(String)}, {@link #neighborsOut(String)}, and
 *       {@link #neighborsIn(String)} MUST return an empty {@link Iterable}
 *       for ids not present in the snapshot. Never {@code null}, never
 *       throws.</li>
 *   <li><b>Null/empty id (FR-006, FR-007)</b>: {@link #artifact(String)}
 *       MUST return {@link Optional#empty()} for {@code null}, empty, or
 *       unknown ids. {@link #exists(String)} MUST return {@code false} for
 *       the same inputs. Never throws.</li>
 *   <li><b>Iteration order (FR-008)</b>: {@link #artifacts()} MUST iterate
 *       in Builder insertion order (post-dedup). Per-source neighbor lists
 *       returned by {@link #neighborsOut(String)} / {@link #neighborsIn(String)}
 *       MUST be in CSR insertion order (Builder {@code addLink} order, post
 *       {@code Link.merge} dedup). Stable across save&rarr;load round trips
 *       for a given input.</li>
 *   <li><b>Independent iterators</b>: successive calls to any
 *       {@code Iterable}-returning method MUST return independent iterables;
 *       iterating one MUST NOT affect another.</li>
 *   <li><b>Lazy materialization (FR-011)</b>: {@code Artifact} and
 *       {@code Link} records returned by these methods are
 *       {@link Object#equals(Object) equals} to the records supplied to the
 *       Builder, but consumers MUST NOT rely on reference identity
 *       ({@code ==}) of {@code Artifact} or {@code Link} records across
 *       calls. Implementations MAY materialize fresh instances per
 *       iteration.</li>
 *   <li><b>Concurrent reads (FR-012)</b>: implementations MUST be safe for
 *       concurrent reads after construction completes. Build-side
 *       (e.g., a Builder) is single-threaded.</li>
 * </ul>
 *
 * <h2>Ledger entry</h2>
 *
 * <p>The 054 {@code record GraphSnapshot} type is deleted by Feature 055;
 * its accessors are replaced by the interface methods declared here. Single
 * major ledger entry: {@code graph_snapshot_interface} (binary-incompatible
 * API change; wire format unchanged at {@code graph-snapshot.v1}). See
 * {@code specs/055-graph-snapshot-interface/contracts/contract-changes.md}
 * for the migration mapping.
 */
public interface GraphSnapshot {

    /**
     * On-disk schema version of the snapshot the implementation was built
     * from. Currently always {@link GraphSnapshotSchemaVersions#GRAPH_SNAPSHOT_V1};
     * future schema bumps would change this.
     */
    String schemaVersion();

    /** Stable identifier for the artifact-set generation. */
    String artifactGenerationId();

    /**
     * Stable identifier for the graph (links + adjacency) generation. May
     * lag {@link #artifactGenerationId()} during incremental indexing
     * (future).
     */
    String graphGenerationId();

    /** O(1). Number of unique artifacts in the snapshot. */
    long artifactCount();

    /** O(1). Number of unique (post-{@code Link.merge}-dedup) links in the snapshot. */
    long linkCount();

    /**
     * O(1) average single-artifact lookup.
     *
     * @return the artifact with the given id, or {@link Optional#empty()}
     *         if {@code id} is {@code null}, empty, or not present in the
     *         snapshot. Never throws.
     */
    Optional<Artifact> artifact(String id);

    /**
     * O(1) average membership test.
     *
     * @return {@code true} iff {@link #artifact(String)} would return a
     *         present {@link Optional} for the same {@code id}. Returns
     *         {@code false} for {@code null}, empty, or unknown ids.
     *         Never throws.
     */
    boolean exists(String id);

    /**
     * All artifacts in the snapshot. Iteration order is Builder insertion
     * order (post-dedup), stable across save&rarr;load round trips.
     */
    Iterable<Artifact> artifacts();

    /**
     * Exact source-location lookup in snapshot order, without a graph scan.
     * Empty optional means unsupported. An available lookup returns an empty
     * iterable for unknown, null or blank locations. Materialize only on demand.
     */
    default Optional<Iterable<Artifact>> artifactsAtSource(String location) {
        return Optional.empty();
    }

    /**
     * Outgoing neighbors of {@code id} (target artifact ids of links where
     * {@code id} is the source). Per-source order is CSR insertion order.
     *
     * @return an iterable of target ids; empty iterable if {@code id} is
     *         unknown. Never {@code null}, never throws.
     */
    Iterable<String> neighborsOut(String id);

    /**
     * Incoming neighbors of {@code id}. Symmetric to
     * {@link #neighborsOut(String)} with direction reversed.
     */
    Iterable<String> neighborsIn(String id);

    /**
     * Outgoing links of {@code id}, materialized lazily as the iterator is
     * walked. O(degree) work and O(degree) record allocations per
     * iteration.
     *
     * @return an iterable of outgoing links; empty iterable if {@code id}
     *         is unknown. Never {@code null}, never throws. Successive
     *         iterations may materialize fresh {@link Link} instances that
     *         are {@code equals} but not necessarily {@code ==}.
     */
    Iterable<Link> linksFrom(String id);

    /**
     * Incoming links of {@code id}. Symmetric to
     * {@link #linksFrom(String)} with direction reversed.
     */
    Iterable<Link> linksTo(String id);

    /**
     * <strong>Opt-in unbounded full-link scan.</strong> Required by the
     * save path for serialization and by diagnostic workflows.
     *
     * <p><strong>MUST NOT be called on per-retrieval-call paths</strong>
     * ({@code search}, {@code traverse}, {@code trace_path},
     * {@code flow_explain}, {@code impact}); save and diagnostic paths MAY
     * call it. For per-node access use {@link #linksFrom(String)} /
     * {@link #linksTo(String)} instead. Enforced statically by
     * {@code GraphSnapshotLinksUnboundedScanCallSiteAuditTest} (FR-004 /
     * SC-012).
     *
     * @return all links in the snapshot, in iteration order
     *         (implementation-defined; typically dedup'd-link insertion
     *         order in the Builder). Materializes records lazily.
     */
    Iterable<Link> linksUnboundedScan();

    /**
     * Feature 268 (FR-011) — whether this snapshot CAPTURED the dropped-link set during construction.
     *
     * <p>The {@code link.dangling} detector keys off this to distinguish "captured, but no links were
     * dropped" (an honest empty list) from "this snapshot implementation does not capture drops at all"
     * (the detector emits {@code detect_smells.dangling.dropped_set_unavailable} rather than a silent
     * zero). The default is {@code false} so a non-capturing backend is honest by construction; the
     * in-memory backend overrides it to {@code true}.
     */
    default boolean hasDroppedLinkCapture() {
        return false;
    }

    /**
     * Feature 268 (FR-010/FR-012b) — the immutable set of links pruned during snapshot construction
     * because a source or target id was absent (today otherwise discarded). Each retained {@link Link}
     * carries its full data: source id, target id, {@code type}, {@code confidence}, and evidence
     * (path + 1-based lines), so {@code link.dangling} can satisfy the FR-010 evidence list, the FR-012b
     * worst-of, and the aggregation/truncation goldens.
     *
     * <p>The default is an EMPTY list (paired with {@link #hasDroppedLinkCapture()} returning
     * {@code false}); a capturing backend overrides BOTH. Never {@code null}.
     */
    default List<Link> droppedLinks() {
        return List.of();
    }

    /**
     * Feature 493 (research R1, R12) — whether at least one stored link's {@code fields} carries {@code key}, so a
     * bounded read path can tell "this index carries no such link" from "this artifact has none" without naming any
     * plugin link type (Constitution I): a consumer asks for a core-owned facet key such as
     * {@code LinkFacetFields.SITES}. Answered from memory, never by a disk read. The default is {@code false}: an
     * implementation that cannot answer makes its callers report the gap rather than claim the links were
     * considered. {@code null} or blank is never held. Presence is key presence: a link whose value under
     * {@code key} is malformed (an empty or non-list {@code sites}) still counts as held, though no consumer reads it
     * as a type reference. No producer emits such a link (java-source's {@code sites} is never empty).
     */
    default boolean holdsLinkField(String key) {
        return false;
    }
}
