package io.effective.retrieval.core.runtime.architecture;

import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshotService;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.AnchorList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClusterAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClustersSummary;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.CountList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.DiagnosticCodeCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.Generation;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.RootList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.TestsSummary;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.Totals;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.UncertaintySummary;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 111 — the PURE architecture-overview aggregator. Computes a bounded {@link ArchitectureOverview}
 * from the active {@link GraphSnapshot} + {@link IndexingManifest} (+ a nullable {@link ClusterSnapshotService})
 * in ONE bounded linear pass over {@code artifacts()}, maintaining bounded histograms + fixed-cap anchor lists.
 *
 * <p><b>No I/O, no state.</b> Deterministic: identical (snapshot, manifest, cluster) inputs produce an
 * {@code equals} {@link ArchitectureOverview} regardless of artifact insertion order (all sections are sorted by
 * an explicit count/degree-desc, id/name-asc tie-break).
 *
 * <p><b>Bounded read path (FR-012):</b> degree is computed via the per-node {@link GraphSnapshot#linksFrom(String)}
 * / {@link GraphSnapshot#linksTo(String)} accessors only. {@link GraphSnapshot#linksUnboundedScan()} is NEVER
 * called (audited by {@code ArchitectureReadModelBoundedTest}'s throwing double).
 *
 * <p><b>Plugin-first (FR-001):</b> references ONLY registered namespaced kind/link/role STRINGS (the
 * {@link ArchitecturalRole} constants live in core-api). NO {@code io.effective.retrieval.plugin.*} import.
 */
public final class ArchitectureReadModel {

    // ===== Hard caps (constitution VI; data-model.md §Caps) =====
    public static final int MAX_KINDS = 40;
    public static final int MAX_LINK_TYPES = 40;
    public static final int MAX_ROLES = 16;
    public static final int MAX_ROOTS = 32;
    public static final int MAX_ANCHORS = 25;
    public static final int MAX_CLUSTERS = 16;
    public static final int MAX_DIAGNOSTICS = 25;
    // Feature 155 (FR-013): the module-spine caps (OpenMRS=13 modules/13 edges, effective-retrieval≥27 —
    // comfortably under 64).
    public static final int MAX_MODULES = 64;
    public static final int MAX_MODULE_EDGES = 64;
    // Feature 158 (FR-011): the "Scheduled Entrypoints" section cap.
    public static final int MAX_SCHEDULED = 25;

    /**
     * Hard serialized-response ceiling. Mirrors the established core-runtime precedent
     * {@code SourceSearchRequest.MAX_RESPONSE_SIZE_CEILING = 262144} (the read model is transport-agnostic;
     * this is a generic bounded-value ceiling, not an MCP {@code PluginToolDescriptor.maxResponseSize}
     * declaration — see {@code StatusDescriptorPlacementContractTest}).
     */
    public static final int RESPONSE_SIZE_CEILING = 262144;

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    // ===== Registered namespaced STRINGS (plugin-first; no plugin import) =====
    static final String KIND_DB_TABLE = "db.table";
    static final String KIND_SECURITY_RULE = "security.rule";
    static final String KIND_TEST_METHOD = "test.junit.method";
    static final String LINK_MAPS_TO = "maps_to";
    static final String LINK_CHANGESET_CREATES_TABLE = "changeset.creates_table";
    static final String LINK_TESTS = "tests";
    // Feature 155 (FR-013): the module kind + dependency link as registered STRINGS (no plugin import).
    static final String KIND_BUILD_MAVEN_MODULE = "build.maven.module";
    static final String LINK_DECLARES_DEPENDENCY = "declares_dependency";
    static final String FIELD_GROUP_ID = "groupId";
    static final String FIELD_ARTIFACT_ID = "artifactId";
    static final String FIELD_MODULE_PATH = "modulePath";
    static final String FIELD_PACKAGING = "packaging";
    static final String FIELD_PARENT_GA = "parentGa";
    static final String FIELD_REACTOR_ROOT = "reactorRoot";
    static final String FIELD_SCOPES = "scopes";
    // Feature 158 (FR-011): the scheduling kinds + generic field names the section reads as STRINGS
    // (no plugin import — the KIND_DB_TABLE discipline).
    static final String KIND_SCHEDULED_METHOD = "scheduling.scheduled_method";
    static final String KIND_QUARTZ_JOB = "scheduling.quartz_job";
    static final String FIELD_SCHEDULE_KIND = "scheduleKind";
    static final String FIELD_CRON_EXPRESSION = "cronExpression";
    static final String FIELD_FIXED_RATE = "fixedRate";
    static final String FIELD_FIXED_DELAY = "fixedDelay";
    static final String FIELD_TARGET_TYPE = "targetType";
    static final String FIELD_TARGET_METHOD = "targetMethod";
    static final String FIELD_JOB_CLASS = "jobClass";

    /**
     * Compose the bounded overview. Never throws on degenerate inputs (empty snapshot, absent plugins,
     * null cluster service); returns the {@code architecture.not_indexed} envelope for an empty/absent
     * snapshot.
     *
     * @param snapshot       the active graph snapshot; {@code null} or empty → not-indexed envelope
     * @param manifest       the active indexing manifest; nullable (kinds/roots/uncertainty degrade to empty)
     * @param clusterService nullable cluster snapshot service; {@code null} → clustering.not_indexed note
     */
    public ArchitectureOverview overview(GraphSnapshot snapshot, IndexingManifest manifest,
                                         ClusterSnapshotService clusterService) {
        return overview(snapshot, manifest, clusterService, List.of());
    }

    /** Cluster availability affects its own summary only, preserving every other derived section. */
    public ArchitectureOverview overview(GraphSnapshot snapshot, IndexingManifest manifest,
            ClusterSnapshotService clusterService, List<Diagnostic> clusterDiagnostics) {
        // Feature 235 (FR-003): only a truly unbound index (snapshot == null) is not_indexed (191 I-A); a
        // loaded-but-empty index (artifactCount() == 0) flows to the normal overview path, where the 0-row
        // loops produce an honest empty success (no findings) with generation metadata preserved.
        if (snapshot == null) {
            return notIndexed(manifest);
        }

        long artifactCount = snapshot.artifactCount();
        long graphLinkCount = snapshot.linkCount();

        // --- bounded histograms / accumulators over the single pass ---
        Map<String, Integer> linkTypeCounts = new LinkedHashMap<>();
        Map<String, Integer> roleCounts = new LinkedHashMap<>();
        List<ArchitectureAnchor> entrypoints = new ArrayList<>();
        List<ArchitectureAnchor> persistence = new ArrayList<>();
        List<ArchitectureAnchor> security = new ArrayList<>();
        List<ArchitectureAnchor> topDegree = new ArrayList<>();
        long testMethodCount = 0L;
        long linkedTestCount = 0L;

        // Feature 155 (FR-013/O-6): module-spine accumulators in the SAME single pass.
        Map<String, Integer> artifactCountByModulePath = new LinkedHashMap<>();
        List<Artifact> moduleArtifacts = new ArrayList<>();
        List<ArchitectureOverview.ModuleEdge> moduleEdges = new ArrayList<>();

        // Feature 158 (FR-011): scheduling-artifact accumulator in the SAME single pass (no new scan).
        List<Artifact> schedulingArtifacts = new ArrayList<>();

        for (Artifact artifact : snapshot.artifacts()) {
            String id = artifact.id();
            String kind = artifact.kind();
            String role = roleOf(artifact);
            roleCounts.merge(role, 1, Integer::sum);

            // O-6: count contained artifacts per module label, EXCLUDING build.maven.module nodes themselves.
            if (KIND_BUILD_MAVEN_MODULE.equals(kind)) {
                moduleArtifacts.add(artifact);
                for (Link link : snapshot.linksFrom(id)) {
                    if (LINK_DECLARES_DEPENDENCY.equals(link.type())) {
                        moduleEdges.add(new ArchitectureOverview.ModuleEdge(link.sourceId(), link.targetId(),
                                scopesOf(link)));
                    }
                }
            } else {
                artifactCountByModulePath.merge(artifact.module(), 1, Integer::sum);
            }

            // linkTypes counted once per link via linksFrom (linksTo would re-count the same links).
            for (Link link : snapshot.linksFrom(id)) {
                linkTypeCounts.merge(link.type(), 1, Integer::sum);
            }

            long degree = degree(snapshot, id);
            topDegree.add(anchor(id, kind, artifact.name(), null, degree, null, null));

            if (ArchitecturalRole.ENTRY.equals(role) || ArchitecturalRole.CONTROLLER.equals(role)) {
                entrypoints.add(anchor(id, kind, artifact.name(), role, degree, null, null));
            }
            if (KIND_DB_TABLE.equals(kind)) {
                int entityCount = incomingCount(snapshot, id, LINK_MAPS_TO);
                int changesetCount = incomingCount(snapshot, id, LINK_CHANGESET_CREATES_TABLE);
                persistence.add(anchor(id, kind, artifact.name(), null, degree, entityCount, changesetCount));
            }
            if (KIND_SECURITY_RULE.equals(kind)) {
                security.add(anchor(id, kind, artifact.name(), null, degree, null, null));
            }
            if (KIND_TEST_METHOD.equals(kind)) {
                testMethodCount++;
                if (hasOutgoing(snapshot, id, LINK_TESTS)) {
                    linkedTestCount++;
                }
            }
            if (KIND_SCHEDULED_METHOD.equals(kind) || KIND_QUARTZ_JOB.equals(kind)) {
                schedulingArtifacts.add(artifact);
            }
        }

        // --- manifest-sourced sections (O(map size)) ---
        Map<String, Integer> kindCounts = kindCounts(snapshot, manifest);
        Map<String, Integer> rootCounts = manifest == null ? Map.of() : manifest.rootOriginCounts();

        Totals totals = new Totals(artifactCount, graphLinkCount,
                kindCounts.size(), linkTypeCounts.size(), roleCounts.size(), rootCounts.size());

        ArchitectureOverview overview = new ArchitectureOverview(
                ArchitectureOverview.STATUS_OK,
                generation(manifest),
                totals,
                countList(kindCounts, MAX_KINDS),
                countList(linkTypeCounts, MAX_LINK_TYPES),
                countList(roleCounts, MAX_ROLES),
                rootList(rootCounts),
                balancedEntrypointsList(entrypoints),
                anchorList(persistence),
                anchorList(security),
                anchorList(topDegree),
                testsSummary(testMethodCount, linkedTestCount),
                clustersSummary(clusterService, clusterDiagnostics),
                uncertainty(manifest),
                moduleSpine(snapshot, moduleArtifacts, moduleEdges, artifactCountByModulePath),
                scheduledEntrypoints(schedulingArtifacts));
        return enforceResponseSize(overview);
    }

    // ===== serialized-size ceiling (research R5; mirrors ClusterRetrievalService.enforceResponseSize) =====

    /**
     * Defense-in-depth on top of the hard COUNT caps: the count caps bound the NUMBER of entries, but a
     * pathological corpus with very long ids/names could still push the serialized payload over the
     * {@link #RESPONSE_SIZE_CEILING}. When that happens, progressively trim the anchor lists (the largest
     * variable-size contributors — topDegree first, then security, persistence, entrypoints), re-marking
     * {@code truncated}/{@code omittedCount}, until the response fits. The scalar totals + the manifest-sourced
     * count lists are always retained (the headline answer). Deterministic: trims by dropping the lowest-ranked
     * (already-sorted) anchors.
     */
    private static ArchitectureOverview enforceResponseSize(ArchitectureOverview overview) {
        if (serializedSize(overview) <= RESPONSE_SIZE_CEILING) {
            return overview;
        }
        AnchorList topDegree = overview.topDegree();
        AnchorList security = overview.security();
        AnchorList persistence = overview.persistence();
        AnchorList entrypoints = overview.entrypoints();
        ArchitectureOverview candidate = overview;
        // Trim in priority order until within budget or nothing left to trim.
        while (serializedSize(candidate) > RESPONSE_SIZE_CEILING) {
            if (!topDegree.anchors().isEmpty()) {
                topDegree = trimAnchorList(topDegree);
            } else if (!security.anchors().isEmpty()) {
                security = trimAnchorList(security);
            } else if (!persistence.anchors().isEmpty()) {
                persistence = trimAnchorList(persistence);
            } else if (!entrypoints.anchors().isEmpty()) {
                entrypoints = trimAnchorList(entrypoints);
            } else {
                break; // all anchor lists empty; cannot shrink further.
            }
            // Feature 158: the section is hard-capped (MAX_SCHEDULED=25); it is EXEMPT from the anchor-trim
            // loop and passed through unchanged, exactly like overview.modules().
            candidate = new ArchitectureOverview(overview.status(), overview.generation(), overview.totals(),
                    overview.kinds(), overview.linkTypes(), overview.roles(), overview.roots(),
                    entrypoints, persistence, security, topDegree, overview.tests(), overview.clusters(),
                    overview.uncertainty(), overview.modules(), overview.scheduledEntrypoints());
        }
        return candidate;
    }

    /** Drops the last (lowest-ranked) anchor, marking the list truncated with an incremented omittedCount. */
    private static AnchorList trimAnchorList(AnchorList list) {
        List<ArchitectureAnchor> kept = new ArrayList<>(list.anchors());
        kept.remove(kept.size() - 1);
        return new AnchorList(List.copyOf(kept), true, list.omittedCount() + 1);
    }

    private static int serializedSize(ArchitectureOverview overview) {
        try {
            return JSON.writeValueAsBytes(overview).length;
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return 0; // unserializable → treat as within budget (the tool layer surfaces the failure).
        }
    }

    // ===== degree / incidence (bounded; NEVER linksUnboundedScan) =====

    private static long degree(GraphSnapshot snapshot, String id) {
        return count(snapshot.linksFrom(id)) + count(snapshot.linksTo(id));
    }

    private static long count(Iterable<Link> links) {
        long n = 0L;
        for (Link ignored : links) {
            n++;
        }
        return n;
    }

    private static int incomingCount(GraphSnapshot snapshot, String id, String type) {
        int n = 0;
        for (Link link : snapshot.linksTo(id)) {
            if (type.equals(link.type())) {
                n++;
            }
        }
        return n;
    }

    private static boolean hasOutgoing(GraphSnapshot snapshot, String id, String type) {
        for (Link link : snapshot.linksFrom(id)) {
            if (type.equals(link.type())) {
                return true;
            }
        }
        return false;
    }

    private static String roleOf(Artifact artifact) {
        Object value = artifact.fields().get(ArchitecturalRole.FIELD);
        if (value == null) {
            return ArchitecturalRole.UNKNOWN;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? ArchitecturalRole.UNKNOWN : text;
    }

    private static ArchitectureAnchor anchor(String id, String kind, String name, String role, long degree,
                                             Integer entityCount, Integer changesetCount) {
        return new ArchitectureAnchor(id, kind, name == null ? "" : name, role, degree,
                entityCount, changesetCount);
    }

    // ===== section builders (deterministic ordering + caps) =====

    private static Map<String, Integer> kindCounts(GraphSnapshot snapshot, IndexingManifest manifest) {
        if (manifest != null && !manifest.kindCounts().isEmpty()) {
            return manifest.kindCounts();
        }
        // Fallback: count kinds over artifacts() (same result as the manifest's pre-materialized map).
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Artifact artifact : snapshot.artifacts()) {
            counts.merge(artifact.kind(), 1, Integer::sum);
        }
        return counts;
    }

    private static CountList countList(Map<String, Integer> counts, int cap) {
        List<KindCount> sorted = counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(e -> new KindCount(e.getKey(), e.getValue()))
                .toList();
        int total = sorted.size();
        List<KindCount> capped = total <= cap ? sorted : List.copyOf(sorted.subList(0, cap));
        return new CountList(capped, total > cap, Math.max(0, total - cap));
    }

    private static RootList rootList(Map<String, Integer> rootCounts) {
        List<Map.Entry<String, Integer>> sorted = rootCounts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .toList();
        int total = sorted.size();
        Map<String, Integer> capped = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(total, MAX_ROOTS); i++) {
            capped.put(sorted.get(i).getKey(), sorted.get(i).getValue());
        }
        return new RootList(capped, total > MAX_ROOTS, Math.max(0, total - MAX_ROOTS));
    }

    private static AnchorList anchorList(List<ArchitectureAnchor> anchors) {
        anchors.sort(Comparator.comparingLong(ArchitectureAnchor::degree).reversed()
                .thenComparing(ArchitectureAnchor::id));
        int total = anchors.size();
        List<ArchitectureAnchor> capped = total <= MAX_ANCHORS
                ? List.copyOf(anchors)
                : List.copyOf(anchors.subList(0, MAX_ANCHORS));
        return new AnchorList(capped, total > MAX_ANCHORS, Math.max(0, total - MAX_ANCHORS));
    }

    /**
     * Feature 150 (FR-018) — per-kind balancing of the bounded ENTRYPOINTS anchor list so no single artifact
     * kind floods {@code MAX_ANCHORS=25} (e.g. {@code web.mapping} is 33 on openmrs and would otherwise crowd
     * out every {@code java.class}/{@code struts.action}/{@code spring.endpoint} entry). Deterministic rule:
     * <ol>
     *   <li>group anchors by {@link ArchitectureAnchor#kind()}; sort each group by (degree desc, id asc);</li>
     *   <li>visit kinds in a deterministic order (kind string asc) and fill the 25 slots ROUND-ROBIN — one
     *       anchor per kind per pass — until full or all groups exhausted;</li>
     *   <li>{@code truncated = totalQualifying > kept}; {@code omittedCount = totalQualifying − kept}.</li>
     * </ol>
     * The kept list is then sorted by (degree desc, id asc) so the surfaced order still reads degree-first
     * (the balancing affects WHICH anchors survive, not the final presentation order). Generic — references no
     * plugin kind by name; benefits any multi-kind-entrypoint corpus. Other anchor lists keep {@link #anchorList}.
     */
    private static AnchorList balancedEntrypointsList(List<ArchitectureAnchor> anchors) {
        int total = anchors.size();
        if (total <= MAX_ANCHORS) {
            return anchorList(anchors);
        }
        // Group by kind; sort each group by (degree desc, id asc); kinds visited in ascending order.
        Map<String, List<ArchitectureAnchor>> byKind = new TreeMap<>();
        for (ArchitectureAnchor anchor : anchors) {
            byKind.computeIfAbsent(anchor.kind(), ignored -> new ArrayList<>()).add(anchor);
        }
        for (List<ArchitectureAnchor> group : byKind.values()) {
            group.sort(Comparator.comparingLong(ArchitectureAnchor::degree).reversed()
                    .thenComparing(ArchitectureAnchor::id));
        }
        // Round-robin one anchor per kind per pass until MAX_ANCHORS slots filled or all groups exhausted.
        List<ArchitectureAnchor> kept = new ArrayList<>(MAX_ANCHORS);
        Map<String, Integer> cursor = new LinkedHashMap<>();
        boolean progressed = true;
        while (kept.size() < MAX_ANCHORS && progressed) {
            progressed = false;
            for (Map.Entry<String, List<ArchitectureAnchor>> entry : byKind.entrySet()) {
                if (kept.size() >= MAX_ANCHORS) {
                    break;
                }
                int index = cursor.getOrDefault(entry.getKey(), 0);
                if (index < entry.getValue().size()) {
                    kept.add(entry.getValue().get(index));
                    cursor.put(entry.getKey(), index + 1);
                    progressed = true;
                }
            }
        }
        // Present in degree-desc/id-asc order (the balancing chose WHICH survive, not the display order).
        kept.sort(Comparator.comparingLong(ArchitectureAnchor::degree).reversed()
                .thenComparing(ArchitectureAnchor::id));
        return new AnchorList(List.copyOf(kept), true, total - kept.size());
    }

    private static TestsSummary testsSummary(long testMethodCount, long linkedTestCount) {
        Double ratio = testMethodCount == 0L
                ? null
                : (double) linkedTestCount / (double) testMethodCount;
        // Feature 207 (I-3): graphLinkedTestRatio is primary; coverageRatio is the deprecated alias (same value).
        return new TestsSummary(testMethodCount, linkedTestCount, ratio, ratio);
    }

    private static ClustersSummary clustersSummary(ClusterSnapshotService clusterService,
                                                   List<Diagnostic> clusterDiagnostics) {
        List<Diagnostic> diagnostics = clusterDiagnostics == null ? List.of() : clusterDiagnostics;
        Diagnostic availability = diagnostics.stream()
                .filter(d -> ClusteringDiagnosticCodes.LOAD_ERROR.equals(d.code())
                        || ClusteringDiagnosticCodes.RECOVERED.equals(d.code()))
                .findFirst().orElse(null);
        Diagnostic stale = diagnostics.stream().filter(d -> "retrieval.stale_generation".equals(d.code()))
                .findFirst().orElse(null);
        Diagnostic primary = availability != null ? availability : stale;
        String note = primary == null ? null : primary.code();
        String action = primary == null ? null : primary.recommendedAction();
        if (availability != null && stale != null) {
            action += " " + stale.message();
        }
        if (clusterService == null && availability != null) {
            return new ClustersSummary(0, List.of(), false, 0, note, action);
        }
        if (clusterService == null) {
            return new ClustersSummary(0, List.of(), false, 0,
                    ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                    ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION);
        }
        List<ClusterRecord> all = clusterService.all();
        List<ClusterAnchor> sorted = all.stream()
                .sorted(Comparator.<ClusterRecord>comparingInt(r -> r.memberArtifactIds().size()).reversed()
                        .thenComparing(ClusterRecord::id))
                .map(r -> new ClusterAnchor(r.id(), r.primaryName(), r.memberArtifactIds().size()))
                .toList();
        int total = sorted.size();
        List<ClusterAnchor> capped = total <= MAX_CLUSTERS
                ? sorted
                : List.copyOf(sorted.subList(0, MAX_CLUSTERS));
        return new ClustersSummary(total, capped, total > MAX_CLUSTERS,
                Math.max(0, total - MAX_CLUSTERS), note, action);
    }

    private static UncertaintySummary uncertainty(IndexingManifest manifest) {
        if (manifest == null) {
            return new UncertaintySummary(Map.of(), List.of(), false, 0);
        }
        // Severity histogram from the raw diagnostics (deterministic key order via TreeMap).
        Map<String, Integer> bySeverity = new TreeMap<>();
        for (Diagnostic diagnostic : manifest.diagnostics()) {
            bySeverity.merge(diagnostic.severity().name(), 1, Integer::sum);
        }
        // Code counts: prefer the pre-materialized diagnosticSummaries (totalCount), else fall back to the
        // raw diagnostics histogram.
        Map<String, Integer> codeCounts = new LinkedHashMap<>();
        if (!manifest.diagnosticSummaries().isEmpty()) {
            for (DiagnosticSummary summary : manifest.diagnosticSummaries()) {
                codeCounts.merge(summary.code(), summary.totalCount(), Integer::sum);
            }
        } else {
            for (Diagnostic diagnostic : manifest.diagnostics()) {
                codeCounts.merge(diagnostic.code(), 1, Integer::sum);
            }
        }
        List<DiagnosticCodeCount> sorted = codeCounts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .map(e -> new DiagnosticCodeCount(e.getKey(), e.getValue()))
                .toList();
        int total = sorted.size();
        List<DiagnosticCodeCount> capped = total <= MAX_DIAGNOSTICS
                ? sorted
                : List.copyOf(sorted.subList(0, MAX_DIAGNOSTICS));
        return new UncertaintySummary(Map.copyOf(bySeverity), capped, total > MAX_DIAGNOSTICS,
                Math.max(0, total - MAX_DIAGNOSTICS));
    }

    // ===== feature 155 module spine (bounded; linksFrom/linksTo only) =====

    @SuppressWarnings("unchecked")
    private static List<String> scopesOf(Link link) {
        Object value = link.fields().get(FIELD_SCOPES);
        if (value instanceof List<?> list) {
            List<String> scopes = new ArrayList<>();
            for (Object item : list) {
                scopes.add(String.valueOf(item));
            }
            return scopes;
        }
        return List.of();
    }

    private static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static ArchitectureOverview.ModuleSpine moduleSpine(GraphSnapshot snapshot,
            List<Artifact> moduleArtifacts, List<ArchitectureOverview.ModuleEdge> edges,
            Map<String, Integer> artifactCountByModulePath) {
        List<ArchitectureOverview.ModuleEntry> entries = new ArrayList<>();
        for (Artifact module : moduleArtifacts) {
            String modulePath = stringField(module, FIELD_MODULE_PATH);
            int internalDeps = incomingOrOutgoingCount(snapshot.linksFrom(module.id()));
            int dependents = incomingOrOutgoingCount(snapshot.linksTo(module.id()));
            int artifactCount = modulePath == null ? 0
                    : artifactCountByModulePath.getOrDefault(modulePath, 0);
            entries.add(new ArchitectureOverview.ModuleEntry(
                    orEmpty(stringField(module, FIELD_ARTIFACT_ID)),
                    orEmpty(stringField(module, FIELD_GROUP_ID)),
                    orEmpty(modulePath),
                    orEmpty(stringField(module, FIELD_PACKAGING)),
                    stringField(module, FIELD_PARENT_GA),
                    Boolean.parseBoolean(String.valueOf(module.fields().get(FIELD_REACTOR_ROOT))),
                    internalDeps, dependents, artifactCount));
        }
        // Deterministic order: artifactCount desc, then modulePath asc.
        entries.sort(Comparator.comparingInt(ArchitectureOverview.ModuleEntry::artifactCount).reversed()
                .thenComparing(ArchitectureOverview.ModuleEntry::modulePath));
        int totalModules = entries.size();
        boolean modulesTruncated = totalModules > MAX_MODULES;
        List<ArchitectureOverview.ModuleEntry> cappedEntries = modulesTruncated
                ? List.copyOf(entries.subList(0, MAX_MODULES)) : List.copyOf(entries);

        List<ArchitectureOverview.ModuleEdge> sortedEdges = new ArrayList<>(edges);
        sortedEdges.sort(Comparator.comparing(ArchitectureOverview.ModuleEdge::from)
                .thenComparing(ArchitectureOverview.ModuleEdge::to));
        int totalEdges = sortedEdges.size();
        boolean edgesTruncated = totalEdges > MAX_MODULE_EDGES;
        List<ArchitectureOverview.ModuleEdge> cappedEdges = edgesTruncated
                ? List.copyOf(sortedEdges.subList(0, MAX_MODULE_EDGES)) : List.copyOf(sortedEdges);

        int omitted = Math.max(0, totalModules - MAX_MODULES) + Math.max(0, totalEdges - MAX_MODULE_EDGES);
        return new ArchitectureOverview.ModuleSpine(cappedEntries, cappedEdges,
                modulesTruncated || edgesTruncated, omitted);
    }

    private static int incomingOrOutgoingCount(Iterable<Link> links) {
        int n = 0;
        for (Link link : links) {
            if (LINK_DECLARES_DEPENDENCY.equals(link.type())) {
                n++;
            }
        }
        return n;
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private static ArchitectureOverview.ModuleSpine emptyModuleSpine() {
        return new ArchitectureOverview.ModuleSpine(List.of(), List.of(), false, 0);
    }

    private static Generation generation(IndexingManifest manifest) {
        if (manifest == null) {
            return null;
        }
        return new Generation(manifest.generationId(), null, manifest.completedAt());
    }

    private ArchitectureOverview notIndexed(IndexingManifest manifest) {
        Totals totals = new Totals(0L, 0L, 0, 0, 0, 0);
        return new ArchitectureOverview(
                ArchitectureOverview.STATUS_NOT_INDEXED,
                generation(manifest),
                totals,
                new CountList(List.of(), false, 0),
                new CountList(List.of(), false, 0),
                new CountList(List.of(), false, 0),
                new RootList(Map.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new AnchorList(List.of(), false, 0),
                new TestsSummary(0L, 0L, null, null),
                new ClustersSummary(0, List.of(), false, 0, ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                        ClusteringDiagnosticCodes.NOT_INDEXED_RECOMMENDED_ACTION),
                new UncertaintySummary(Map.of(), List.of(), false, 0),
                emptyModuleSpine(),
                ArchitectureOverview.ScheduledEntrypoints.EMPTY);
    }

    // ===== feature 158 scheduled-entrypoints section (generic; kind/field STRINGS only) =====

    /**
     * Builds the bounded "Scheduled Entrypoints" section from the {@code scheduling.*} artifacts collected in
     * the single pass: maps each to a {@link ArchitectureOverview.ScheduledEntry} (rendering the schedule +
     * target from generic fields), sorts deterministically (kind asc, then id asc), and caps at
     * {@link #MAX_SCHEDULED}. Present-but-empty ({@link ArchitectureOverview.ScheduledEntrypoints#EMPTY}) when
     * there are no scheduling artifacts.
     */
    private static ArchitectureOverview.ScheduledEntrypoints scheduledEntrypoints(
            List<Artifact> schedulingArtifacts) {
        if (schedulingArtifacts.isEmpty()) {
            return ArchitectureOverview.ScheduledEntrypoints.EMPTY;
        }
        List<ArchitectureOverview.ScheduledEntry> entries = new ArrayList<>();
        for (Artifact artifact : schedulingArtifacts) {
            entries.add(new ArchitectureOverview.ScheduledEntry(
                    artifact.id(),
                    artifact.kind(),
                    orEmpty(stringField(artifact, FIELD_SCHEDULE_KIND)),
                    renderSchedule(artifact),
                    renderTarget(artifact)));
        }
        entries.sort(Comparator.comparing(ArchitectureOverview.ScheduledEntry::kind)
                .thenComparing(ArchitectureOverview.ScheduledEntry::id));
        int total = entries.size();
        boolean truncated = total > MAX_SCHEDULED;
        List<ArchitectureOverview.ScheduledEntry> capped = truncated
                ? List.copyOf(entries.subList(0, MAX_SCHEDULED)) : List.copyOf(entries);
        return new ArchitectureOverview.ScheduledEntrypoints(capped, truncated,
                Math.max(0, total - capped.size()));
    }

    /** The rendered schedule expression: cron text, else {@code fixedRate=<v>}/{@code fixedDelay=<v>}, else unknown. */
    private static String renderSchedule(Artifact artifact) {
        String cron = stringField(artifact, FIELD_CRON_EXPRESSION);
        if (cron != null && !cron.isBlank()) {
            return cron;
        }
        String fixedRate = stringField(artifact, FIELD_FIXED_RATE);
        if (fixedRate != null && !fixedRate.isBlank()) {
            return "fixedRate=" + fixedRate;
        }
        String fixedDelay = stringField(artifact, FIELD_FIXED_DELAY);
        if (fixedDelay != null && !fixedDelay.isBlank()) {
            return "fixedDelay=" + fixedDelay;
        }
        return "unknown";
    }

    /** The rendered target: {@code targetType#targetMethod} (scheduled_method) else {@code jobClass} (quartz_job). */
    private static String renderTarget(Artifact artifact) {
        String targetType = stringField(artifact, FIELD_TARGET_TYPE);
        String targetMethod = stringField(artifact, FIELD_TARGET_METHOD);
        if (targetType != null && !targetType.isBlank() && targetMethod != null && !targetMethod.isBlank()) {
            return targetType + "#" + targetMethod;
        }
        return orEmpty(stringField(artifact, FIELD_JOB_CLASS));
    }
}
