package io.effective.retrieval.core.runtime.architecture;

import io.effective.retrieval.core.api.model.cluster.KindCount;
import java.util.List;
import java.util.Map;

/**
 * Feature 111 — the BOUNDED, deterministic architecture-overview read model returned by the
 * {@code get_architecture} MCP tool and the {@code architecture} CLI command (both via the shared
 * {@link ArchitectureOverviewService}).
 *
 * <p>This is the read-model v0: it carries ONLY what {@code get_architecture} consumes (NOT the full 086
 * read model). It is an immutable value computed per call by {@link ArchitectureReadModel} from the active
 * {@code GraphSnapshot} + {@code IndexingManifest} (+ a nullable cluster service).
 *
 * <p><b>Bounded by construction</b> (constitution VI): every enumerated list is capped (see
 * {@link ArchitectureReadModel} caps) and carries {@code truncated}/{@code omittedCount}; the scalar
 * {@link Totals} always carry the FULL counts (the caps bound enumerated detail, NOT the headline numbers).
 * There is NO full-dump mode.
 *
 * <p><b>Plugin-first</b>: every kind/link/role reference is a registered namespaced STRING; this type and
 * {@link ArchitectureReadModel} import NO {@code io.effective.retrieval.plugin.*} package (enforced by
 * {@code ArchitectureReadModelImportGuardTest}).
 */
public record ArchitectureOverview(
        String status,
        Generation generation,
        Totals totals,
        CountList kinds,
        CountList linkTypes,
        CountList roles,
        RootList roots,
        AnchorList entrypoints,
        AnchorList persistence,
        AnchorList security,
        AnchorList topDegree,
        TestsSummary tests,
        ClustersSummary clusters,
        UncertaintySummary uncertainty,
        ModuleSpine modules,
        ScheduledEntrypoints scheduledEntrypoints
) {
    /** Status when the project is bound + indexed and the overview is materialized. */
    public static final String STATUS_OK = "ok";

    /** Status when there is no active binding or the snapshot is empty (zero artifacts). */
    public static final String STATUS_NOT_INDEXED = "architecture.not_indexed";

    /** Cluster summary note when clustering is opt-out / the cluster snapshot is absent. */
    public static final String CLUSTERING_NOT_INDEXED = "clustering.not_indexed";

    public boolean indexed() {
        return STATUS_OK.equals(status);
    }

    /** Generation metadata sourced from the manifest. All fields nullable. */
    public record Generation(String generationId, String freshness, String completedAt) {
    }

    /** FULL (uncapped) headline counts. The enumerated lists below are capped; these are not. */
    public record Totals(long artifactCount, long graphLinkCount,
                         int distinctKinds, int distinctLinkTypes, int distinctRoles, int distinctRoots) {
    }

    /** A capped top-N {name,count} list (reuses core-api {@link KindCount}). */
    public record CountList(List<KindCount> entries, boolean truncated, int omittedCount) {
    }

    /** A capped {root -> originCount} map. */
    public record RootList(Map<String, Integer> originCounts, boolean truncated, int omittedCount) {
    }

    /**
     * One anchor record with optional kind-specific fields. {@code role} is present for entrypoints;
     * {@code entityCount}/{@code changesetCount} are present for persistence anchors (incoming
     * {@code maps_to}/{@code changeset.creates_table} link counts). Each {@code id} is a stable follow-up
     * handle for {@code get_artifact}/{@code describe_artifact_structure}/{@code traverse}.
     */
    public record ArchitectureAnchor(String id, String kind, String name, String role, long degree,
                                     Integer entityCount, Integer changesetCount) {
    }

    /** A capped list of anchors ordered by degree desc, id asc. */
    public record AnchorList(List<ArchitectureAnchor> anchors, boolean truncated, int omittedCount) {
    }

    /**
     * Tests summary. {@code graphLinkedTestRatio} = {@code linkedTestCount / testMethodCount} (null when
     * there are zero test methods) — a graph call-edge-recall lower bound, NOT execution coverage. The
     * heavily-tested code may have far higher real (line/branch) coverage than this ratio implies; it only
     * measures how many test methods the deterministic extractors could LINK to production via {@code tests}
     * edges. Feature 207 (I-3): {@code coverageRatio} is retained as a DEPRECATED alias carrying the identical
     * value for one release — prefer {@code graphLinkedTestRatio}.
     *
     * @param graphLinkedTestRatio the honest recall-lower-bound ratio (primary; null on zero denominator)
     * @param coverageRatio        deprecated alias of {@code graphLinkedTestRatio} (identical value)
     */
    public record TestsSummary(long testMethodCount, long linkedTestCount, Double graphLinkedTestRatio,
                               Double coverageRatio) {
    }

    /**
     * Cluster summary (one input, not the whole answer). {@code note} carries the stable
     * availability or freshness code; {@code recommendedAction} explains absence, storage recovery
     * or stale recovered history. Both fields are null on a healthy current clustered path.
     */
    public record ClustersSummary(int clusterCount, List<ClusterAnchor> top, boolean truncated,
                                  int omittedCount, String note, String recommendedAction) {
    }

    public record ClusterAnchor(String clusterId, String label, int memberCount) {
    }

    /** Uncertainty summary from manifest diagnostics: severity histogram + top-N {code,count}. */
    public record UncertaintySummary(Map<String, Integer> countsBySeverity, List<DiagnosticCodeCount> codes,
                                     boolean truncated, int omittedCount) {
    }

    public record DiagnosticCodeCount(String code, int count) {
    }

    /**
     * Feature 155 (FR-013, US2) — the additive Maven module spine. PRESENT-BUT-EMPTY (empty lists, zero
     * edges) on a project with zero {@code build.maven.module} artifacts (G10/D-1) — it compares equal and
     * MUST NOT perturb the existing totals/sections. Capped (MAX_MODULES/MAX_MODULE_EDGES); deterministically
     * ordered (artifactCount desc, then modulePath asc). Built from registered kind/link STRINGS only.
     */
    public record ModuleSpine(List<ModuleEntry> modules, List<ModuleEdge> edges, boolean truncated,
                              int omittedCount) {
        public ModuleSpine {
            modules = List.copyOf(modules == null ? List.of() : modules);
            edges = List.copyOf(edges == null ? List.of() : edges);
        }

        /** The present-but-empty spine (G10/D-1) — zero modules, zero edges, untruncated. */
        public static final ModuleSpine EMPTY = new ModuleSpine(List.of(), List.of(), false, 0);
    }

    /**
     * One {@code build.maven.module} spine entry. {@code internalDependencyCount} = outgoing
     * {@code declares_dependency}; {@code dependentCount} = incoming; {@code artifactCount} = indexed
     * artifacts whose 127 {@code module} label == this {@code modulePath}, EXCLUDING {@code build.maven.module}
     * artifacts themselves (O-6).
     */
    public record ModuleEntry(String artifactId, String groupId, String modulePath, String packaging,
                              String parentGa, boolean reactorRoot, int internalDependencyCount,
                              int dependentCount, int artifactCount) {
    }

    /** One bounded module dependency edge ({@code declares_dependency}) with the merged scopes. */
    public record ModuleEdge(String from, String to, List<String> scopes) {
        public ModuleEdge {
            scopes = List.copyOf(scopes == null ? List.of() : scopes);
        }
    }

    /**
     * Feature 158 (FR-011, US1) — the additive typed "Scheduled Entrypoints" section: the bounded,
     * schedule-visible list of scheduling entrypoints (Spring {@code @Scheduled} methods + Quartz job
     * classes). PRESENT-BUT-EMPTY ({@link #EMPTY}) on a project with zero {@code scheduling.*} artifacts
     * (the OpenMRS clean negative) — it compares equal and MUST NOT perturb the existing totals/sections.
     * Capped ({@code MAX_SCHEDULED=25}); deterministically ordered (kind asc, then id asc). Built from
     * registered kind/field STRINGS only (no plugin import).
     */
    public record ScheduledEntrypoints(List<ScheduledEntry> entries, boolean truncated, int omittedCount) {
        public ScheduledEntrypoints {
            entries = List.copyOf(entries == null ? List.of() : entries);
        }

        /** The present-but-empty section — zero entries, untruncated (the clean-negative case). */
        public static final ScheduledEntrypoints EMPTY = new ScheduledEntrypoints(List.of(), false, 0);
    }

    /**
     * One scheduled-entrypoint section entry. {@code schedule} is the rendered expression (cron text, else
     * {@code fixedRate=<v>}/{@code fixedDelay=<v>}, else {@code unknown} for Quartz — the schedule
     * visibility IS the feature value); {@code target} is {@code targetType#targetMethod} (scheduled_method)
     * or {@code jobClass} (quartz_job).
     */
    public record ScheduledEntry(String id, String kind, String scheduleKind, String schedule, String target) {
    }
}
