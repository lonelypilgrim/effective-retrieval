package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;

/**
 * In-memory {@link GraphSnapshot} backed by parallel attribute arrays and
 * CSR adjacency. Feature 055 first concrete implementation of the
 * {@code GraphSnapshot} interface.
 *
 * <p><strong>Construction</strong>: only via {@link #builder()}. The class
 * has no public constructor; all fields are package-private and {@code final},
 * populated exactly once by {@link Builder#build()}.
 *
 * <p><strong>Memory layout</strong>: artifact attributes live in 10
 * parallel arrays indexed by handle (0..artifactCount-1); link attributes
 * live in 10 parallel arrays indexed by edge ordinal (0..linkCount-1).
 * Adjacency is CSR (Compressed Sparse Row) over int[]; ids are dehydrated
 * to handle ints, then rehydrated on read via {@code idTable}.
 *
 * <p><strong>Thread-safety</strong> (FR-012): safe for concurrent reads
 * after {@link Builder#build()} returns. All fields are {@code final};
 * the canonical-id {@code HashMap} is read-only post-build; primitive
 * arrays and immutable element arrays (Map/List) are not mutated.
 *
 * <p><strong>Lazy materialization</strong> (FR-011): {@code Artifact} and
 * {@code Link} records are reconstructed on demand from the parallel-array
 * slots. Successive calls to {@link #linksFrom(String)} return iterables
 * whose elements are {@link Object#equals(Object) equals} but not necessarily
 * {@code ==}.
 */
final class InMemoryGraphSnapshot implements GraphSnapshot {

    private final String schemaVersion;
    private final String artifactGenerationId;
    private final String graphGenerationId;

    // ID canonical table (FR-002 / FR-007 / R3): O(1) artifact(id) / exists(id).
    final String[] idTable;             // handle -> canonical String
    final Map<String, Integer> idToHandle; // String -> handle (read-only post-build)

    // CSR adjacency (FR-010 / R4): forward and reverse.
    // forwardNeighbors[i] = EDGE ORDINAL of an edge whose source is the
    // handle whose CSR slice contains position i. Target handle is then
    // linkTargetHandles[forwardNeighbors[i]]. Edge-ordinal encoding (vs
    // direct target-handle storage) lets linksFrom/To run in O(degree) by
    // walking the CSR slice and materializing each ordinal directly.
    final int[] forwardOffsets;         // length artifactCount + 1
    final int[] forwardNeighbors;       // length linkCount; edge ordinals, source-grouped
    final int[] reverseOffsets;
    final int[] reverseNeighbors;       // edge ordinals, target-grouped

    // Artifact attribute parallel arrays (indexed by handle).
    final String[] artifactKinds;
    final String[] artifactModules;
    final String[] artifactNames;
    final String[] artifactQualifiedNames;
    final String[] artifactSummaries;
    final String[] artifactSourceLocations;
    @SuppressWarnings("rawtypes")
    final Map[] artifactFields;
    final String[] artifactProducers;
    final String[] artifactGenerationIds;
    @SuppressWarnings("rawtypes")
    final List[] artifactEvidence;
    // searchableText omitted per 054 FR-004; materializer returns "".

    // Link attribute parallel arrays (indexed by edge ordinal).
    final String[] linkIds;
    final int[] linkSourceHandles;
    final int[] linkTargetHandles;
    final String[] linkTypes;
    final Confidence[] linkConfidences;
    final String[] linkReasons;
    @SuppressWarnings("rawtypes")
    final Map[] linkFields;
    final String[] linkProducers;
    final String[] linkGenerationIds;
    @SuppressWarnings("rawtypes")
    final List[] linkEvidence;

    // One-based handles leave zero as the end marker, including for the first artifact.
    private final Map<String, Integer> firstAtSource = new HashMap<>();
    private final int[] nextAtSource;

    // Feature 268 (FR-011): the immutable dropped-link capture (links pruned in Pass 2 for an absent
    // source/target). Always non-null (empty when no drops); hasDroppedLinkCapture() is always true for
    // this backend so "captured-empty" is distinguishable from "no capture" (a non-capturing backend).
    private final List<Link> droppedLinks;

    private InMemoryGraphSnapshot(Builder b) {
        this.schemaVersion = GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1;
        this.artifactGenerationId = Objects.requireNonNull(b.artifactGenerationId, "artifactGenerationId");
        this.graphGenerationId = Objects.requireNonNull(b.graphGenerationId, "graphGenerationId");

        // ===== Pass 1: assign artifact handles + allocate artifact-attribute arrays =====
        int artifactCount = b.artifacts.size();
        this.idTable = new String[artifactCount];
        this.idToHandle = new HashMap<>(Math.max(16, (int) (artifactCount / 0.7) + 1));
        this.artifactKinds = new String[artifactCount];
        this.artifactModules = new String[artifactCount];
        this.artifactNames = new String[artifactCount];
        this.artifactQualifiedNames = new String[artifactCount];
        this.artifactSummaries = new String[artifactCount];
        this.artifactSourceLocations = new String[artifactCount];
        this.artifactFields = new Map[artifactCount];
        this.artifactProducers = new String[artifactCount];
        this.artifactGenerationIds = new String[artifactCount];
        this.artifactEvidence = new List[artifactCount];

        for (int h = 0; h < artifactCount; h++) {
            Artifact a = b.artifacts.get(h);
            String id = a.id();
            if (idToHandle.putIfAbsent(id, h) != null) {
                throw new IllegalStateException("duplicate artifact id at handle " + h + ": " + id);
            }
            idTable[h] = id;
            artifactKinds[h] = a.kind();
            artifactModules[h] = a.module();
            artifactNames[h] = a.name();
            artifactQualifiedNames[h] = a.qualifiedName();
            artifactSummaries[h] = a.summary();
            artifactSourceLocations[h] = a.sourceLocation();
            artifactFields[h] = a.fields();
            artifactProducers[h] = a.producer();
            artifactGenerationIds[h] = a.generationId();
            artifactEvidence[h] = a.evidence();
        }

        nextAtSource = new int[artifactCount];
        for (int h = artifactCount - 1; h >= 0; h--) {
            String location = artifactSourceLocations[h];
            if (location == null || location.isBlank()) continue;
            Integer next = firstAtSource.put(location, h + 1);
            if (next != null) nextAtSource[h] = next;
        }

        // ===== Pass 2: finalize dedup'd link list + allocate link-attribute arrays =====
        //
        // Dangling-link policy (preserves 054's permissive behavior; per
        // post-impl critique C1): links whose sourceId or targetId is not
        // among the registered artifacts are silently DROPPED with a
        // graph_snapshot.dangling_link_dropped diagnostic. This matches
        // 054's GraphSnapshotStore.build() which built adjacency entries
        // for any id but rendered such entries unreachable via
        // snapshot.artifacts(). 055 collapses the same end state into "the
        // link is not stored at all" so the CSR invariants hold.
        //
        // Common driver: cross-kind plugin links (e.g., MyBatis emits
        // mybatis.statement → db.table:X without an SqlSchemaPlugin
        // producing the db.table artifact). Required for rolling-upgrade
        // safety (SC-003) and for partial-plugin indexing runs.
        List<Link> candidateLinks = new ArrayList<>(b.linkDedup.values());
        List<Link> deduped = new ArrayList<>(candidateLinks.size());
        // Feature 268 (FR-011): capture each dropped link (full Link object) for the link.dangling detector,
        // WITHOUT adding it to the resolved graph — artifact/link counts and CSR adjacency are unchanged.
        List<Link> dropped = new ArrayList<>();
        for (Link l : candidateLinks) {
            if (!idToHandle.containsKey(l.sourceId())) {
                System.err.println("graph_snapshot.dangling_link_dropped: source id="
                        + l.sourceId() + " not registered (link " + l.id() + " dropped)");
                dropped.add(l);
                continue;
            }
            if (!idToHandle.containsKey(l.targetId())) {
                System.err.println("graph_snapshot.dangling_link_dropped: target id="
                        + l.targetId() + " not registered (link " + l.id() + " dropped)");
                dropped.add(l);
                continue;
            }
            deduped.add(l);
        }
        this.droppedLinks = List.copyOf(dropped);
        int linkCount = deduped.size();
        this.linkIds = new String[linkCount];
        this.linkSourceHandles = new int[linkCount];
        this.linkTargetHandles = new int[linkCount];
        this.linkTypes = new String[linkCount];
        this.linkConfidences = new Confidence[linkCount];
        this.linkReasons = new String[linkCount];
        this.linkFields = new Map[linkCount];
        this.linkProducers = new String[linkCount];
        this.linkGenerationIds = new String[linkCount];
        this.linkEvidence = new List[linkCount];

        for (int ord = 0; ord < linkCount; ord++) {
            Link l = deduped.get(ord);
            int srcHandle = idToHandle.get(l.sourceId());
            int tgtHandle = idToHandle.get(l.targetId());
            linkIds[ord] = l.id();
            linkSourceHandles[ord] = srcHandle;
            linkTargetHandles[ord] = tgtHandle;
            linkTypes[ord] = l.type();
            linkConfidences[ord] = l.confidence();
            linkReasons[ord] = l.reason();
            linkFields[ord] = l.fields();
            linkProducers[ord] = l.producer();
            linkGenerationIds[ord] = l.generationId();
            linkEvidence[ord] = l.evidence();
        }

        // ===== Pass 3: build forward CSR (stores edge ordinals) =====
        int[] outDegrees = new int[artifactCount];
        for (int ord = 0; ord < linkCount; ord++) {
            outDegrees[linkSourceHandles[ord]]++;
        }
        this.forwardOffsets = prefixSumOffsets(outDegrees);
        this.forwardNeighbors = new int[linkCount];
        int[] cursorOut = new int[artifactCount];
        for (int ord = 0; ord < linkCount; ord++) {
            int srcHandle = linkSourceHandles[ord];
            int slot = forwardOffsets[srcHandle] + cursorOut[srcHandle]++;
            forwardNeighbors[slot] = ord;
        }

        // ===== Pass 4: build reverse CSR (symmetric; stores edge ordinals) =====
        int[] inDegrees = new int[artifactCount];
        for (int ord = 0; ord < linkCount; ord++) {
            inDegrees[linkTargetHandles[ord]]++;
        }
        this.reverseOffsets = prefixSumOffsets(inDegrees);
        this.reverseNeighbors = new int[linkCount];
        int[] cursorIn = new int[artifactCount];
        for (int ord = 0; ord < linkCount; ord++) {
            int tgtHandle = linkTargetHandles[ord];
            int slot = reverseOffsets[tgtHandle] + cursorIn[tgtHandle]++;
            reverseNeighbors[slot] = ord;
        }
    }

    private static int[] prefixSumOffsets(int[] degrees) {
        int[] offsets = new int[degrees.length + 1];
        for (int i = 0; i < degrees.length; i++) {
            offsets[i + 1] = offsets[i] + degrees[i];
        }
        return offsets;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public String schemaVersion() {
        return schemaVersion;
    }

    @Override
    public String artifactGenerationId() {
        return artifactGenerationId;
    }

    @Override
    public String graphGenerationId() {
        return graphGenerationId;
    }

    @Override
    public long artifactCount() {
        return idTable.length;
    }

    @Override
    public long linkCount() {
        return linkIds.length;
    }

    @Override
    public boolean holdsLinkField(String key) {
        // Feature 493 (research R12): a scan of the stored (non-dangling) link-fields column with an early exit, no
        // allocation and no disk read. No extra field: every declared field of this class is a census column.
        if (key == null || key.isBlank()) {
            return false;
        }
        for (Map<?, ?> fields : linkFields) {
            if (fields != null && fields.containsKey(key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Optional<Artifact> artifact(String id) {
        if (id == null || id.isEmpty()) {
            return Optional.empty();
        }
        Integer handle = idToHandle.get(id);
        if (handle == null) {
            return Optional.empty();
        }
        return Optional.of(materializeArtifact(handle));
    }

    @Override
    public boolean exists(String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        return idToHandle.containsKey(id);
    }

    @Override
    public Optional<Iterable<Artifact>> artifactsAtSource(String location) {
        int first = firstAtSource.getOrDefault(location, 0);
        return Optional.of(() -> new Iterator<Artifact>() {
            private int cursor = first;

            @Override
            public boolean hasNext() {
                return cursor != 0;
            }

            @Override
            public Artifact next() {
                if (!hasNext()) throw new NoSuchElementException();
                int handle = cursor - 1;
                cursor = nextAtSource[handle];
                return materializeArtifact(handle);
            }
        });
    }

    @Override
    public Iterable<Artifact> artifacts() {
        return () -> new Iterator<>() {
            private int handle = 0;

            @Override
            public boolean hasNext() {
                return handle < idTable.length;
            }

            @Override
            public Artifact next() {
                if (handle >= idTable.length) {
                    throw new NoSuchElementException();
                }
                return materializeArtifact(handle++);
            }
        };
    }

    @Override
    public Iterable<String> neighborsOut(String id) {
        return neighborsSlice(id, forwardOffsets, forwardNeighbors, linkTargetHandles);
    }

    @Override
    public Iterable<String> neighborsIn(String id) {
        return neighborsSlice(id, reverseOffsets, reverseNeighbors, linkSourceHandles);
    }

    private Iterable<String> neighborsSlice(String id, int[] offsets, int[] csrOrdinals, int[] neighborHandles) {
        if (id == null || id.isEmpty()) {
            return Collections.emptyList();
        }
        Integer handle = idToHandle.get(id);
        if (handle == null) {
            return Collections.emptyList();
        }
        int start = offsets[handle];
        int end = offsets[handle + 1];
        if (start == end) {
            return Collections.emptyList();
        }
        return () -> new Iterator<>() {
            private int cursor = start;

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public String next() {
                if (cursor >= end) {
                    throw new NoSuchElementException();
                }
                int ord = csrOrdinals[cursor++];
                return idTable[neighborHandles[ord]];
            }
        };
    }

    @Override
    public Iterable<Link> linksFrom(String id) {
        return linksSlice(id, forwardOffsets, forwardNeighbors);
    }

    @Override
    public Iterable<Link> linksTo(String id) {
        return linksSlice(id, reverseOffsets, reverseNeighbors);
    }

    /**
     * Per-source/per-target lazy link iteration. Walks the CSR slice for
     * the requested {@code id} (forward or reverse), materializing one
     * {@link Link} record per slot. Time complexity is O(degree); space
     * complexity is O(1) for the iterator + O(record size) per materialized
     * Link. Critical for Phase B traversal loops (T018/T019) which call
     * {@code linksFrom(id)} per BFS step.
     */
    private Iterable<Link> linksSlice(String id, int[] offsets, int[] csrOrdinals) {
        if (id == null || id.isEmpty()) {
            return Collections.emptyList();
        }
        Integer handle = idToHandle.get(id);
        if (handle == null) {
            return Collections.emptyList();
        }
        int start = offsets[handle];
        int end = offsets[handle + 1];
        if (start == end) {
            return Collections.emptyList();
        }
        return () -> new Iterator<>() {
            private int cursor = start;

            @Override
            public boolean hasNext() {
                return cursor < end;
            }

            @Override
            public Link next() {
                if (cursor >= end) {
                    throw new NoSuchElementException();
                }
                return materializeLink(csrOrdinals[cursor++]);
            }
        };
    }

    @Override
    public boolean hasDroppedLinkCapture() {
        return true; // Feature 268: this backend always captures the Pass-2 dropped set.
    }

    @Override
    public List<Link> droppedLinks() {
        return droppedLinks; // already an immutable copy.
    }

    @Override
    public Iterable<Link> linksUnboundedScan() {
        return () -> new Iterator<>() {
            private int ord = 0;

            @Override
            public boolean hasNext() {
                return ord < linkIds.length;
            }

            @Override
            public Link next() {
                if (ord >= linkIds.length) {
                    throw new NoSuchElementException();
                }
                return materializeLink(ord++);
            }
        };
    }

    @SuppressWarnings("unchecked")
    Artifact materializeArtifact(int handle) {
        return new Artifact(
                idTable[handle],
                artifactKinds[handle],
                artifactModules[handle],
                artifactNames[handle],
                artifactQualifiedNames[handle],
                artifactSummaries[handle],
                "", // searchableText dropped per 054 FR-004
                artifactSourceLocations[handle],
                (Map<String, Object>) artifactFields[handle],
                artifactProducers[handle],
                artifactGenerationIds[handle],
                (List<Evidence>) artifactEvidence[handle]);
    }

    @SuppressWarnings("unchecked")
    Link materializeLink(int ord) {
        return new Link(
                linkIds[ord],
                idTable[linkSourceHandles[ord]],
                idTable[linkTargetHandles[ord]],
                linkTypes[ord],
                linkConfidences[ord],
                linkReasons[ord],
                (Map<String, Object>) linkFields[ord],
                linkProducers[ord],
                linkGenerationIds[ord],
                (List<Evidence>) linkEvidence[ord]);
    }

    /**
     * Single construction surface for {@link InMemoryGraphSnapshot}.
     *
     * <p>Per Feature 055 design §6 / FR-009: this Builder is the ONLY way
     * to construct an {@code InMemoryGraphSnapshot}. The constructor is
     * private; calling {@link #build()} is the only path that allocates and
     * populates the parallel arrays.
     *
     * <p><strong>Dedup key format</strong> (per pre-impl critique Q3,
     * data-model.md §Builder): {@link #addLink(Link)} uses the key
     * {@code sourceId + "|" + type + "|" + targetId} &mdash; verbatim from
     * 054's {@code GraphSnapshotStore.build()} line 42. Required for the
     * byte-identical save output claim (FR-013, SC-004).
     *
     * <p><strong>Thread-safety</strong>: this Builder is single-threaded.
     * Calling {@link #addArtifact}, {@link #addLink}, or {@link #build}
     * from multiple threads is undefined behavior. The constructed
     * {@code InMemoryGraphSnapshot} is safe for concurrent reads.
     */
    public static final class Builder {
        private String artifactGenerationId;
        private String graphGenerationId;
        private final List<Artifact> artifacts = new ArrayList<>();
        private final Map<String, Link> linkDedup = new LinkedHashMap<>();

        private Builder() {
        }

        public Builder artifactGenerationId(String id) {
            this.artifactGenerationId = id;
            return this;
        }

        public Builder graphGenerationId(String id) {
            this.graphGenerationId = id;
            return this;
        }

        public Builder addArtifact(Artifact artifact) {
            Objects.requireNonNull(artifact, "artifact");
            artifacts.add(artifact);
            return this;
        }

        public Builder addLink(Link link) {
            Objects.requireNonNull(link, "link");
            String key = link.sourceId() + "|" + link.type() + "|" + link.targetId();
            linkDedup.merge(key, link, (left, right) -> Link.merge(List.of(left, right)));
            return this;
        }

        public Builder addArtifacts(Collection<Artifact> values) {
            for (Artifact a : values) {
                addArtifact(a);
            }
            return this;
        }

        public Builder addLinks(Collection<Link> values) {
            for (Link l : values) {
                addLink(l);
            }
            return this;
        }

        /**
         * Allocate parallel arrays + CSR adjacency and freeze the snapshot.
         * Single-shot: this Builder MUST NOT be reused after {@code build()}.
         *
         * @return the constructed snapshot; safe for concurrent reads.
         */
        public InMemoryGraphSnapshot build() {
            return new InMemoryGraphSnapshot(this);
        }
    }
}
