package io.effective.retrieval.core.runtime.cluster;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshotService;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.cluster.ClusterIdentity;
import io.effective.retrieval.core.api.model.cluster.ClusterLineageEdge;
import io.effective.retrieval.core.api.model.cluster.ClusterListItem;
import io.effective.retrieval.core.api.model.cluster.ClusterMemberItem;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.cluster.ClusterSummary;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Composes the bounded {@code ClusterPacket} envelope for the 059 clustering-
 * retrieval tools on demand from 056's already-loaded cluster snapshot. Owns
 * cluster/membership/lineage composition, summary projection, limits and
 * truncation, deterministic follow-up handles, request-scoped diagnostics,
 * cursor encoding, serialized-size trimming, and {@code responseConfidence}.
 *
 * <p>This service is STATELESS — each call takes a fresh
 * {@link ClusterSnapshotService} (loaded per call by the caller, mirroring
 * 058's per-call {@code GraphSnapshotStore.load(...)} pattern). The
 * {@code clusterService} parameter is nullable; a null service indicates
 * clustering is disabled or the snapshot is absent, and the service returns a
 * {@code clustering.not_indexed} envelope.
 *
 * <p>The request path MUST NOT iterate {@code memberships().values()} or
 * {@code clusters()} outside the bounded paths defined per tool method
 * (audited by {@code FakeClusterSnapshotService} throwing on disallowed
 * iteration).
 */
public final class ClusterRetrievalService {

    // Feature 203 — the clustering.* vocabulary is consolidated into the core-api registry
    // ClusteringDiagnosticCodes (mirrors feature-200 TestCoverageDiagnosticCodes). These aliases
    // preserve the existing in-file references while the canonical strings live in one place.
    static final String DIAG_NOT_INDEXED = ClusteringDiagnosticCodes.NOT_INDEXED;
    static final String DIAG_NO_CLUSTERS = ClusteringDiagnosticCodes.NO_CLUSTERS;
    static final String DIAG_ARTIFACT_NOT_FOUND = ClusteringDiagnosticCodes.ARTIFACT_NOT_FOUND;
    static final String DIAG_ARTIFACT_NOT_CLUSTERED = ClusteringDiagnosticCodes.ARTIFACT_NOT_CLUSTERED;
    static final String DIAG_CLUSTER_NOT_FOUND = ClusteringDiagnosticCodes.CLUSTER_NOT_FOUND;
    static final String DIAG_TRUNCATED = ClusteringDiagnosticCodes.TRUNCATED;
    static final String DIAG_STALE_CURSOR = ClusteringDiagnosticCodes.STALE_CURSOR;
    static final String DIAG_INVALID_CURSOR = ClusteringDiagnosticCodes.INVALID_CURSOR;
    static final String DIAG_RECORD_NOTE = ClusteringDiagnosticCodes.RECORD_NOTE;
    static final String DIAG_DUPLICATE_MEMBERSHIP = ClusteringDiagnosticCodes.DUPLICATE_MEMBERSHIP;

    static final String FOLLOWUP_CONTINUE_MEMBERS = "CONTINUE_MEMBERS";
    static final String FOLLOWUP_EXPAND_LINEAGE = "EXPAND_LINEAGE";
    static final String FOLLOWUP_LIST_CLUSTERS_NEXT = "LIST_CLUSTERS_NEXT";

    static final String ALGORITHM = "wcc";
    static final String PRODUCER = "core-runtime";
    static final int SUMMARY_LIST_CAP = 10;
    static final int SUMMARY_DOMINANT_KINDS_TOP_N = 5;

    private final ObjectMapper json = new ObjectMapper();

    // ===== cluster_for_artifact =====

    public ClusterPacket clusterForArtifact(ClusterSnapshotService clusterService,
                                            String snapshotGeneration,
                                            Function<String, Optional<Artifact>> artifactLookup,
                                            ClusterForArtifactRequest request,
                                            List<Diagnostic> freshness) {
        if (clusterService == null) {
            return unavailableOrAbsentEnvelope(freshness, List.of(request.artifactId()));
        }
        String generation = snapshotGeneration;
        List<Diagnostic> diagnostics = new ArrayList<>(freshness == null ? List.of() : freshness);

        Optional<ClusterMembership> membership = clusterService.membershipFor(request.artifactId());
        if (membership.isEmpty()) {
            boolean inIndex = artifactLookup.apply(request.artifactId()).isPresent();
            String code = inIndex ? DIAG_ARTIFACT_NOT_CLUSTERED : DIAG_ARTIFACT_NOT_FOUND;
            String message = inIndex
                    ? "Artifact is not a member of any cluster: " + request.artifactId()
                    : "Artifact id not found: " + request.artifactId();
            diagnostics.add(diagnostic(code, DiagnosticSeverity.WARN, message, generation,
                    List.of(request.artifactId())));
            return new ClusterPacket(generation, null, null, List.of(), List.of(), List.of(), null, null,
                    List.of(), diagnostics, List.of(), List.of(), Confidence.INFERRED);
        }

        Optional<ClusterRecord> resolved = clusterService.findById(membership.get().primaryClusterId());
        if (resolved.isEmpty()) {
            diagnostics.add(diagnostic(DIAG_DUPLICATE_MEMBERSHIP, DiagnosticSeverity.WARN,
                    "Membership references a cluster id that is not present in this snapshot.",
                    generation, List.of(membership.get().primaryClusterId())));
            return new ClusterPacket(generation, null, null, List.of(), List.of(), List.of(), null, null,
                    List.of(), diagnostics, List.of(), List.of(), Confidence.INFERRED);
        }
        ClusterRecord record = resolved.get();
        ClusterIdentity identity = identityOf(record, generation);
        ClusterSummary summary = summaryOf(record);
        appendRecordNotes(diagnostics, record, generation);

        ClusterPacket candidate = new ClusterPacket(generation, identity, summary, List.of(), List.of(),
                List.of(), null, null, List.of(), diagnostics, List.of(), List.of(), Confidence.EXACT);
        return enforceResponseSize(candidate, request.maxResponseSize(), generation,
                List.of(request.artifactId()));
    }

    // ===== describe_cluster =====

    public ClusterPacket describeCluster(ClusterSnapshotService clusterService,
                                         String snapshotGeneration,
                                         Function<String, Optional<Artifact>> artifactLookup,
                                         DescribeClusterRequest request,
                                         List<Diagnostic> freshness) {
        if (clusterService == null) {
            return unavailableOrAbsentEnvelope(freshness, List.of(request.clusterId()));
        }
        String generation = snapshotGeneration;
        List<Diagnostic> diagnostics = new ArrayList<>(freshness == null ? List.of() : freshness);

        Optional<ClusterRecord> resolved = clusterService.findById(request.clusterId());
        if (resolved.isEmpty()) {
            diagnostics.add(diagnostic(DIAG_CLUSTER_NOT_FOUND, DiagnosticSeverity.WARN,
                    "Cluster id not found: " + request.clusterId(), generation,
                    List.of(request.clusterId())));
            return new ClusterPacket(generation, null, null, List.of(), List.of(), List.of(), null, null,
                    List.of(), diagnostics, List.of(), List.of(), Confidence.INFERRED);
        }
        ClusterRecord record = resolved.get();
        ClusterIdentity identity = identityOf(record, generation);
        ClusterSummary summary = summaryOf(record);
        appendRecordNotes(diagnostics, record, generation);

        List<StructureTruncation> truncations = new ArrayList<>();
        List<StructureFollowup> followups = new ArrayList<>();

        // members (ordered ASC by artifact id; bounded; with Artifact resolution)
        List<String> memberIds = new ArrayList<>(record.memberArtifactIds());
        memberIds.sort(Comparator.naturalOrder());
        int memberTotal = memberIds.size();
        int from = Math.min(request.membersOffset(), memberTotal);
        int to = Math.min(from + request.maxMembers(), memberTotal);
        List<String> kept = memberIds.subList(from, to);
        List<ClusterMemberItem> members = new ArrayList<>(kept.size());
        List<Evidence> evidence = new ArrayList<>();
        for (String memberId : kept) {
            Optional<Artifact> art = artifactLookup.apply(memberId);
            if (art.isPresent()) {
                Artifact a = art.get();
                members.add(new ClusterMemberItem(memberId, a.kind(), a.name(), a.sourceLocation(),
                        primaryConfidence(a), null));
                evidence.addAll(a.evidence());
            } else {
                members.add(new ClusterMemberItem(memberId, null, null, null, null, null));
            }
        }
        if (to < memberTotal) {
            StructureFollowup fu = new StructureFollowup(FOLLOWUP_CONTINUE_MEMBERS, orderedMap(
                    "clusterId", record.id(), "offset", to, "maxMembers", memberTotal));
            truncations.add(new StructureTruncation("members", request.maxMembers(), kept.size(),
                    memberTotal - to, fu));
            followups.add(fu);
        }

        // lineage (sorted ASC by neighbor id; bounded; resolved via findById)
        List<String> neighborIds = new ArrayList<>(record.neighborClusterIds());
        neighborIds.sort(Comparator.naturalOrder());
        int lineageTotal = neighborIds.size();
        int lfrom = Math.min(request.lineageOffset(), lineageTotal);
        int lto = Math.min(lfrom + request.maxLineageNeighbors(), lineageTotal);
        List<String> keptNeighbors = neighborIds.subList(lfrom, lto);
        List<ClusterLineageEdge> lineage = new ArrayList<>(keptNeighbors.size());
        for (String nid : keptNeighbors) {
            ClusterIdentity neighborSummary = clusterService.findById(nid)
                    .map(rec -> identityOf(rec, generation))
                    .orElse(null);
            lineage.add(new ClusterLineageEdge(nid, neighborSummary));
        }
        if (lto < lineageTotal) {
            StructureFollowup fu = new StructureFollowup(FOLLOWUP_EXPAND_LINEAGE, orderedMap(
                    "clusterId", record.id(), "offset", lto, "maxLineageNeighbors", lineageTotal));
            truncations.add(new StructureTruncation("lineage", request.maxLineageNeighbors(),
                    keptNeighbors.size(), lineageTotal - lto, fu));
            followups.add(fu);
        }

        boolean truncated = !truncations.isEmpty();
        if (truncated) {
            diagnostics.add(truncatedDiagnostic(generation, List.of(record.id()), truncations));
        }
        Confidence confidence = truncated ? Confidence.INFERRED : Confidence.EXACT;

        ClusterPacket candidate = new ClusterPacket(generation, identity, summary, members, lineage,
                List.of(), null, null, evidence, diagnostics, truncations, followups, confidence);
        return enforceResponseSize(candidate, request.maxResponseSize(), generation,
                List.of(record.id()));
    }

    // ===== list_clusters =====

    public ClusterPacket listClusters(ClusterSnapshotService clusterService,
                                      String snapshotGeneration,
                                      ListClustersRequest request,
                                      List<Diagnostic> freshness) {
        if (clusterService == null) {
            return unavailableOrAbsentEnvelope(freshness, List.of());
        }
        String generation = snapshotGeneration;
        List<Diagnostic> diagnostics = new ArrayList<>(freshness == null ? List.of() : freshness);

        CursorDecode decoded = decodeCursor(request.cursor(), generation);
        if (decoded.diagnostic != null) {
            diagnostics.add(decoded.diagnostic);
        }

        List<ClusterRecord> sorted = new ArrayList<>(clusterService.all());
        sorted.sort(Comparator.<ClusterRecord>comparingInt(r -> r.memberArtifactIds().size())
                .reversed().thenComparing(ClusterRecord::id));
        int total = sorted.size();
        // Feature 203 (D4) — honest-zero: a snapshot IS present (clusterService non-null) but holds
        // zero clusters. This is a distinct, reachable state (the enabled pipeline always persists a
        // snapshot), so it MUST NOT be conflated with clustering.not_indexed. List mode only.
        if (total == 0) {
            diagnostics.add(diagnostic(DIAG_NO_CLUSTERS, DiagnosticSeverity.INFO,
                    "Clustering is enabled but the snapshot holds zero clusters.", generation, List.of()));
        }
        int from = Math.min(decoded.offset, total);
        int to = Math.min(from + request.maxResults(), total);
        List<ClusterListItem> page = new ArrayList<>(to - from);
        for (ClusterRecord rec : sorted.subList(from, to)) {
            page.add(new ClusterListItem(rec.id(), ALGORITHM, rec.memberArtifactIds().size(),
                    dominantKind(rec), rec.primaryName()));
        }

        List<StructureTruncation> truncations = new ArrayList<>();
        List<StructureFollowup> followups = new ArrayList<>();
        String nextCursor = null;
        if (to < total) {
            nextCursor = encodeCursor(generation, to);
            StructureFollowup fu = new StructureFollowup(FOLLOWUP_LIST_CLUSTERS_NEXT,
                    orderedMap("cursor", nextCursor));
            followups.add(fu);
            truncations.add(new StructureTruncation("clusters", request.maxResults(), page.size(),
                    total - to, fu));
        }

        boolean truncated = !truncations.isEmpty();
        if (truncated) {
            diagnostics.add(truncatedDiagnostic(generation, List.of(), truncations));
        }
        // FR-008: cursor diagnostic (stale or invalid) also flips confidence to INFERRED.
        boolean cursorDegraded = decoded.diagnostic != null;
        Confidence confidence = (truncated || cursorDegraded) ? Confidence.INFERRED : Confidence.EXACT;

        ClusterPacket candidate = new ClusterPacket(generation, null, null, List.of(), List.of(), page,
                total, nextCursor, List.of(), diagnostics, truncations, followups, confidence);
        return enforceResponseSize(candidate, request.maxResponseSize(), generation, List.of());
    }

    // ===== helpers =====

    private static ClusterIdentity identityOf(ClusterRecord record, String generation) {
        return new ClusterIdentity(record.id(), ALGORITHM, record.memberArtifactIds().size(),
                dominantKind(record), record.primaryName(), generation);
    }

    private static String dominantKind(ClusterRecord record) {
        return record.artifactKindCounts().entrySet().stream()
                .max(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue)
                        .thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
                .map(Map.Entry::getKey)
                .orElse(null);
    }

    private static ClusterSummary summaryOf(ClusterRecord record) {
        List<KindCount> dominantKinds = record.artifactKindCounts().entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(SUMMARY_DOMINANT_KINDS_TOP_N)
                .map(e -> new KindCount(e.getKey(), e.getValue()))
                .toList();
        return new ClusterSummary(record.memberArtifactIds().size(), ALGORITHM, record.primaryName(),
                dominantKinds,
                cap(record.topTerms(), SUMMARY_LIST_CAP),
                cap(record.tableNames(), SUMMARY_LIST_CAP),
                cap(record.urlPatterns(), SUMMARY_LIST_CAP),
                cap(record.riskTags(), SUMMARY_LIST_CAP),
                cap(record.entrypointArtifactIds(), SUMMARY_LIST_CAP),
                cap(record.bridgeArtifactIds(), SUMMARY_LIST_CAP));
    }

    private static <T> List<T> cap(List<T> list, int cap) {
        return list.size() <= cap ? list : list.subList(0, cap);
    }

    private static Confidence primaryConfidence(Artifact a) {
        return a.evidence().isEmpty() ? null : a.evidence().get(0).confidence();
    }

    private static void appendRecordNotes(List<Diagnostic> diagnostics, ClusterRecord record, String generation) {
        for (String note : record.diagnostics()) {
            diagnostics.add(new Diagnostic(DIAG_RECORD_NOTE, DiagnosticSeverity.INFO, note,
                    List.of(record.id()), null, List.of(),
                    "Inspect 056's post-processing diagnostics for this cluster.",
                    generation, PRODUCER));
        }
    }

    private ClusterPacket unavailableOrAbsentEnvelope(List<Diagnostic> freshness, List<String> affected) {
        List<Diagnostic> diagnostics = new ArrayList<>(freshness == null ? List.of() : freshness);
        Diagnostic unavailable = diagnostics.stream()
                .filter(diagnostic -> ClusteringDiagnosticCodes.LOAD_ERROR.equals(diagnostic.code()))
                .findFirst().orElse(null);
        String generation = unavailable == null ? "not-indexed" : unavailable.generationId();
        if (unavailable == null) {
            diagnostics.add(diagnostic(DIAG_NOT_INDEXED, DiagnosticSeverity.WARN,
                    "Clustering is not enabled or the snapshot is missing.", generation, affected));
        }
        return new ClusterPacket(generation, null, null, List.of(), List.of(), List.of(), null, null,
                List.of(), diagnostics, List.of(), List.of(), Confidence.INFERRED);
    }

    private Diagnostic truncatedDiagnostic(String generation, List<String> affected,
                                           List<StructureTruncation> truncations) {
        return new Diagnostic(DIAG_TRUNCATED, DiagnosticSeverity.INFO,
                "Response was truncated; use the returned follow-up handles.", affected, null, List.of(),
                "Re-issue with the returned follow-up handle params.", generation, PRODUCER,
                Map.of("scopes", truncations.stream().map(StructureTruncation::scope).toList()));
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message,
                                         String generation, List<String> affected) {
        return new Diagnostic(code, severity, message, affected, null, List.of(),
                recommendedAction(code), generation, PRODUCER);
    }

    private static String recommendedAction(String code) {
        return switch (code) {
            case DIAG_NOT_INDEXED -> ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION;
            case DIAG_NO_CLUSTERS -> "Clustering is enabled but produced no clusters for this corpus; "
                    + "verify the project has clusterable artifacts and links.";
            case DIAG_ARTIFACT_NOT_FOUND -> "Verify the artifact id, or reindex the project.";
            case DIAG_ARTIFACT_NOT_CLUSTERED -> "Inspect the artifact directly with describe_artifact_structure.";
            case DIAG_CLUSTER_NOT_FOUND -> "List clusters with list_clusters to discover valid ids.";
            case DIAG_STALE_CURSOR -> "Discard the cursor and start a new pagination.";
            case DIAG_INVALID_CURSOR -> "Discard the cursor and start a new pagination.";
            case DIAG_DUPLICATE_MEMBERSHIP -> "Snapshot invariant violated; reindex.";
            default -> "Inspect the response and surrounding context.";
        };
    }

    private static Map<String, Object> orderedMap(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private static String encodeCursor(String generation, int offset) {
        return Base64.getEncoder().encodeToString((generation + "|" + offset).getBytes(StandardCharsets.UTF_8));
    }

    private record CursorDecode(int offset, Diagnostic diagnostic) {
    }

    private CursorDecode decodeCursor(String cursor, String generation) {
        if (cursor == null || cursor.isBlank()) {
            return new CursorDecode(0, null);
        }
        try {
            String raw = new String(Base64.getDecoder().decode(cursor), StandardCharsets.UTF_8);
            int sep = raw.indexOf('|');
            if (sep <= 0 || sep == raw.length() - 1) {
                return new CursorDecode(0, diagnostic(DIAG_INVALID_CURSOR, DiagnosticSeverity.WARN,
                        "Cursor is malformed; resetting to first page.", generation, List.of()));
            }
            String cursorGen = raw.substring(0, sep);
            int offset = Integer.parseInt(raw.substring(sep + 1));
            if (!cursorGen.equals(generation)) {
                return new CursorDecode(0, diagnostic(DIAG_STALE_CURSOR, DiagnosticSeverity.WARN,
                        "Cursor was issued against a different snapshot generation.", generation, List.of()));
            }
            if (offset < 0) {
                return new CursorDecode(0, diagnostic(DIAG_INVALID_CURSOR, DiagnosticSeverity.WARN,
                        "Cursor offset is negative; resetting to first page.", generation, List.of()));
            }
            return new CursorDecode(offset, null);
        } catch (IllegalArgumentException ex) {
            return new CursorDecode(0, diagnostic(DIAG_INVALID_CURSOR, DiagnosticSeverity.WARN,
                    "Cursor is malformed; resetting to first page.", generation, List.of()));
        }
    }

    // ===== response-size trim (research R5; mirrors 058) =====

    private ClusterPacket enforceResponseSize(ClusterPacket candidate, int maxResponseSize,
                                              String generation, List<String> affected) {
        if (serializedSize(candidate) <= maxResponseSize) {
            return candidate;
        }
        List<ClusterListItem> clusters = new ArrayList<>(candidate.clusters());
        List<ClusterLineageEdge> lineage = new ArrayList<>(candidate.lineage());
        List<ClusterMemberItem> members = new ArrayList<>(candidate.members());
        List<Evidence> evidence = new ArrayList<>(candidate.evidence());
        int omitted = 0;
        // Trim in priority order: clusters list (list_clusters page), then lineage, then members,
        // then evidence. Identity / summary / diagnostics / truncation always retained.
        while (serializedSize(assembleSized(candidate, members, lineage, clusters, evidence)) > maxResponseSize) {
            boolean trimmed = false;
            if (!clusters.isEmpty()) {
                clusters.remove(clusters.size() - 1);
                trimmed = true;
            } else if (!lineage.isEmpty()) {
                lineage.remove(lineage.size() - 1);
                trimmed = true;
            } else if (!members.isEmpty()) {
                members.remove(members.size() - 1);
                if (!evidence.isEmpty()) {
                    evidence.remove(evidence.size() - 1);
                }
                trimmed = true;
            }
            omitted++;
            if (!trimmed) {
                break;
            }
        }
        // Add the response truncation entry + truncated diagnostic + flip confidence to INFERRED.
        List<StructureTruncation> truncations = new ArrayList<>(candidate.truncation());
        truncations.add(new StructureTruncation("response", maxResponseSize, 0, omitted, null));
        List<Diagnostic> diagnostics = new ArrayList<>(candidate.diagnostics());
        boolean alreadyHasTruncated = diagnostics.stream().anyMatch(d -> d.code().equals(DIAG_TRUNCATED));
        if (!alreadyHasTruncated) {
            diagnostics.add(truncatedDiagnostic(generation, affected, truncations));
        }
        return new ClusterPacket(candidate.generation(), candidate.cluster(), candidate.summary(),
                members, lineage, clusters, candidate.totalClusterCount(), candidate.nextCursor(),
                evidence, diagnostics, truncations, candidate.followupHandles(), Confidence.INFERRED);
    }

    private ClusterPacket assembleSized(ClusterPacket base, List<ClusterMemberItem> members,
                                        List<ClusterLineageEdge> lineage, List<ClusterListItem> clusters,
                                        List<Evidence> evidence) {
        return new ClusterPacket(base.generation(), base.cluster(), base.summary(), members, lineage,
                clusters, base.totalClusterCount(), base.nextCursor(), evidence, base.diagnostics(),
                base.truncation(), base.followupHandles(), base.responseConfidence());
    }

    private int serializedSize(ClusterPacket packet) {
        try {
            return json.writeValueAsBytes(packet).length;
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return 0;
        }
    }
}
