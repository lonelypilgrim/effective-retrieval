package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.cluster.core.ClusterIndexingStep;
import io.effective.retrieval.cluster.core.ClusteringRuntimeOverrides;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.cluster.ClusterIndexingLifecycle;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ManualLinkDiagnosticCodes;
import io.effective.retrieval.core.api.model.ManualLinkSpec;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import io.effective.retrieval.core.api.model.ResolutionQuery;
import io.effective.retrieval.core.api.model.ResolutionState;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.DiagnosticBudget;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import io.effective.retrieval.core.api.plugin.sdk.PluginConfigValidator;
import io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver;
import io.effective.retrieval.core.api.plugin.sdk.PluginTypeDomain;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class IndexingCoordinator {
    // Feature 157 (FR-016/SC-004, T-5 component split): logs the three incremental-path component
    // spans (re-extraction-skipped reload, re-link-all, Lucene-commit+snapshot) at INFO so the
    // latency benchmark can record them SEPARATELY. Not asserted; observability only.
    private static final java.util.logging.Logger INCREMENTAL_TIMING_LOG =
            java.util.logging.Logger.getLogger(IndexingCoordinator.class.getName() + ".incrementalTiming");
    // Feature 252 (FR-005): per-class JUL logger for swallowed index/load-path diagnostics. JUL defaults
    // to stderr (no ConsoleHandler/stdout sink) so MCP stdio JSON-RPC framing is not corrupted (FR-009).
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(IndexingCoordinator.class.getName());
    private final LuceneArtifactSearch artifactSearch;
    private final GraphSnapshotStore graphSnapshotStore;
    private final IndexingManifestStore manifestStore;
    /**
     * Feature 337 (FR-004). An injectable INSTANCE, not a static helper, and injected through a setter
     * rather than the constructor — feature 330 froze this constructor's arity after finding 291 of 293
     * call sites would break.
     *
     * <p>The seam exists so {@code ShrinkGuardNonInvocationTest} can assert the guard is NOT invoked on
     * the no-op and concurrent-call paths. That cell cannot be written any other way: on the no-op path
     * the loss is zero, so a wrongly invoked guard would simply account, leave identical durable state,
     * and emit no refusal — asserting "nothing was refused" would pass against the very defect the
     * exclusion contract exists to prevent. The invocation COUNT is the oracle; durable state is not.
     */
    private GenerationShrinkGuard shrinkGuard = new GenerationShrinkGuard();
    private final List<RetrievalPlugin> plugins;
    private final AtomicBoolean indexingInProgress = new AtomicBoolean();
    private ChangeDetector.InputAccess inputAccess = ChangeDetector.FILES;
    private java.util.function.Function<java.io.OutputStream, java.io.OutputStream> cacheSink =
            java.util.function.Function.identity();

    IndexingCoordinator withCacheSink(
            java.util.function.Function<java.io.OutputStream, java.io.OutputStream> sink) {
        this.cacheSink = java.util.Objects.requireNonNull(sink);
        return this;
    }
    private ClusterIndexingStep clusterStep = ClusterIndexingStep.disabled();
    // Feature 178 (FR-009): the edge-type registry built once on the production startup path and passed
    // in from RetrievalRuntimeFactory.create(Path) (the STORED factory field, NOT a rebuild). When set,
    // emitManualLinks sources its known-type policy from the registry's isKnownType(...) so the manual-
    // link "known engine type OR manual.-prefixed" rule shares the registry's source of truth. Null in
    // the legacy/standalone constructors → emitManualLinks falls back to the per-descriptor union.
    private io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry edgeTypeRegistry;

    // Feature 173 (FR-X1): each lever is independently togglable (default ON) so its component-latency
    // delta can be attributed in isolation and a test can prove the lever changes only when/how-eagerly/
    // whether, never WHAT is served (toggling a lever OFF must yield the same served result).
    private boolean leverASnapshotBodyReuseEnabled = true;
    private boolean leverBStreamingCacheLoadEnabled = true;
    private boolean leverCClusterProjectionReuseEnabled = true;

    /** Feature 173 (FR-X1): toggle lever a (snapshot body-skip). For tests/attribution only. */
    public void setLeverASnapshotBodyReuseEnabled(boolean enabled) {
        this.leverASnapshotBodyReuseEnabled = enabled;
    }

    /** Feature 173 (FR-X1): toggle lever b (streaming cache load). For tests/attribution only. */
    public void setLeverBStreamingCacheLoadEnabled(boolean enabled) {
        this.leverBStreamingCacheLoadEnabled = enabled;
    }

    /** Feature 173 (FR-X1): toggle rider c (clustering projection reuse). For tests/attribution only. */
    public void setLeverCClusterProjectionReuseEnabled(boolean enabled) {
        this.leverCClusterProjectionReuseEnabled = enabled;
    }

    // Sampling cap for index.duplicate_artifact_merged: multi-module projects can
    // contain many colliding artifact ids; sample a bounded set and summarize the rest.
    private static final int DUPLICATE_ARTIFACT_SAMPLE_LIMIT = 25;
    // Cap on the TOTAL evidence entries a retained artifact keeps after merging (inclusive
    // of its own initial evidence, which seeds the accumulator) so a pathologically copied id
    // cannot bloat a single record. The occurrence count is NOT capped — it reflects the true
    // total number of occurrences even when evidence is truncated.
    private static final int MERGED_EVIDENCE_CAP = io.effective.retrieval.core.api.model.AggregateEvidence.CAP;
    // Additive Artifact.fields key recording how many source occurrences (across modules
    // or paths) collapsed into the retained artifact for its id.
    private static final String DUPLICATE_OCCURRENCES_FIELD = "duplicateOccurrenceCount";
    private static final String DUPLICATE_ARTIFACT_MERGED = "index.duplicate_artifact_merged";
    // Feature 122 (D8): sampling cap for the core framework-version conflict diagnostic, mirroring
    // DUPLICATE_ARTIFACT_SAMPLE_LIMIT so a mixed-version monolith samples a bounded set and summarizes the rest.
    private static final int FRAMEWORK_VERSION_SAMPLE_LIMIT = 25;
    // Feature 101 (FR-003, O3): the single shared stable core-component id used for BOTH the manual
    // Link.producer AND its Evidence.producer (Evidence Principle III — a deliberate stable id, not a
    // repeated magic literal). The manual_link.* DIAGNOSTICS, by contrast, use the coordinator's
    // diagnostic(...) helper whose producer is "indexing-coordinator" (the index-time-diagnostic owner).
    private static final String MANUAL_LINK_PRODUCER = "retrieval-profile";
    // Feature 101: the profile-relative source path recorded on every manual link's Evidence.
    private static final String MANUAL_LINK_SOURCE_PATH = "retrieval-profile.yml";
    // Feature 101 (I3): the SAME syntactic gate Link.requireLinkType enforces (namespaced lower-case, no
    // hyphens/uppercase). Pre-checked in the emitter so an invalid type yields manual_link.invalid_type
    // BEFORE the Link ctor (which would THROW), per the I3 independent AND-gate.
    private static final Pattern MANUAL_LINK_TYPE_PATTERN =
            Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    // Feature 104 US2 / 105: generic DEFAULT generated/local-index exclude globs and the "defaults active?"
    // rule are owned by GeneratedDirExcludes (the single source of truth shared with the source-content
    // search service, so the scan and the index see the same selected file set). Reference it by alias so
    // the existing call sites below are unchanged.
    static final List<String> DEFAULT_GENERATED_DIR_EXCLUDES =
            GeneratedDirExcludes.DEFAULT_GENERATED_DIR_EXCLUDES;
    // Feature 157 (FR-009): the Lucene/engine index schema version folded into the profile-input hash
    // and the fact-cache header; a mismatch on load forces a full-rebuild fallback (FR-010).
    private static final String LUCENE_INDEX_SCHEMA_VERSION = LuceneArtifactSearch.INDEX_SCHEMA_VERSION;
    // Known local-index directories whose presence-at-root triggers the index.generated_dir_skipped
    // diagnostic (so the operator sees that prior tool output was excluded by default).
    private static final List<String> KNOWN_LOCAL_INDEX_DIRS = List.of(
            ".effective-retrieval", ".codebase-memory", ".codegraphcontext");
    // Our own workspace dir always exists during a run (lock + async-job state are written before
    // extraction); only PRIOR index OUTPUT (a persisted manifest/graph/cluster snapshot from an earlier
    // run) means there is generated content worth flagging. Other tools' dirs are flagged on any content.
    private static final String OWN_WORKSPACE_DIR = ".effective-retrieval";
    private static final List<String> OWN_PRIOR_OUTPUT_MARKERS = List.of(
            "index-manifest.json", "graph-snapshot.json", "cluster-snapshot.json");

    public IndexingCoordinator(
            LuceneArtifactSearch artifactSearch,
            GraphSnapshotStore graphSnapshotStore,
            IndexingManifestStore manifestStore,
            List<RetrievalPlugin> plugins
    ) {
        this.artifactSearch = java.util.Objects.requireNonNull(artifactSearch, "artifactSearch");
        this.graphSnapshotStore = java.util.Objects.requireNonNull(graphSnapshotStore, "graphSnapshotStore");
        this.manifestStore = java.util.Objects.requireNonNull(manifestStore, "manifestStore");
        this.plugins = List.copyOf(plugins == null ? List.of() : plugins);
    }

    private SnapshotBundleStore bundleStore = new SnapshotBundleStore();
    private final IndexWriterLock writerLock = new IndexWriterLock();

    void useBundleStore(SnapshotBundleStore store) {
        bundleStore = java.util.Objects.requireNonNull(store);
    }

    public void setClusterStep(ClusterIndexingStep step) {
        this.clusterStep = step;
    }

    /**
     * Feature 178 (FR-009): inject the edge-type registry built once on the production startup path
     * ({@code RetrievalRuntimeFactory} constructor). {@code emitManualLinks} then sources its known-type
     * policy from it rather than re-collecting the per-descriptor {@code linkTypes()} union. Behavior is
     * identical for real corpora (the registry's known set == the union of declared link types).
     */
    public void setEdgeTypeRegistry(io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry registry) {
        this.edgeTypeRegistry = registry;
    }

    public IndexingManifest index(Path projectRoot) {
        return index(projectRoot, false);
    }

    /**
     * Feature 174 (C1/FR-006): the force-aware index entry. {@code force=true} (a recovery re-index after an
     * INCOMPATIBLE verdict) threads down to {@link IncrementalIndexingPlan#decide} and short-circuits to a
     * full rebuild ({@code forced_recovery}) BEFORE any cache-header check — so re-extraction is never skipped
     * even when the incompatibility is in a dimension the cache header does not track (the Lucene major/minor
     * dimension). {@code index(Path)} delegates with {@code force=false} (the unchanged incremental path).
     */
    public IndexingManifest index(Path projectRoot, boolean force) {
        var lock = writerLock.tryAcquireForIndex(projectRoot);
        if (lock.isEmpty()) {
            return busyManifest();
        }
        try (var owner = lock.get()) {
            return index(projectRoot, force, owner);
        }
    }

    public IndexingManifest index(Path projectRoot, boolean force, IndexWriterLock.LockHandle owner) {
        return indexRun(projectRoot, force, owner).manifest();
    }

    /**
     * Feature 502 (FR-001/FR-003): one run's manifest plus the graph snapshot it built and saved, or a
     * null snapshot when it built none (NOOP, shrink refusal, busy). Handed to the caller once and never
     * kept here, so {@code RetrievalService} can build the validation summary without re-reading the file.
     * It equals the file modulo per-element generation ids (a lever-A save keeps the prior body) and the
     * searchable text {@code load} drops; the summary reads neither.
     */
    public record IndexRun(IndexingManifest manifest, GraphSnapshot snapshot) {
    }

    public IndexRun indexRun(Path projectRoot, boolean force, IndexWriterLock.LockHandle owner) {
        owner.requireRoot(projectRoot);
        if (!indexingInProgress.compareAndSet(false, true)) {
            return new IndexRun(busyManifest(), null);
        }
        try {
            recoverSnapshot(projectRoot, owner);
            IndexRun result = doIndex(projectRoot, force, false);
            return result == null ? doIndex(projectRoot, force, true) : result;
        } finally {
            indexingInProgress.set(false);
        }
    }

    public void recoverSnapshot(Path projectRoot, IndexWriterLock.LockHandle owner) {
        bundleStore.recover(workspacePath(projectRoot), owner);
    }

    private IndexingManifest busyManifest() {
        return new IndexingManifest(generationId(), 0, Map.of(), List.of(), List.of(writerBusyDiagnostic()),
                Instant.now().toString());
    }

    static Diagnostic writerBusyDiagnostic() {
        return new Diagnostic("index.concurrent_call", DiagnosticSeverity.ERROR,
                "An indexing or snapshot operation already owns this workspace.",
                List.of(), null, List.of(), "Wait for the active writer and retry.",
                "not-indexed", "indexing-coordinator");
    }

    public static RetrievalStatus writerBusyStatus() {
        return new RetrievalStatus(null, null, "FAILED", List.of(writerBusyDiagnostic()));
    }

    /**
     * Feature 094 (FR-016): export the workspace at {@code workspace} into a bundle at
     * {@code bundleTarget}, guarded by the SAME {@code indexingInProgress} lock as {@link #index}.
     *
     * <p>A concurrent acquisition failure returns a {@link RetrievalStatus} with
     * {@code index.concurrent_call} ERROR and NO partial work.
     */
    public RetrievalStatus exportSnapshot(Path workspace, Path bundleTarget, String profileHash) {
        if (!Files.isDirectory(workspace)) {
            return new RetrievalStatus(null, null, "FAILED",
                    List.of(SnapshotBundleStore.error(SnapshotDiagnosticCodes.EXPORT_ERROR,
                            "Snapshot workspace does not exist.")));
        }
        var lock = writerLock.tryAcquireWorkspace(workspace);
        if (lock.isEmpty()) {
            return writerBusyStatus();
        }
        try (var owner = lock.get()) {
            return exportSnapshot(workspace, bundleTarget, profileHash, owner);
        }
    }

    public RetrievalStatus exportSnapshot(Path workspace, Path bundleTarget, String profileHash,
                                          IndexWriterLock.LockHandle owner) {
        owner.requireWorkspace(workspace);
        if (!indexingInProgress.compareAndSet(false, true)) {
            return writerBusyStatus();
        }
        try {
            var exported = bundleStore.export(workspace, bundleTarget, profileHash, owner);
            String generation = exported.index().generationId();
            return new RetrievalStatus(generation, generation, exported.degraded() ? "PARTIAL" : "FRESH",
                    exported.degraded() ? exported.index().diagnostics() : List.of());
        } catch (IndexAttemptFailure failure) {
            return new RetrievalStatus(null, null, "FAILED", failure.diagnostics());
        } catch (BundleArchive.Failure failure) {
            LOG.log(java.util.logging.Level.FINE, "Snapshot export refused", failure);
            return new RetrievalStatus(null, null, "FAILED",
                    List.of(SnapshotBundleStore.error(failure.code, failure.getMessage())));
        } catch (IOException failure) {
            LOG.log(java.util.logging.Level.WARNING, "Snapshot export failed", failure);
            return new RetrievalStatus(null, null, "FAILED",
                    List.of(SnapshotBundleStore.error(SnapshotDiagnosticCodes.EXPORT_ERROR,
                            "Unable to write the snapshot bundle.")));
        } finally {
            indexingInProgress.set(false);
        }
    }

    /**
     * Feature 094 (FR-016): import the bundle at {@code bundleSource} into {@code workspace},
     * guarded by the SAME {@code indexingInProgress} lock as {@link #index}.
     *
     * <p>Returns a {@link RetrievalStatus} that reflects the post-import state. A concurrent
     * acquisition failure returns {@code index.concurrent_call} ERROR with NO partial work.
     * On profileHash mismatch, a {@code snapshot.profile_changed} WARN is added.
     */
    public RetrievalStatus importSnapshot(Path bundleSource, Path workspace, boolean overwrite) {
        return importSnapshot(bundleSource, workspace, overwrite, null, null);
    }

    public RetrievalStatus importSnapshot(Path bundleSource, Path workspace, boolean overwrite,
                                          String currentProfileHash) {
        return importSnapshot(bundleSource, workspace, overwrite, currentProfileHash, null);
    }

    /**
     * Feature 094 (FR-016/FR-018): import with optional profileHash comparison for the advisory WARN.
     * {@code currentProfileHash} may be null (no WARN emitted then).
     *
     * <p>F-5 (inter-lock race fix): {@code postImportAction} is executed INSIDE the
     * {@code indexingInProgress} lock window, immediately after a successful promote and BEFORE
     * the lock is released. This allows callers to perform forced-reload of in-memory indexes
     * atomically with the import, so a concurrent {@code index()} cannot interleave between the
     * promote and the reload. The action is NOT called on failure. May be {@code null}.
     */
    public RetrievalStatus importSnapshot(Path bundleSource, Path workspace, boolean overwrite,
                                          String currentProfileHash, Runnable postImportAction) {
        var lock = writerLock.tryAcquireWorkspace(workspace);
        if (lock.isEmpty()) {
            return writerBusyStatus();
        }
        try (var owner = lock.get()) {
            return importSnapshot(bundleSource, workspace, overwrite, currentProfileHash, postImportAction, owner);
        }
    }

    public RetrievalStatus importSnapshot(Path bundleSource, Path workspace, boolean overwrite,
                                          String currentProfileHash, Runnable postImportAction,
                                          IndexWriterLock.LockHandle owner) {
        owner.requireWorkspace(workspace);
        if (!indexingInProgress.compareAndSet(false, true)) {
            return writerBusyStatus();
        }
        try {
            var result = bundleStore.importVerified(bundleSource, workspace, overwrite, owner);
            if (result.manifest() == null) {
                return new RetrievalStatus(null, null, "FAILED", result.diagnostics());
            }
            if (postImportAction != null) {
                postImportAction.run();
            }
            String genId = result.manifest().generationId();
            List<Diagnostic> diagnostics = new ArrayList<>(result.diagnostics());
            diagnostics.add(SnapshotBundleStore.info(SnapshotDiagnosticCodes.IMPORTED,
                    "Bundle imported successfully. GenerationId: " + genId));
            String bundleProfileHash = result.manifest().profileHash();
            if (currentProfileHash != null && bundleProfileHash != null && !currentProfileHash.equals(bundleProfileHash)) {
                diagnostics.add(SnapshotBundleStore.warn(SnapshotDiagnosticCodes.PROFILE_CHANGED,
                        "Bundle profileHash (" + boundedProfileHash(bundleProfileHash)
                                + ") differs from the current project profile hash (" + boundedProfileHash(currentProfileHash)
                                + "). A re-index is recommended."));
            }
            return new RetrievalStatus(genId, genId, result.degraded() ? "PARTIAL" : "FRESH", diagnostics);
        } catch (IndexAttemptFailure failure) {
            String serving = GenerationPublication.inspectWorkspace(workspace).generation();
            return new RetrievalStatus(serving, serving, "FAILED", failure.diagnostics());
        } catch (IOException | RuntimeException ex) {
            LOG.log(java.util.logging.Level.WARNING, "Snapshot import failed", ex);
            String serving = GenerationPublication.inspectWorkspace(workspace).generation();
            return new RetrievalStatus(serving, serving, "FAILED",
                    List.of(SnapshotBundleStore.error(SnapshotDiagnosticCodes.IMPORT_ERROR, "Snapshot import failed.")));
        } finally {
            indexingInProgress.set(false);
        }
    }

    private static String boundedProfileHash(String hash) {
        return hash.length() > 128 ? hash.substring(0, 128) : hash;
    }

    /** Feature 337: the shrink-guard injection seam. Package-private; see the field doc. */
    IndexingCoordinator withInputAccess(ChangeDetector.InputAccess input) {
        this.inputAccess = java.util.Objects.requireNonNull(input);
        return this;
    }

    IndexingCoordinator withShrinkGuard(GenerationShrinkGuard guard) {
        this.shrinkGuard = guard == null ? new GenerationShrinkGuard() : guard;
        return this;
    }

    public static Path manifestPath(Path projectRoot) {
        return workspacePath(projectRoot).resolve("index-manifest.json");
    }

    public static Path graphSnapshotPath(Path projectRoot) {
        return workspacePath(projectRoot).resolve("graph-snapshot.json");
    }

    /** Feature 059: location of 056's persisted cluster snapshot for query-time consumption. */
    public static Path clusterSnapshotPath(Path projectRoot) {
        return workspacePath(projectRoot).resolve("cluster-snapshot.json");
    }

    public static Path workspacePath(Path projectRoot) {
        return projectRoot.resolve(".effective-retrieval");
    }

    /**
     * Feature 068 / 069: index-time clustering gate. Clustering is OPT-IN — a project enables it via
     * {@code pluginSettings.clustering.enabled = true}. Absent / not-a-Map / non-boolean values fall
     * back to the default (FALSE = off). Never throws.
     *
     * <p>069 reverted 068's default-ON policy: on a large monolith, clustering added ~70s to a first
     * index and the O(clusters²) lineage step made re-indexing pathological (large enterprise corpus produced ~39.6K
     * clusters → ~1.5B Jaccard comparisons → multi-minute / effectively-hung re-index). Clustering
     * stays wired and available on demand; making it safe to default-on needs the clustering
     * performance work tracked in the remediation backlog.
     */
    static boolean clusteringEnabled(Map<String, Object> pluginSettings) {
        if (pluginSettings == null) {
            return false;
        }
        Object clustering = pluginSettings.get("clustering");
        if (!(clustering instanceof Map<?, ?> clusteringMap)) {
            return false;
        }
        Object enabled = clusteringMap.get("enabled");
        return enabled instanceof Boolean flag ? flag : false;
    }

    /**
     * Feature 081: resolves {@code pluginSettings.clustering.dropUnclusteredOrphans} (default TRUE —
     * sub-minClusterSize standalone orphans are NOT promoted to clusters). Absent / not-a-Map →
     * default, no WARN. Present but not a boolean → default + one {@code clustering.malformed_settings}
     * WARN (mirrors {@code search.malformed_settings}). Never throws.
     */
    static boolean dropUnclusteredOrphans(Map<String, Object> pluginSettings, String generationId,
                                          Consumer<Diagnostic> sink) {
        if (pluginSettings == null) {
            return true;
        }
        Object clustering = pluginSettings.get("clustering");
        if (!(clustering instanceof Map<?, ?> clusteringMap)) {
            return true;
        }
        Object raw = clusteringMap.get("dropUnclusteredOrphans");
        if (raw == null) {
            return true;
        }
        if (raw instanceof Boolean flag) {
            return flag;
        }
        if (sink != null) {
            sink.accept(new Diagnostic(
                    "clustering.malformed_settings",
                    DiagnosticSeverity.WARN,
                    "pluginSettings.clustering.dropUnclusteredOrphans must be a boolean; observed type: "
                            + raw.getClass().getSimpleName() + ". Falling back to the default (true).",
                    List.of(),
                    "retrieval-profile.yml",
                    List.of(),
                    "Set pluginSettings.clustering.dropUnclusteredOrphans to true or false.",
                    generationId,
                    "clustering",
                    Map.of("key", "pluginSettings.clustering.dropUnclusteredOrphans",
                            "observedType", raw.getClass().getSimpleName())));
        }
        return true;
    }

    /**
     * Feature 159: reads the {@code clustering} sub-map from {@code pluginSettings} (or null when it is
     * absent / not a Map). Shared by the four Leiden-setting resolvers below.
     */
    private static Map<?, ?> clusteringMap(Map<String, Object> pluginSettings) {
        if (pluginSettings == null) {
            return null;
        }
        Object clustering = pluginSettings.get("clustering");
        return clustering instanceof Map<?, ?> map ? map : null;
    }

    /**
     * Feature 159: emits a single {@code clustering.malformed_settings} WARN for a wrong-typed
     * {@code pluginSettings.clustering.<name>} value (mirrors the 081 orphan-drop resolver). The
     * caller falls back to the documented default (a null runtime override = "keep base config").
     */
    private static void malformedClusteringSetting(String key, Object raw, String expected,
                                                   String generationId, Consumer<Diagnostic> sink) {
        if (sink == null) {
            return;
        }
        String observedType = raw == null ? "null" : raw.getClass().getSimpleName();
        sink.accept(new Diagnostic(
                "clustering.malformed_settings",
                DiagnosticSeverity.WARN,
                "pluginSettings.clustering." + key + " must be " + expected + "; observed type: "
                        + observedType + ". Falling back to the default.",
                List.of(),
                "retrieval-profile.yml",
                List.of(),
                "Set pluginSettings.clustering." + key + " to " + expected + ".",
                generationId,
                "clustering",
                Map.of("key", "pluginSettings.clustering." + key, "observedType", observedType)));
    }

    /**
     * Feature 159: resolves {@code pluginSettings.clustering.algorithm}. Absent / not-a-Map → null
     * (keep base). Present non-String → null + one {@code clustering.malformed_settings} WARN. An
     * unknown-but-string value passes through (the indexing-step selector emits the unknown-NAME
     * fallback; the resolver only rejects wrong TYPES). Never throws.
     */
    static String clusteringAlgorithm(Map<String, Object> pluginSettings, String generationId,
                                      Consumer<Diagnostic> sink) {
        Map<?, ?> clustering = clusteringMap(pluginSettings);
        if (clustering == null) {
            return null;
        }
        Object raw = clustering.get("algorithm");
        if (raw == null) {
            return null;
        }
        if (raw instanceof String value) {
            return value;
        }
        malformedClusteringSetting("algorithm", raw, "a string", generationId, sink);
        return null;
    }

    /**
     * Feature 159: resolves {@code pluginSettings.clustering.gamma}. Absent → null. Present Number →
     * its double value. Present non-Number → null + one malformed WARN. Never throws.
     */
    static Double clusteringGamma(Map<String, Object> pluginSettings, String generationId,
                                  Consumer<Diagnostic> sink) {
        Map<?, ?> clustering = clusteringMap(pluginSettings);
        if (clustering == null) {
            return null;
        }
        Object raw = clustering.get("gamma");
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number value && !(raw instanceof Boolean)) {
            return value.doubleValue();
        }
        malformedClusteringSetting("gamma", raw, "a number", generationId, sink);
        return null;
    }

    /**
     * Feature 159: resolves {@code pluginSettings.clustering.leidenMaxIterations}. Absent → null.
     * Present non-Boolean integral Number → its int value. Present wrong type (incl. Boolean) → null +
     * one malformed WARN. Never throws.
     */
    static Integer clusteringLeidenMaxIterations(Map<String, Object> pluginSettings, String generationId,
                                                 Consumer<Diagnostic> sink) {
        Map<?, ?> clustering = clusteringMap(pluginSettings);
        if (clustering == null) {
            return null;
        }
        Object raw = clustering.get("leidenMaxIterations");
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number value && !(raw instanceof Boolean)) {
            return value.intValue();
        }
        malformedClusteringSetting("leidenMaxIterations", raw, "an integer", generationId, sink);
        return null;
    }

    /**
     * Feature 159: resolves {@code pluginSettings.clustering.leidenSeed}. Absent → null. Present
     * non-Boolean Number → its long value. Present wrong type → null + one malformed WARN. Never throws.
     */
    static Long clusteringLeidenSeed(Map<String, Object> pluginSettings, String generationId,
                                     Consumer<Diagnostic> sink) {
        Map<?, ?> clustering = clusteringMap(pluginSettings);
        if (clustering == null) {
            return null;
        }
        Object raw = clustering.get("leidenSeed");
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number value && !(raw instanceof Boolean)) {
            return value.longValue();
        }
        malformedClusteringSetting("leidenSeed", raw, "an integer", generationId, sink);
        return null;
    }

    /**
     * Feature 331 — what {@link #extractArtifacts} produces.
     *
     * <p>{@code excludedFileReads} is a RETURNED RUNNING TOTAL rather than a shared counter: the
     * phase increments it with {@code +=} on a primitive local, so it cannot be carried by
     * reference the way the collection accumulators are.
     */
    private record ArtifactExtraction(
            Map<String, List<Diagnostic>> extractionDiagnosticsByPlugin,
            ArtifactLookup lookup,
            long excludedFileReads,
            String failedArtifactProducer,
            // Feature 517 (FR-011): plugins whose extraction this run read another project file.
            Set<String> crossFileProducerIds) {
    }

    /**
     * Phase 4 of {@link #doIndex} — run every active plugin's artifact extractors, reloading
     * unchanged files' artifacts from the fact cache on the incremental path.
     *
     * <p>Feature 331: extracted unchanged. The feature-241 shared parse-state holder is threaded
     * through from {@link RunSetup}, NOT copied, so a Java source file is still parsed once per run
     * across all Java-aware extractors.
     */
    private ArtifactExtraction extractArtifacts(Path projectRoot, RunSetup setup, PhaseClock clock,
            ChangeDetector.ChangeSet changeSet, Map<String, FileFactCache.FileFactEntry> cachedEntries,
            Map<String, FileFactCache.PluginExtractionSnapshot> skippedPlugins, boolean incremental,
            List<Artifact> artifacts, List<Diagnostic> globalDiagnostics,
            List<DiagnosticSummary> globalDiagnosticSummaries, long excludedFileReads,
            IncrementalIndexingPlan plan, String generationId) {
        ProjectProfile profile = setup.profile();
        Map<String, PluginStatusBuilder> buildersByPluginId = setup.buildersByPluginId();
        FileSelector fileSelector = setup.fileSelector();
        Predicate<String> secretSkip = setup.secretSkip();
        FrameworkSelectionStore frameworkSelectionStore = setup.frameworkSelectionStore();
        io.effective.retrieval.core.api.plugin.ParseRunState parseRunState = setup.parseRunState();
        List<io.effective.retrieval.core.api.version.VersionEvidence> pomVersionEvidence =
                setup.pomVersionEvidence();
        List<PluginStatusBuilder> builders = setup.builders();
        Map<String, FileSelector> pluginFileSelectors = setup.pluginFileSelectors();
        Map<String, Long> pluginExcludedFileReads = setup.pluginExcludedFileReads();
        Set<String> crossFileProducerIds = new java.util.TreeSet<>();
        Set<String> safeProducers = setup.safeProducers();
            String failedArtifactProducer = null;
            clock.extractionStartNanos = System.nanoTime();
            // The cached links for unchanged files are NOT reloaded — v1 re-links ALL files over the full
            // union (FR-004). Only artifacts are reloaded (the expensive parse is what we skip).
            if (incremental) {
                for (String unchangedFile : changeSet.unchanged()) {
                    FileFactCache.FileFactEntry entry = cachedEntries.get(unchangedFile);
                    if (entry == null) {
                        continue;
                    }
                    // Feature 355 (FR-002): when the plugins recorded for this file are per-file-safe,
                    // EVERY artifact the file produced is safe to reload — whatever producer string the
                    // artifact happens to carry. Feature 162 filtered per artifact on
                    // Artifact.producer() against a set of PLUGIN IDS, asserting in a comment that the
                    // two namespaces coincide. They do not: a plugin may mint under a producer id that
                    // is not its own, and those artifacts were silently dropped here on every
                    // incremental re-index, with every link into them dangling and dropped after
                    // (ROADMAP #217 — the concrete instance is named in the plugin's own tests and in
                    // docs/analysis/2026-08-27-sqlconfig-incremental-table-loss.md, not in core).
                    boolean reloadEverything = reloadsEveryCachedArtifact(
                            entry.producerPluginIds(), safeProducers, setup.activePluginIds());
                    for (Artifact cached : entry.materializedArtifacts()) {
                        // Feature 162 (D1/FR-002) otherwise stands unchanged, and its rationale with it:
                        // an unsafe plugin's artifacts are NEVER sourced from the cache — they come
                        // solely from its fresh full re-extraction below, so its cross-file-derived
                        // fields are always current. On a file touched by BOTH a safe and an unsafe
                        // plugin the per-file list cannot separate them, so the per-artifact filter is
                        // still the only sound rule there.
                        if (!reloadEverything && !safeProducers.contains(cached.producer())) {
                            continue;
                        }
                        artifacts.add(cached);
                        // Attribute the reloaded artifact to its producing plugin's status builder so the
                        // manifest's per-plugin artifact counts equal a full rebuild's (162 FR-011).
                        //
                        // Feature 355: this lookup is keyed by PLUGIN id and Artifact.producer() is not
                        // one for every artifact — the same namespace conflation the reload rule above
                        // exists to undo, one line further down. Left uncorrected it would trade the old
                        // consistent wrongness (absent from the graph AND from the count) for a new
                        // inconsistent one: present in the graph, missing from the count, which is
                        // precisely what FR-011 forbids. On a full rebuild the owning plugin's extractor
                        // returns the artifact and builder.addArtifacts(extracted) counts it, so the
                        // reload must name the same owner.
                        PluginStatusBuilder owner = buildersByPluginId.get(cached.producer());
                        if (owner == null) {
                            owner = soleOwningBuilder(entry.producerPluginIds(), buildersByPluginId);
                        }
                        if (owner != null) {
                            owner.addArtifacts(List.of(cached));
                        }
                    }
                }
            }

            // Feature 164 (FR-012): the per-plugin EXTRACTION diagnostics this run, captured for persistence in
            // each unsafe plugin's snapshot (so a future skip can re-emit them; the OTHER diagnostic sources —
            // validation, frameworkSupport, role-assignment, files-excluded — re-run identically on a skip and
            // are NOT snapshotted). For a skipped plugin this run, its reused diagnostics carry forward verbatim.
            Map<String, List<Diagnostic>> extractionDiagnosticsByPlugin = new LinkedHashMap<>();
            ArtifactLookup lookup = lookup(artifacts);
            for (PluginStatusBuilder builder : builders) {
                // Feature 164 (FR-002/FR-004/FR-009/FR-012): a skip-eligible unsafe plugin SKIPS its artifact
                // extractors entirely and instead contributes its COMPLETE prior-run snapshot — added to the
                // artifact union AND to its status builder (so per-plugin counts match a full rebuild,
                // mirroring 162 FR-011). The snapshot's pre-dedup raw artifacts then flow through the SAME
                // role assignment + order-independent dedup as a full rebuild → byte-identical. The
                // per-file reload above never reloads an UNSAFE plugin's artifacts, so there is
                // no double-source. Reused diagnostics are RE-STAMPED to the CURRENT generationId (C2: the
                // Diagnostic record forbids a blank/stale generationId).
                FileFactCache.PluginExtractionSnapshot skipped = skippedPlugins.get(builder.pluginId());
                if (skipped != null) {
                    builder.addArtifacts(skipped.artifacts());
                    artifacts.addAll(skipped.artifacts());
                    // Feature 533 (T020): the reused diagnostics are NOT offered to the skip collector. They are
                    // the budget's samples only, so they would undercount; ReceiptAssembly carries this plugin's
                    // prior receipts forward whole instead.
                    setup.receiptTap().produced(builder.pluginId(),
                            skipped.artifacts().stream().map(IndexingCoordinator::fileOf).toList());
                    List<Diagnostic> reused = restampDiagnostics(skipped.diagnostics(), generationId);
                    builder.addDiagnostics(reused);
                    globalDiagnostics.addAll(reused);
                    // Carry the reused extraction diagnostics forward so the persisted snapshot stays complete
                    // across consecutive skip runs (next run re-stamps to its own generationId, FR-012).
                    extractionDiagnosticsByPlugin.put(builder.pluginId(), reused);
                    Diagnostic skipDiagnostic = incrementalDiagnostic(
                            IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTION_SKIPPED,
                            "Unsafe plugin " + builder.pluginId() + " skipped re-extraction; reused "
                                    + skipped.artifacts().size() + " prior artifact(s).",
                            generationId, Map.of("pluginId", builder.pluginId(),
                                    "reusedArtifactCount", skipped.artifacts().size()));
                    builder.addDiagnostics(List.of(skipDiagnostic));
                    globalDiagnostics.add(skipDiagnostic);
                    if (setup.crossFileProducerIds().contains(builder.pluginId())) {
                        crossFileProducerIds.add(builder.pluginId());  // reused facts keep their inputs
                    }
                    continue;
                }
                // Feature 162 (D1/FR-001): the per-plugin artifact-extraction selector. On the incremental
                // path a per-file-safe plugin reads ONLY changed files (its unchanged-file artifacts were
                // reloaded from the cache above); an unsafe plugin reads EVERY file (accept-all). On the full
                // path every plugin reads every file (unchanged behavior).
                FileSelector artifactExtractionSelector = incremental && safeProducers.contains(builder.pluginId())
                        ? plan.changedFileSelector()
                        : fileSelector;
                for (ArtifactExtractor extractor : builder.plugin().artifactExtractors()) {
                    ExtractionContext context = new ExtractionContext(profile, lookup);
                    context.setPluginId(builder.pluginId());
                    setup.receiptTap().install(context, builder.pluginId()); // Feature 533 (D6)
                    context.setFileSelector(artifactExtractionSelector);
                    // Feature 517: other project files stay readable as inputs on an incremental run.
                    context.setProjectInputSelector(fileSelector);
                    context.setPluginFileSelector(pluginFileSelectors.get(builder.pluginId()));
                    context.setSecretSkip(secretSkip);
                    context.setFrameworkSelectionStore(frameworkSelectionStore);
                    context.setPomVersionEvidence(pomVersionEvidence);
                    context.setParseRunState(parseRunState);
                    try {
                        List<Artifact> extracted = extractor.extract(projectRoot, context);
                        if (context.projectInputDependenceRecorded()) {
                            crossFileProducerIds.add(builder.pluginId());
                        }
                        // Feature 051 D5: plugin-authored summaries — invoke
                        // RetrievalPlugin.summarize(artifact) before persistence. Default
                        // implementation returns artifact.summary() so plugins that don't
                        // override are byte-for-byte unchanged.
                        extracted = applySummarize(builder.plugin(), extracted);
                        builder.addArtifacts(extracted);
                        if (extracted != null) { // Feature 533 (D9): who produced from which file
                            setup.receiptTap().produced(builder.pluginId(),
                                    extracted.stream().map(IndexingCoordinator::fileOf).toList());
                        }
                        artifacts.addAll(extracted == null ? List.of() : extracted);
                        builder.addDiagnostics(context.diagnostics());
                        builder.addDiagnosticSummaries(context.diagnosticSummaries());
                        globalDiagnostics.addAll(context.diagnostics());
                        globalDiagnosticSummaries.addAll(context.diagnosticSummaries());
                        // Feature 164 (FR-012): capture this extractor's diagnostics for the unsafe plugin's
                        // persisted snapshot (accumulated across all of the plugin's artifact extractors).
                        if (context.diagnostics() != null && !context.diagnostics().isEmpty()) {
                            extractionDiagnosticsByPlugin
                                    .computeIfAbsent(builder.pluginId(), ignored -> new ArrayList<>())
                                    .addAll(context.diagnostics());
                        }
                    } catch (RuntimeException ex) {
                        IndexAttemptFailure.abortExtraction(ex, setup.parseRunState(), generationId,
                                null, globalDiagnostics);
                        if (failedArtifactProducer == null) {
                            failedArtifactProducer = builder.pluginId();
                        }
                        Diagnostic diagnostic = diagnostic("index.extractor_failed", DiagnosticSeverity.WARN,
                                "Artifact extractor failed for plugin " + builder.pluginId() + ": "
                                        + ex.getClass().getSimpleName(), generationId);
                        builder.addFailure(diagnostic);
                        globalDiagnostics.add(diagnostic);
                    }
                    excludedFileReads += context.excludedFileCount();
                    pluginExcludedFileReads.merge(builder.pluginId(), context.pluginExcludedFileCount(), Long::sum);
                }
            }
        return new ArtifactExtraction(extractionDiagnosticsByPlugin, lookup, excludedFileReads, failedArtifactProducer,
                crossFileProducerIds);
    }

    /**
     * Feature 331 — what {@link #extractLinks} produces.
     *
     * <p>{@code artifacts} AND {@code links} are RETURNED rather than accumulated in place. Both are
     * REASSIGNED inside the phase — role assignment rebinds both, dedup-by-id rebinds artifacts, and
     * the manual-link emit rebinds links — and rebinding a parameter does not propagate to the
     * caller. Returning only {@code links} silently dropped every artifact rebinding: architectural
     * roles vanished and duplicate ids survived to the snapshot build. The identity gate on three
     * real corpora did NOT catch it; the unit suite did.
     */
    private record LinkExtraction(
            List<Artifact> artifacts,
            List<Link> links,
            long excludedFileReads,
            ResolutionKeyIndex priorKeyIndex,
            List<String> cachedBoundedLinkTypes,
            Set<String> closureFiles,
            Map<String, Set<String>> freshConsultedKeysByFile,
            Set<String> boundedLinkTypesThisRun,
            List<Artifact> rawArtifacts) {
    }

    /**
     * Phase 5 of {@link #doIndex} — run the link extractors over the artifact union, apply
     * dedup/conflict resolution and role assignment, then emit operator-declared manual links.
     *
     * <p>Feature 331: extracted unchanged, including the feature-163 bounded-relink closure on the
     * incremental path and the full-tree pass on a rebuild.
     */
    private LinkExtraction extractLinks(Path projectRoot, RunSetup setup, PhaseClock clock,
            ChangeDetector.ChangeSet changeSet, Map<String, FileFactCache.FileFactEntry> cachedEntries,
            Optional<FileFactCache.CacheContents> cache, boolean incremental, List<Artifact> artifacts,
            List<Link> links, List<Diagnostic> globalDiagnostics,
            List<DiagnosticSummary> globalDiagnosticSummaries,
            Map<String, List<Diagnostic>> extractionDiagnosticsByPlugin, ArtifactLookup lookup,
            long excludedFileReads, String generationId) {
        ProjectProfile profile = setup.profile();
        FileSelector fileSelector = setup.fileSelector();
        FrameworkSelectionStore frameworkSelectionStore = setup.frameworkSelectionStore();
        List<io.effective.retrieval.core.api.version.VersionEvidence> pomVersionEvidence =
                setup.pomVersionEvidence();
        List<PluginStatusBuilder> builders = setup.builders();
        Map<String, PluginStatusBuilder> buildersByPluginId = setup.buildersByPluginId();
        Map<String, Long> pluginExcludedFileReads = setup.pluginExcludedFileReads();
        Set<String> safeProducers = setup.safeProducers();
            clock.linkStartNanos = System.nanoTime();
            // Feature 163 (FR-001/FR-002/FR-006): compute the bounded-relink closure decision ONCE for this
            // run (incremental only). On the full path it is null (re-link-all, capture the index). The
            // closure is derived from the changed file's cached∪fresh artifacts via the plugin's deriver.
            ResolutionKeyIndex priorKeyIndex = ResolutionKeyIndex.fromMap(
                    cache.map(FileFactCache.CacheContents::resolutionKeyIndex).orElseGet(Map::of));
            List<String> cachedBoundedLinkTypes = cache.map(FileFactCache.CacheContents::boundedLinkTypes)
                    .orElseGet(List::of);
            BoundedRelinkClosure.Decision closureDecision = incremental
                    ? computeBoundedRelinkClosure(plugins, changeSet, cachedEntries, artifacts, priorKeyIndex,
                            generationId, globalDiagnostics)
                    : null;
            Set<String> closureFiles = closureDecision instanceof BoundedRelinkClosure.Closure c
                    ? c.files()
                    : null;
            // The per-file consulted-resolution-key sets this run captured from the BOUNDED_RELINK_SAFE
            // extractors (for rebuilding the persisted reverse index). On a bounded run only closure files are
            // captured; non-closure files keep their prior keys (merged in writeFactCache).
            Map<String, Set<String>> freshConsultedKeysByFile = new LinkedHashMap<>();
            Set<String> boundedLinkTypesThisRun = new java.util.TreeSet<>();
            boolean anyExtractorBounded = false;
            // Feature 332: set when FR-004 reported WHY bounding did not happen, so the generic
            // cause-asserting diagnostic below does not contradict it.
            //
            // FR-004 is the ONLY path that needs it. On the FR-005 abandon path `boundThisExtractor`
            // was true, so `anyExtractorBounded` is already set at the decision point and the generic
            // diagnostic is suppressed by that alone — an assignment there would be dead. Verified by
            // deleting it: the suite stays green.
            boolean boundingDisabledExplained = false;
            for (PluginStatusBuilder builder : builders) {
                if (projectInputs(builder) && builder.failures > 0) {
                    continue;
                }
                for (LinkExtractor extractor : builder.plugin().linkExtractors()) {
                    LinkContext context = newLinkContext(setup, lookup, artifacts, builder.pluginId(),
                            fileSelector);
                    // Feature 163 (D1): per-EXTRACTOR selector. A BOUNDED_RELINK_SAFE re-parsing extractor on
                    // an INCREMENTAL run with a tight Closure re-parses ONLY the closure (its non-closure raw
                    // links are reloaded from the cache below); every other extractor — incl. this plugin's
                    // artifact-driven declares/has_risk ones (RISK-2) — keeps the unrestricted selector.
                    boolean extractorBoundedSafe = extractor.boundedRelinkSafe(context);
                    // Feature 332 (FR-001/FR-002): the types this extractor OWNS are DECLARED, read
                    // generically — core names no plugin id, no extractor class and no link type.
                    Set<String> declared = extractorBoundedSafe
                            ? extractor.boundedOwnedLinkTypes(context)
                            : Set.of();
                    final Set<String> declaredOwnedTypes = declared == null ? Set.of() : declared;
                    // FR-004: declaring nothing means "do not bound me", NOT "I own nothing". Bounding
                    // an extractor with an empty ownership set is what discarded every cached link it
                    // owned; re-link-all is slower and correct, and the fallback is announced.
                    boolean boundThisExtractor = closureFiles != null && extractorBoundedSafe
                            && !declaredOwnedTypes.isEmpty();
                    if (closureFiles != null && extractorBoundedSafe && declaredOwnedTypes.isEmpty()) {
                        globalDiagnostics.add(incrementalDiagnostic(
                                "index.bounded_relink_ownership_undeclared",
                                "Extractor for plugin " + builder.pluginId() + " is bounded-relink-safe but "
                                        + "declares no owned link types; re-linked all files instead of bounding.",
                                generationId, Map.of("pluginId", builder.pluginId())));
                        boundingDisabledExplained = true;
                    }
                    if (boundThisExtractor) {
                        // Set HERE, as on master — at the decision, not after a successful extract. Moving it
                        // after the try meant a bounded extractor that THREW left this false, and the generic
                        // `bounded_relink_disabled` diagnostic then fired claiming a cause ("closure-unsafe
                        // resolver lane active") that was not true and had not fired before this feature.
                        anyExtractorBounded = true;
                        context.setFileSelector(ChangeDetector.changedFileSelector(closureFiles));
                    }
                    try {
                        List<Link> extracted = extractor.extract(context);
                        List<Link> extractedLinks = extracted == null ? List.of() : extracted;
                        // FR-005: DECLARATION COVERAGE. Every type the bounded extractor actually emitted
                        // must be one it declared — a type emitted but not declared is exactly a type whose
                        // non-closure cached links are being dropped.
                        //
                        // NOT a non-closure round-trip equality: the reload selects by
                        // (producer, type ∈ declared) over the cache, so any "expected" count computed the
                        // same way is an identity that would pass with the defect fully present.
                        if (boundThisExtractor) {
                            Set<String> undeclared = new java.util.TreeSet<>();
                            for (Link link : extractedLinks) {
                                if (!declaredOwnedTypes.contains(link.type())) {
                                    undeclared.add(link.type());
                                }
                            }
                            if (!undeclared.isEmpty()) {
                                globalDiagnostics.add(boundedLinkLossDiagnostic(builder.pluginId(),
                                        undeclared, declaredOwnedTypes, generationId));
                                // FR-005a: abandon bounding and re-run UNBOUNDED, before any write phase. A
                                // remedy that only protected the cache would leave a degraded snapshot on
                                // disk with a healthy cache behind it. A FRESH context is mandatory — the
                                // bounded one has already accumulated diagnostics, summaries and consulted
                                // keys, and reusing it would double-count all three. The invariant is NOT
                                // re-applied to the unbounded pass: an unbounded extractor filters nothing
                                // out of the cache, so there is nothing left for it to protect.
                                setup.receiptTap().discard(context); // Feature 533: not counted twice
                                context = newLinkContext(setup, lookup, artifacts, builder.pluginId(),
                                        fileSelector);
                                List<Link> unbounded = extractor.extract(context);
                                extractedLinks = unbounded == null ? List.of() : unbounded;
                                boundThisExtractor = false;
                            }
                        }
                        if (boundThisExtractor) {
                            extractedLinks.forEach(link -> boundedLinkTypesThisRun.add(link.type()));
                            // Reload this extractor's NON-closure raw links from the cache (its closure links
                            // were just re-emitted). Ownership = (producer == plugin id) AND link type in the
                            // extractor's DECLARED set, so this plugin's artifact-driven declares/has_risk
                            // extractors are not double-counted. The union is re-resolved against the full
                            // artifact union below (FR-001).
                            //
                            // Feature 332: the ownership set is the DECLARATION, never what this run happened
                            // to emit. Deriving it from the emission (`cachedBoundedLinkTypes ∪
                            // boundedLinkTypesThisRun`) meant a closure that emitted nothing owned nothing, so
                            // every cached link of every type was dropped — 83,282 `calls` edges on
                            // ofbiz-framework, permanently, with no diagnostic.
                            List<Link> reloaded = reloadNonClosureBoundedLinks(cachedEntries, closureFiles,
                                    builder.pluginId(), declaredOwnedTypes);
                            extractedLinks = new ArrayList<>(extractedLinks);
                            extractedLinks.addAll(reloaded);
                        }
                        builder.addLinks(extractedLinks);
                        links.addAll(extractedLinks);
                        builder.addDiagnostics(context.diagnostics());
                        builder.addDiagnosticSummaries(context.diagnosticSummaries());
                        globalDiagnostics.addAll(context.diagnostics());
                        globalDiagnosticSummaries.addAll(context.diagnosticSummaries());
                        // Capture the consulted resolution keys this extractor recorded (BOUNDED_RELINK_SAFE
                        // extractors only emit them; others' map is empty). Union across extractors per file.
                        context.consultedResolutionKeysByFile().forEach((file, keys) ->
                                freshConsultedKeysByFile.computeIfAbsent(file, ignored -> new java.util.TreeSet<>())
                                        .addAll(keys));
                    } catch (RuntimeException ex) {
                        IndexAttemptFailure.abortExtraction(ex, setup.parseRunState(), generationId,
                                projectInputs(builder) ? builder.pluginId() : null, globalDiagnostics);
                        // Feature 333 (ROADMAP #152): a throwing extractor contributes NOTHING to
                        // `links`, and writeFactCache rebuilds every per-file entry from that list —
                        // so before this feature the failure DELETED every cached link this producer
                        // owned, for every file. On the bounded lane that is permanent: the next run
                        // re-emits only the closure and reloads the rest from the cache the failing
                        // run just emptied. Measured: 1 -> 0 links, and the two following HEALTHY runs
                        // stayed at 0, recoverable only by `index --force`, announced once at WARN and
                        // silent forever after. This is ROADMAP #151's pathology through another door.
                        //
                        // The repair goes into `links` — not into the cache write — so the published
                        // snapshot, the Lucene index and the fact cache are all built from the SAME
                        // repaired list. Protecting only the cache is the 332 FR-005a split brain.
                        Set<String> failedOwnedTypes = declaredOwnedTypesForFailure(extractor, setup,
                                lookup, artifacts, builder.pluginId(), fileSelector);
                        Reinstatement reinstatement = reinstateFailedExtractorLinks(cachedEntries,
                                builder.pluginId(), failedOwnedTypes, links, changeSet);
                        List<Link> reinstated = reinstatement.links();
                        // BOTH, and in this order: `links` is what every persist phase reads, and the
                        // builder is what the manifest's per-plugin linkCount reports. Publishing N
                        // links while reporting the producer at 0 is a manifest that contradicts its
                        // own index (feature 162 FR-011).
                        builder.addLinks(reinstated);
                        links.addAll(reinstated);
                        Diagnostic diagnostic = extractorFailedDiagnostic(builder.pluginId(), ex,
                                failedOwnedTypes, reinstated.size(), reinstatement.fromChangedFiles(), generationId);
                        builder.addFailure(diagnostic);
                        globalDiagnostics.add(diagnostic);
                    }
                    excludedFileReads += context.excludedFileCount();
                    pluginExcludedFileReads.merge(builder.pluginId(), context.pluginExcludedFileCount(), Long::sum);
                }
            }
            // FR-010: a closure WAS computed (a deriver-supplying plugin is active + the change is bounded-
            // shaped) but NO extractor ended up bounded → the bounded-capable extractor opted out this run
            // (the 089 symbol-solver lane resolves through the type hierarchy, which the closure does not
            // cover). It correctly re-linked all files; emit the NAMED disable diagnostic for observability.
            //
            // Feature 332: this message ASSERTS A CAUSE — "closure-unsafe resolver lane active". Feature
            // 332 introduced two OTHER ways for a run to end with nothing bounded (an undeclared ownership
            // set, FR-004; an abandoned bounded pass, FR-005), and each already emits its own, accurate
            // diagnostic. Emitting this one as well would publish a false statement about why bounding did
            // not happen — the exact defect class a previous final review caught in feature 317. It is
            // therefore suppressed when a more specific reason was already reported.
            if (closureFiles != null && !anyExtractorBounded && !boundingDisabledExplained) {
                globalDiagnostics.add(incrementalDiagnostic("index.bounded_relink_disabled",
                        "Bounded re-link disabled this run (closure-unsafe resolver lane active); re-linked all files.",
                        generationId, Map.of()));
            }

            pluginExcludedFileReads.forEach((pluginId, count) -> {
                if (count > 0) {
                    Diagnostic diagnostic = pluginFilesExcludedDiagnostic(pluginId, count, generationId);
                    globalDiagnostics.add(diagnostic);
                    PluginStatusBuilder builder = buildersByPluginId.get(pluginId);
                    if (builder != null) {
                        builder.addDiagnostics(List.of(diagnostic));
                    }
                }
            });

            // Feature 098 (FR-008): one bounded aggregate INFO per run reporting how many file reads the
            // user include/exclude selection skipped (secret-skips are not counted here).
            if (excludedFileReads > 0) {
                globalDiagnostics.add(filesExcludedDiagnostic(excludedFileReads, generationId));
            }

            RoleAssignmentService.Result roleAssignment = new RoleAssignmentService().assign(profile, generationId,
                    plugins, artifacts, links, setup.parseRunState());
            // Feature 054 T027 (FR-010): the legacy defensive ArrayList copies
            // are removed. RoleAssignmentService.Result already wraps inputs
            // with List.copyOf (immutable), so a second wrapping is redundant
            // and adds one full copy of artifacts + links to the indexing peak
            // heap. Direct assignment keeps the immutable references in place.
            artifacts = roleAssignment.artifacts();
            links = roleAssignment.links();
            globalDiagnostics.addAll(roleAssignment.diagnostics());
            roleAssignment.diagnosticsByProducer().forEach((producer, diagnostics) -> {
                PluginStatusBuilder builder = buildersByPluginId.get(producer);
                if (builder != null) {
                    builder.addDiagnostics(diagnostics);
                }
            });

            // A project can legitimately contain the same artifact id more than once, for ANY
            // kind, when the same name occurs in different modules or paths (e.g. a test-support
            // class copied per module yields two java.class:<fqn> artifacts; two Spring beans
            // share an id across config files). Ids must be unique for both the Lucene index and
            // the CSR graph snapshot (InMemoryGraphSnapshot enforces this and would otherwise
            // abort the whole index). Deduplicate here — first occurrence wins, mirroring the
            // snapshot's link dedup — and COMPACT the duplicates by merging their evidence into
            // the retained artifact, so a collision degrades to a sampled diagnostic with no lost
            // source location instead of a fatal failure. The snapshot keeps its strict invariant
            // as defense-in-depth (a firing there now signals a coordinator regression).
            // Feature 122 (FR-012, D7): the FIRST plugin that exposes a version-conflict plan owns the cross-id
            // band-conflict resolution mechanism. Core never names jpa-*; the plan supplies sentinel/code/ids.
            java.util.Optional<io.effective.retrieval.core.api.version.VersionConflictPlan> conflictPlan =
                    plugins.stream().map(RetrievalPlugin::versionConflictPlan)
                            .flatMap(java.util.Optional::stream).findFirst();
            // Feature 157 (FR-001): capture the RAW per-file artifacts (PRE-dedup) for the fact cache, so a
            // reloaded unchanged file contributes its raw artifacts to the next run's union and dedup runs
            // over the full raw union — identical to a full rebuild (a file whose only artifact is dedup-
            // merged into ANOTHER file's survivor must still cache its raw contribution, else reload drops it).
            List<Artifact> rawArtifacts = List.copyOf(artifacts);
            // Feature 348: a placeholder that names something this repository DOES declare is removed
            // HERE — after the raw per-file union is captured for the fact cache, so a reload still
            // reproduces what a full extraction produces and the two paths keep agreeing, and before
            // the snapshot, so the graph never carries it. Producers gate their own edges on the same
            // rule, so nothing mints toward a record this drops.
            artifacts = deduplicateArtifactsById(
                    io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing
                            .dropShadowedPlaceholders(artifacts),
                    globalDiagnostics, globalDiagnosticSummaries, generationId,
                    frameworkSelectionStore, conflictPlan, CrossFileAggregateAssembly.aggregateKinds(plugins));

            // Feature 101: emit operator-declared manual links AFTER dedup (so from/to resolve against the
            // FINAL artifact-id set and a validated link can never become a dangling System.err drop) and
            // BEFORE the snapshot build + linkTypeCounts so manual links land in BOTH the graph and the
            // manifest counts. `links` is immutable here (RoleAssignmentService wraps with List.copyOf), so
            // copy it into a mutable list and REASSIGN before the snapshot build / count below.
            links = emitManualLinks(profile, artifacts, links, generationId, globalDiagnostics);
        return new LinkExtraction(artifacts, links, excludedFileReads, priorKeyIndex, cachedBoundedLinkTypes,
                closureFiles, freshConsultedKeysByFile, boundedLinkTypesThisRun, rawArtifacts);
    }

    /**
     * Phase 6 of {@link #doIndex} — commit the artifact union to Lucene, incrementally on the
     * incremental path (evict + changed write-set) or as a direct full rebuild otherwise.
     *
     * <p>Feature 331: extracted unchanged. See {@code evidence/sabotage/README.md} — the Lucene
     * directory is the ONE index output this feature's identity gate does not compare, and sabotage
     * S4 demonstrated that a divergence between what this phase writes and what
     * {@link #saveSnapshot} records passes the gate silently. The mitigation is structural and
     * lives here: this phase and the snapshot save must read the SAME values.
     */
    private CanonicalGraph commitToLucene(Path projectRoot, RunSetup setup, PhaseClock clock,
            ChangeDetector.ChangeSet changeSet, Map<String, FileFactCache.FileFactEntry> cachedEntries,
            Map<String, String> priorFingerprints, boolean incremental, List<Artifact> artifacts,
            List<Link> links, List<Diagnostic> globalDiagnostics, String generationId) {
        ProjectProfile profile = setup.profile();
            clock.commitStartNanos = System.nanoTime();
            // Feature 351 (RC-004): the full-rebuild branch is the sanctioned way to CHANGE the
            // tokenization mode, so it must not be blocked by a guard reading the stamp of the index
            // it is about to replace. `configure` keeps that guard for every other caller; the
            // rebuild branch takes the one-check-wide exemption. The incremental branch deliberately
            // keeps `configure`: a mode change can never be applied incrementally, because writing
            // new-mode terms into an old-mode index is corrupt, and the plan never chooses
            // incremental for a moved fingerprint anyway (ProfileInputHash includes the mode).
            if (incremental) {
                artifactSearch.configure(profile, globalDiagnostics::add);
                // Feature 157 (T016/FR-006/FR-019): the persistent incremental Lucene path. Evict ids the
                // changed files no longer produce (diffed from the cache's prior artifactIds vs the final
                // id set), commit a new generation, repoint the served directory at the committed FSDirectory.
                Set<String> finalIds = artifacts.stream().map(Artifact::id)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                List<String> evictedIds = evictedIds(changeSet, cachedEntries, finalIds);
                // Feature 165 (T016/FR-001/FR-002/FR-007): pass ONLY the CHANGED WRITE-SET (not the full
                // post-dedup union) to applyIncremental. The changed write-set is a CONTENT-FINGERPRINT diff:
                // a final artifact is re-written iff its id is new (no prior fingerprint) OR its content
                // fingerprint differs from the prior committed fingerprint — complete by construction (it
                // compares actual final content), so it catches dedup survivors, evidence-cap-hidden
                // convergence, and cross-file content changes that a provenance/source-path set would MISS
                // (FR-002a). Conservative full-union fallback when prior fingerprints are unavailable (FR-007):
                // first post-feature run / a cache without the field → re-write the full union (today's
                // behavior), never a partial index.
                List<Artifact> changedWriteSet;
                if (priorFingerprints.isEmpty()) {
                    changedWriteSet = artifacts;
                } else {
                    changedWriteSet = new ArrayList<>();
                    for (Artifact artifact : artifacts) {
                        String prior = priorFingerprints.get(artifact.id());
                        if (prior == null || !prior.equals(ArtifactContentFingerprint.of(artifact))) {
                            changedWriteSet.add(artifact);
                        }
                    }
                }
                Set<String> writtenIds = artifactSearch.applyIncremental(workspacePath(projectRoot),
                        evictedIds, changedWriteSet, generationId);
                // FR-009: surface the written-document set size (a bounded, deterministic test/diagnostic
                // signal) so a test can assert only the changed/evicted documents were re-written, not the
                // whole corpus. The exact set is asserted in tests via the applyIncremental return seam.
                globalDiagnostics.add(incrementalDiagnostic(IndexDiagnosticCodes.INCREMENTAL_REINDEX,
                        "Incremental Lucene commit re-wrote " + writtenIds.size() + " document(s) of "
                                + artifacts.size() + " (changed write-set + adds), evicted " + evictedIds.size()
                                + ".",
                        generationId, Map.of("written", writtenIds.size(), "corpus", artifacts.size(),
                                "evicted", evictedIds.size())));
            } else {
                // Feature 351 (final review I1): the mode is adopted BEFORE the rebuild, because the
                // rebuild must WRITE new-mode terms. If the rebuild then throws -- an OOM on a
                // corpus-scale build is the realistic case -- the instance would be left with
                // new-mode analyzers over the old-mode index it is still serving, permanently, and
                // applyTokenizationMode's `mode == currentTokenizationMode` short-circuit means a
                // later configure() with that same mode would skip validation and never re-detect it.
                // The window this feature documents is bounded by the SWAP; without this restore it
                // would be bounded by nothing.
                var priorMode = artifactSearch.servedTokenizationModeEnum();
                artifactSearch.configureForFullRebuild(profile, globalDiagnostics::add);
                // Full rebuild (feature 270): build the index DIRECTLY into the on-disk temp FSDirectory
                // (one fromArtifact pass, bounded writer RAM buffer) and atomic-swap it into place — no
                // in-memory whole-index copy and no save()-time storedDocuments() re-materialization /
                // second analysis pass, so index-time heap no longer scales with corpus size. Reuses the
                // 157 atomic-swap + 196 repoint seams; persisted output stays parity-equal (fromArtifact
                // is now the single source of truth, == applyIncremental's persist path).
                try {
                    artifactSearch.indexFullRebuildToWorkspace(workspacePath(projectRoot), artifacts, generationId);
                } catch (RuntimeException | Error rebuildFailure) {
                    // Put the analyzers back over the index that is still being served. Without this
                    // the instance keeps NEW-mode analyzers over an OLD-mode index for the rest of its
                    // life, which is the disagreeing-vocabulary state this whole feature exists to
                    // remove. Error is caught too because OutOfMemoryError is the realistic trigger on
                    // a corpus-scale rebuild -- and it is RETHROWN unchanged: this restores state, it
                    // does not swallow the failure or convert it into a successful index run.
                    try {
                        artifactSearch.restoreServingTokenizationMode(priorMode);
                    } catch (RuntimeException | Error restoreFailure) {
                        // Never let the restore replace the operator's actual failure. Analyzer
                        // construction under an OutOfMemoryError -- the very trigger this catch exists
                        // for -- can itself throw, and a bare rethrow order would surface the secondary
                        // exception while hiding the OOM that caused everything.
                        rebuildFailure.addSuppressed(restoreFailure);
                    }
                    throw rebuildFailure;
                }
            }

            // Feature 173 (lever a, byte-identity fix): canonicalize the snapshot input ORDER so the on-disk
            // body is byte-identical between a FULL rebuild and an INCREMENTAL run for an identical logical
            // union. The body iterates `snapshot.artifacts()` / `linksUnboundedScan()` in builder INSERTION
            // order, which (absent this sort) follows the union-assembly arrival order — and incremental
            // assembles the union (reloaded-from-cache then freshly-extracted) in a DIFFERENT order than a full
            // rebuild's per-plugin extraction. Sorting by a TOTAL deterministic key here (artifacts by id;
            // links by CanonicalLinkOrder, total over every link component since feature 462) makes the body order a pure function of
            // the union CONTENT, so: (1) full body bytes == incremental body bytes for an identical union
            // (FR-X3/FR-A3 byte-identity, reproducible 094 export), and (2) the same canonical order feeds the
            // signature fold below, so a union-unchanged FIRST incremental-after-full MATCHES the full-rebuild
            // signature and reuses the body. The link sort puts dedup-key duplicates in a fixed relative order
            // in BOTH paths, so the in-builder pairwise Link.merge runs identically → byte-identical survivors.
            List<Artifact> canonicalArtifacts = canonicalArtifactOrder(artifacts);
            List<Link> canonicalLinks = canonicalLinkOrder(links);

            GraphSnapshot snapshot = graphSnapshotStore.build(generationId, generationId,
                    canonicalArtifacts, canonicalLinks);

            // Feature 173 (lever a, T013 / FR-A1/A2/A3/A5): compute this run's snapshot-body digest from the
            // FINAL union (canonical serialized-byte signatures, generationId excluded). If this is an
            // incremental run, lever a is enabled, and the digest equals the prior persisted digest, take the
            // body-skip save path (re-stamp ONLY the header generation, reuse the prior body bytes); else a
            // full save. Conservative full save on any uncertainty (no prior digest / lever off / changed).
            // FR-A6: snapshotBuildSave is timed separately from the Lucene commit.
        return new CanonicalGraph(canonicalArtifacts, canonicalLinks, snapshot);
    }

    /**
     * Feature 331 — the canonically-ordered union and the snapshot built from it.
     *
     * <p>These three travel together ON PURPOSE. The Lucene commit and the snapshot save must read
     * the SAME values: the Lucene directory is the one index output the identity gate does not
     * compare, and its exclusion is justified only by it being a pure function of these. Sabotage
     * S4 showed a divergence between the two passes the gate silently — so keeping them in one
     * carrier, produced once, is the structural mitigation rather than a convention.
     */
    private record CanonicalGraph(
            List<Artifact> canonicalArtifacts,
            List<Link> canonicalLinks,
            GraphSnapshot snapshot) {
    }

    /** Feature 331 — what {@link #saveSnapshot} produces for the manifest and the fact cache. */
    private record SnapshotSave(String committedSnapshotSignature, boolean snapshotBodyReusable,
            boolean snapshotBodyReSerialized) {
    }

    /**
     * Phase 7 of {@link #doIndex} — persist the graph snapshot, reusing the prior body bytes when
     * the feature-173 lever-a signature proves the union is unchanged.
     *
     * <p>Feature 331: reads the SAME {@link CanonicalGraph} the Lucene commit consumed — see that
     * record's note and {@code evidence/sabotage/README.md}.
     */
    private SnapshotSave saveSnapshot(Path projectRoot, RunSetup setup, PhaseClock clock,
            CanonicalGraph canonicalGraph, Optional<FileFactCache.CacheContents> cache,
            boolean incremental, List<Diagnostic> globalDiagnostics, String generationId) {
        List<Artifact> canonicalArtifacts = canonicalGraph.canonicalArtifacts();
        List<Link> canonicalLinks = canonicalGraph.canonicalLinks();
        GraphSnapshot snapshot = canonicalGraph.snapshot();
            clock.snapshotStartNanos = System.nanoTime();
            // The signature folds the SAME canonical order the body serializes (canonicalArtifacts /
            // canonicalLinks), so signature-match ⟺ identical sorted union ⟺ byte-identical body — order is
            // removed from BOTH sides, so reuse engages on the first union-unchanged incremental while never
            // matching on a stale body.
            String committedSnapshotSignature = SnapshotSignature.digest(canonicalArtifacts, canonicalLinks);
            String priorSnapshotSignature = cache
                    .map(FileFactCache.CacheContents::committedSnapshotSignature).orElse("");
            boolean snapshotBodyReusable = leverASnapshotBodyReuseEnabled
                    && incremental
                    && !priorSnapshotSignature.isEmpty()
                    && priorSnapshotSignature.equals(committedSnapshotSignature);
            boolean snapshotBodyReSerialized;
            if (snapshotBodyReusable) {
                boolean reused = graphSnapshotStore.saveReusingBody(graphSnapshotPath(projectRoot), snapshot);
                // reused==false ⇒ no warm in-memory body buffer (cold/fresh JVM) ⇒ a full canonical
                // re-serialize ran (correctness-safe, no SC-001 win this run).
                snapshotBodyReSerialized = !reused;
            } else {
                graphSnapshotStore.save(graphSnapshotPath(projectRoot), snapshot);
                snapshotBodyReSerialized = true;
            }
            clock.snapshotBuildSaveMillis = (System.nanoTime() - clock.snapshotStartNanos) / 1_000_000L;
        return new SnapshotSave(committedSnapshotSignature, snapshotBodyReusable,
                snapshotBodyReSerialized);
    }

    /**
     * Feature 331 — what {@link #planPluginSkips} produces.
     *
     * <p>{@code skippedPlugins} is the feature-164 decision set: the prior extraction snapshots that
     * may be replayed instead of re-running an intrinsically cross-file plugin whose type domain saw
     * no change this run.
     */
    private record PluginSkipPlan(
            Map<String, FileFactCache.PluginExtractionSnapshot> priorSnapshots,
            Set<String> changedOrDeleted,
            Map<String, FileFactCache.PluginExtractionSnapshot> skippedPlugins) {
    }

    /**
     * Phase 4a of {@link #doIndex} — record how this run was routed (157 incremental / fallback
     * diagnostics) and decide which non-per-file-safe plugins can replay a prior extraction snapshot
     * instead of re-running (164).
     *
     * <p>Feature 331: extracted unchanged. Sits between the NOOP early return and artifact
     * extraction because the skip set gates the extractor loop.
     */
    private PluginSkipPlan planPluginSkips(RunSetup setup, ChangeDetector.ChangeSet changeSet,
            IncrementalIndexingPlan plan, Optional<FileFactCache.CacheContents> cache,
            FileFactCache.LoadSeam cacheLoadSeam, boolean incremental,
            List<Diagnostic> globalDiagnostics, String generationId) {
        ProjectProfile profile = setup.profile();
        List<PluginStatusBuilder> builders = setup.builders();
        Set<String> safeProducers = setup.safeProducers();
            if (incremental) {
                globalDiagnostics.add(incrementalDiagnostic(IndexDiagnosticCodes.INCREMENTAL_REINDEX,
                        "Incremental re-index: " + changeSet.modified().size() + " file(s) modified, "
                                + changeSet.unchanged().size() + " unchanged file(s) reloaded from cache.",
                        generationId, Map.of("modified", changeSet.modified().size(),
                                "unchanged", changeSet.unchanged().size())));
                // Feature 173 (lever b, Seam B / FR-X4): expose how eagerly the cache load materialized
                // per-file entries (bounded by the change + safe-owned reload set, NOT the corpus).
                globalDiagnostics.add(incrementalDiagnostic(IndexDiagnosticCodes.INCREMENTAL_REINDEX,
                        "Fact-cache load materialized " + cacheLoadSeam.materializedEntryCount
                                + " entry(ies), skipped " + cacheLoadSeam.skippedEntryCount + ".",
                        generationId, Map.of(
                                "materializedEntryCount", cacheLoadSeam.materializedEntryCount,
                                "skippedEntryCount", cacheLoadSeam.skippedEntryCount,
                                "treeBuildAvoided", cacheLoadSeam.treeBuildAvoided)));
            } else {
                globalDiagnostics.add(incrementalDiagnostic(IndexDiagnosticCodes.INCREMENTAL_FALLBACK,
                        "Re-index fell back to a full rebuild: " + plan.fallbackReason() + ".",
                        generationId, Map.of("reason", plan.fallbackReason(),
                                "added", changeSet.added().size(), "modified", changeSet.modified().size(),
                                "deleted", changeSet.deleted().size(), "unchanged", changeSet.unchanged().size())));
            }
            // Feature 164 (FR-001/FR-002/FR-007/FR-013): per UNSAFE plugin, decide whether to SKIP full
            // artifact re-extraction and reuse its complete prior-run artifact snapshot. skipEligible =
            // incremental ∧ unsafe ∧ type-domain-determinable ∧ NO owned file changed ∧ a prior snapshot
            // exists. CRITICAL (plan-critique C1): the owned-change set is added ∪ modified ∪ DELETED — NOT
            // changeSet.changedFiles() (added∪modified only); a deleted in-domain file would otherwise be
            // invisible → wrong skip → phantom artifacts. Conservative fallback (full re-extract) on any
            // undeterminable type domain (FR-013) or missing snapshot (first run / cache invalid).
            Map<String, FileFactCache.PluginExtractionSnapshot> priorSnapshots = cache
                    .map(FileFactCache.CacheContents::unsafePluginSnapshots).orElseGet(Map::of);
            Set<String> changedOrDeleted = new LinkedHashSet<>();
            changedOrDeleted.addAll(changeSet.added());
            changedOrDeleted.addAll(changeSet.modified());
            changedOrDeleted.addAll(changeSet.deleted());
            Map<String, FileFactCache.PluginExtractionSnapshot> skippedPlugins = new LinkedHashMap<>();
            if (incremental) {
                for (PluginStatusBuilder builder : builders) {
                    String pluginId = builder.pluginId();
                    if (safeProducers.contains(pluginId) || projectInputs(builder)) {
                        continue;
                    }
                    Optional<FileSelector> typeDomain = PluginTypeDomain.resolve(
                            builder.plugin().descriptor(), profile, pluginId);
                    int ownedChange = 0;
                    if (typeDomain.isPresent()) {
                        FileSelector domain = typeDomain.get();
                        for (String changed : changedOrDeleted) {
                            if (domain.accepts(changed)) {
                                ownedChange++;
                            }
                        }
                    }
                    FileFactCache.PluginExtractionSnapshot prior = priorSnapshots.get(pluginId);
                    // Feature 517 (FR-011): a plugin whose last generation read another project file is never
                    // reused from its type-domain snapshot: the domain cannot see the file its value came from.
                    boolean crossFile = setup.crossFileProducerIds().contains(pluginId);
                    boolean skipEligible = typeDomain.isPresent() && ownedChange == 0 && prior != null && !crossFile;
                    if (skipEligible) {
                        skippedPlugins.put(pluginId, prior);
                    } else {
                        // FR-009 companion: the unsafe plugin re-extracted on this incremental run (a file in
                        // its type domain changed, or its type domain is undeterminable → conservative full
                        // re-extract). Emitted into the plugin's status so skip-vs-re-extract is per-plugin.
                        Diagnostic reextracted = incrementalDiagnostic(
                                IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTED,
                                "Unsafe plugin " + pluginId + (crossFile
                                        ? " re-extracted (its last generation read other project files)."
                                        : " re-extracted (no reusable snapshot or an in-domain file changed)."),
                                generationId, Map.of("pluginId", pluginId, "ownedChangeCount", ownedChange));
                        builder.addDiagnostics(List.of(reextracted));
                        globalDiagnostics.add(reextracted);
                    }
                }
            }
        return new PluginSkipPlan(priorSnapshots, changedOrDeleted, skippedPlugins);
    }

    /**
     * Phase 8 of {@link #doIndex} — persist everything the NEXT run depends on: the feature-173 seam
     * diagnostics, the fact cache (resolution keys, bounded link types, unsafe-plugin snapshots,
     * committed content fingerprints), and clustering.
     *
     * <p>Feature 331, D7: this is ONE unit on purpose. {@code clusteringEnabled} is consulted
     * TWICE — once to run clustering and again AFTER {@code writeFactCache} to clean stale cluster
     * artifacts — so any boundary drawn between them interleaves the two halves of one conditional
     * concern and strands four locals in the orchestrator. D1's original {@code clusterAndSummarise}
     * row assumed a single earlier region and was refuted by an attempted extraction.
     */
    private CoverageCensusProjector.WalkInventory persistRunState(Path projectRoot, RunSetup setup,
            PhaseClock clock,
            LinkExtraction linkExtraction, SnapshotSave snapshotSave, GraphSnapshot snapshot,
            ChangeDetector.ChangeSet changeSet, Optional<FileFactCache.CacheContents> cache,
            PluginSkipPlan skipPlan, boolean incremental, boolean snapshotBodyReSerialized,
            List<Artifact> artifacts, List<Link> links,
            Map<String, List<Diagnostic>> extractionDiagnosticsByPlugin, Set<String> crossFileProducerIds,
            List<Diagnostic> globalDiagnostics, String generationId, boolean degradedExtraction) {
        ProjectProfile profile = setup.profile();
        List<PluginStatusBuilder> builders = setup.builders();
        Set<String> safeProducers = setup.safeProducers();
        long factCacheLoadMillis = clock.factCacheLoadMillis;
        long snapshotBuildSaveMillis = clock.snapshotBuildSaveMillis;
        FileSelector fileSelector = setup.fileSelector();
        Predicate<String> secretSkip = setup.secretSkip();
        String profileInputHash = setup.profileInputHash();
        List<String> activePluginIds = setup.activePluginIds();
        ResolutionKeyIndex priorKeyIndex = linkExtraction.priorKeyIndex();
        List<String> cachedBoundedLinkTypes = linkExtraction.cachedBoundedLinkTypes();
        Set<String> closureFiles = linkExtraction.closureFiles();
        Map<String, Set<String>> freshConsultedKeysByFile = linkExtraction.freshConsultedKeysByFile();
        Set<String> boundedLinkTypesThisRun = linkExtraction.boundedLinkTypesThisRun();
        List<Artifact> rawArtifacts = linkExtraction.rawArtifacts();
        String committedSnapshotSignature = snapshotSave.committedSnapshotSignature();
        Map<String, FileFactCache.PluginExtractionSnapshot> skippedPlugins = skipPlan.skippedPlugins();
            // Feature 173 (Seam A, FR-X4): a structured, deterministic diagnostic exposing the lever-a
            // decision (body re-serialized vs reused; the header is ALWAYS re-stamped on a real reindex).
            if (incremental) {
                globalDiagnostics.add(incrementalDiagnostic(IndexDiagnosticCodes.INCREMENTAL_REINDEX,
                        "Snapshot write: body " + (snapshotBodyReSerialized ? "re-serialized" : "reused")
                                + ", header re-stamped to " + generationId + ".",
                        generationId, Map.of(
                                "snapshotBodyReSerialized", snapshotBodyReSerialized,
                                "reSerializedArtifactCount", snapshotBodyReSerialized ? artifacts.size() : 0,
                                "headerReStamped", true)));
            }

            // Feature 157 (FR-016/SC-004, T-5 component split): record the incremental components SEPARATELY.
            // Feature 173 (FR-A6): the combined luceneCommitPlusSnapshot span is SPLIT into luceneCommit +
            // snapshotBuildSave (SC-001 basis) + factCacheLoad (SC-002 basis). Logged at INFO for the latency
            // benchmark to harvest; each is its own absolute number.
            if (incremental) {
                long reExtractionMillis = (clock.linkStartNanos - clock.extractionStartNanos) / 1_000_000L;
                long reLinkAllMillis = (clock.commitStartNanos - clock.linkStartNanos) / 1_000_000L;
                long luceneCommitMillis = (clock.snapshotStartNanos - clock.commitStartNanos) / 1_000_000L;
                long factCacheLoadMs = factCacheLoadMillis;
                long snapshotBuildSaveMs = snapshotBuildSaveMillis;
                INCREMENTAL_TIMING_LOG.info(() -> "157 incremental component split (ms): reExtractionSkipped="
                        + reExtractionMillis + " reLinkAll=" + reLinkAllMillis
                        + " luceneCommit=" + luceneCommitMillis
                        + " snapshotBuildSave=" + snapshotBuildSaveMs
                        + " factCacheLoad=" + factCacheLoadMs);
            }

            // Feature 163 (FR-005): the persisted resolution-key reverse index. On a full re-link-all pass
            // every file is re-parsed → use the fresh per-file captures wholesale. On a BOUNDED incremental
            // run only closure files were re-parsed → MERGE: closure files take fresh keys, non-closure files
            // KEEP their prior keys (reconstructed from the prior persisted index), so the index stays complete
            // by construction for the next run.
            //
            // Feature 332 (ROADMAP #151): boundedLinkTypes is now VESTIGIAL and NON-AUTHORITATIVE. It is
            // still written so no cache-format change ships inside a P1 bugfix, but NOTHING READS IT —
            // the reload filter takes the extractor's DECLARED ownership set instead. Do not re-wire it
            // back into that filter as a "safety" union: deriving ownership from run history is exactly
            // the defect this feature removed. Its removal is a filed successor row.
            Map<String, Set<String>> mergedConsultedKeysByFile = mergeResolutionKeys(priorKeyIndex,
                    freshConsultedKeysByFile, closureFiles);
            Set<String> persistedBoundedLinkTypes = new java.util.TreeSet<>(cachedBoundedLinkTypes);
            persistedBoundedLinkTypes.addAll(boundedLinkTypesThisRun);

            // Feature 164 (FR-002/FR-004/FR-012): build the per-plugin complete-artifact snapshot for each
            // UNSAFE plugin with a determinable type domain, from rawArtifacts (the post-role, PRE-dedup union
            // captured above) grouped by Artifact.producer(). Pre-dedup is the completeness hinge — it carries
            // logical-name (no-on-disk-file) artifacts AND artifacts a full rebuild would dedup-merge away. The
            // skipped plugins' artifacts are present in rawArtifacts (they were added to the union above), so a
            // consecutive skip re-persists a byte-stable snapshot. Diagnostics from the extraction capture.
            Map<String, FileFactCache.PluginExtractionSnapshot> unsafePluginSnapshots =
                    buildUnsafePluginSnapshots(builders, safeProducers, profile, rawArtifacts,
                            extractionDiagnosticsByPlugin);

            // Feature 157 (FR-001/FR-004): BOTH paths write the fact cache (else the next run can never go
            // incremental) + (163) the resolution-key reverse index + bounded
            // link types. Built from the FINAL post-dedup artifacts + emitted links, attributed to files by
            // primary-evidence source path.
            // Feature 165 (T017/FR-002): compute the per-id committed content fingerprints from the FINAL
            // post-dedup `artifacts` union (the same set passed to applyIncremental/index above), so a
            // survivor's fingerprint reflects its merged/capped evidence + duplicateOccurrenceCount. Written
            // EVERY run (both paths) so a full rebuild seeds the next incremental's diff. Sorted (TreeMap) for
            // deterministic persisted bytes (matching the snapshot/cache determinism contract).
            Map<String, String> committedContentFingerprints = new java.util.TreeMap<>();
            for (Artifact artifact : artifacts) {
                committedContentFingerprints.put(artifact.id(), ArtifactContentFingerprint.of(artifact));
            }
            // Clustering is opt-in; resolve pluginSettings.clustering.enabled from the profile.
            // Disabled runs durably retire any previously committed cluster history.
            boolean clusteringEnabled = clusteringEnabled(profile.pluginSettings());
            // Feature 173 (rider c, T028 / FR-C1/C2/C4): compute the new clustering-projection signature
            // (over the FINAL post-penalty/post-prune weighted owned-kind adjacency Leiden consumes) and
            // decide whether to SKIP re-clustering and reuse the prior cluster snapshot + lineage. Computed
            // here (before writeFactCache) so the signature is persisted alongside the cache for the next run.
            ClusteringRuntimeOverrides clusteringOverrides = null;
            String clusteringProjectionSignature = "";
            boolean clusteringSkipped = false;
            if (clusteringEnabled) {
                // Feature 159: resolve the full clustering-settings bundle per index (mirrors the 081
                // orphan-drop resolver). Null override fields = keep the step's base config value; the
                // step folds these onto its base ClusteringConfig via with* in one place.
                Map<String, Object> clusteringSettings = profile.pluginSettings();
                boolean dropOrphans = dropUnclusteredOrphans(clusteringSettings, generationId,
                        globalDiagnostics::add);
                clusteringOverrides = new ClusteringRuntimeOverrides(
                        clusteringAlgorithm(clusteringSettings, generationId, globalDiagnostics::add),
                        clusteringGamma(clusteringSettings, generationId, globalDiagnostics::add),
                        clusteringLeidenMaxIterations(clusteringSettings, generationId, globalDiagnostics::add),
                        clusteringLeidenSeed(clusteringSettings, generationId, globalDiagnostics::add),
                        dropOrphans);
                clusteringProjectionSignature = clusterStep
                        .projectionSignature(snapshot, clusteringOverrides).orElse("");
                // Only the committed cluster state can authorize reuse; a cache written before a
                // failed cluster publication does not prove those clusters match the current projection.
                clusteringSkipped = leverCClusterProjectionReuseEnabled
                        && incremental
                        && ClusterIndexingLifecycle.canReuse(workspacePath(projectRoot),
                                clusteringProjectionSignature, manifestStore.load(manifestPath(projectRoot)));
            }

            // Feature 345 (T036/T037): the coverage census RIDES this walk. Returned rather than
            // projected here so the census is built where the manifest is, over the FINAL post-dedup
            // artifacts and the same pluginStatuses list the manifest persists (FR-036).
            CoverageCensusProjector.WalkInventory walkInventory = verifyLateInputs(projectRoot, fileSelector,
                    secretSkip, changeSet.observedHashes(), generationId);
            if (!degradedExtraction) {
                writeFactCache(projectRoot, walkInventory.acceptedPaths(), changeSet.observedHashes(),
                    rawArtifacts, links, profileInputHash,
                    activePluginIds, mergedConsultedKeysByFile, List.copyOf(persistedBoundedLinkTypes),
                    unsafePluginSnapshots, committedContentFingerprints,
                    committedSnapshotSignature, clusteringProjectionSignature, generationId, crossFileProducerIds);
            }

            if (clusteringEnabled) {
                if (clusteringSkipped) {
                    // Feature 173 (rider c, U2): the projection is unchanged — reuse the prior cluster
                    // snapshot + lineage by BYPASSING buildAndPersist entirely (the prior on-disk cluster
                    // snapshot + lineage files are LEFT untouched, NOT regenerated). Seam C.
                    globalDiagnostics.add(incrementalDiagnostic(IndexDiagnosticCodes.INCREMENTAL_REINDEX,
                            "Clustering skipped: projection signature unchanged; prior cluster snapshot + "
                                    + "lineage reused.",
                            generationId, Map.of("clusteringSkipped", true,
                                    "projectionSignatureMatched", true)));
                } else {
                    clusterStep.buildAndPersist(snapshot, workspacePath(projectRoot), clusteringOverrides,
                            globalDiagnostics::add);
                }
            } else {
                // Disabled: remove any stale cluster snapshot from a prior enabled index so the
                // clustering read surface returns clustering.not_indexed (not stale clusters).
                ClusterIndexingLifecycle.invalidate(workspacePath(projectRoot), generationId, globalDiagnostics::add);
            }
            return walkInventory;
    }

    /**
     * Feature 331 — the run's timing marks, in one place.
     *
     * <p>Mutable and field-based on purpose. The reported spans are DIFFERENCES BETWEEN MARKS
     * (see the summary diagnostic in doIndex), so a mark must outlive the phase that takes it.
     * A tidier per-phase elapsed() would compute something different — it would exclude the
     * inter-phase gap that the current subtraction includes — and FR-008 freezes every reported
     * duration, so the subtraction is transcribed exactly as it was.
     *
     * <p>Marks not yet produced by an extracted phase are declared here anyway, so extracting
     * those phases does not force a second rewrite of this carrier.
     */
    private static final class PhaseClock {
        long startNanos;
        long cacheLoadStartNanos;
        long extractionStartNanos;
        long linkStartNanos;
        long commitStartNanos;
        long snapshotStartNanos;
        long factCacheLoadMillis;
        long snapshotBuildSaveMillis;
    }

    /**
     * Feature 331 — what {@link #loadFactCache} produces.
     *
     * <p>The cache and the load seam are REASSIGNED inside the phase by the feature-173 C2
     * re-issue path, which is why they are returned rather than read back out of a shared holder.
     */
    private record FactCacheLoad(
            Optional<FileFactCache.CacheContents> cache,
            FileFactCache.LoadSeam cacheLoadSeam,
            ChangeDetector.ChangeSet changeSet) {
    }

    /**
     * Feature 331 — what {@link #classifyChanges} produces: the incremental-vs-full decision and
     * the cache-derived inputs the later phases read.
     */
    private record ChangePlan(
            Map<String, FileFactCache.FileFactEntry> cachedEntries,
            Map<String, String> priorFingerprints,
            boolean changedFileSafeOwned,
            IncrementalIndexingPlan plan) {
    }

    /**
     * Phase 2 of {@link #doIndex} — load the prior run's fact cache and detect what changed.
     *
     * <p>Feature 331: extracted unchanged, including the feature-173 C2 belt-and-braces re-issue
     * (a streaming load that skipped a CHANGED entry's materialized artifacts is redone forcing
     * materialization of the changed files).
     */
    private FactCacheLoad loadFactCache(Path projectRoot, RunSetup setup, PhaseClock clock,
            GenerationPublication.State publication) {
        FileSelector fileSelector = setup.fileSelector();
        Predicate<String> secretSkip = setup.secretSkip();
        Set<String> safeProducers = setup.safeProducers();
            // Feature 173 (FR-A6 timing sub-span): time the fact-cache load component so SC-002 is
            // attributable (split out from the combined commit+snapshot span). Measurement-only.
            clock.cacheLoadStartNanos = System.nanoTime();
            // Feature 173 (lever b, T020 / FR-B1/B2/B4): the streaming token loader skips the
            // materializedArtifacts of UNCHANGED, no-safe-producer entries (sourced from 164 snapshots /
            // never re-added) and avoids the full readTree tree build. A changed, no-safe-producer entry is
            // always non-incremental (changedFileSafeOwned=false → full rebuild) so its skipped artifacts are
            // never consumed; the loader's force set additionally guarantees the C2 carve-out by contract.
            // Lever off OR a streaming ambiguity → the eager full load (observationally identical, FR-B2/B5).
            FileFactCache.LoadSeam preliminarySeam = new FileFactCache.LoadSeam();
            Optional<FileFactCache.CacheContents> preliminaryCache = !publication.attributionEligible() ? Optional.empty()
                    : leverBStreamingCacheLoadEnabled
                    ? FileFactCache.loadStreaming(workspacePath(projectRoot), safeProducers, Set.of(),
                            preliminarySeam)
                    : FileFactCache.load(workspacePath(projectRoot));
            preliminaryCache = preliminaryCache.filter(cache ->
                    publication.generation().equals(cache.header().ownerGenerationId()));
            Map<String, FileFactCache.FileFactEntry> preliminaryEntries = preliminaryCache
                    .map(FileFactCache.CacheContents::entries).orElseGet(Map::of);
            ChangeDetector.ChangeSet changeSet = ChangeDetector.detect(projectRoot, fileSelector, secretSkip,
                    preliminaryEntries, inputAccess);
            // Feature 173 (C2 / FR-X5, belt-and-braces): the streaming load above used an EMPTY
            // forceMaterializeFiles set because the changed-file set is only known AFTER change detection
            // (detection reads the cache's contentHashes, not the heavy materializedArtifacts). The single-file
            // -modify precondition makes a skipped CHANGED entry impossible TODAY (a changed, no-safe-producer
            // file always falls back to a full rebuild, never consuming its skipped artifacts). To make the C2
            // carve-out STRUCTURAL for future multi-file incremental work — computeBoundedRelinkClosure reads
            // each changed file's materializedArtifacts (~line 1741) — re-issue the streaming load forcing
            // materialization of the changed files IFF any changed file's materialized array was actually
            // skipped (precise, cheap detection: a skipped entry has empty materializedArtifacts but non-empty
            // artifactIds). Near-zero cost: changed files are few and the reload fires only on the otherwise-
            // impossible skipped-changed path. The first pass otherwise stands (observationally identical).
            FileFactCache.LoadSeam cacheLoadSeam = preliminarySeam;
            Optional<FileFactCache.CacheContents> cache = preliminaryCache;
            if (publication.reusable() && preliminarySeam.streamingLoadUsed && preliminaryCache.isPresent()) {
                boolean anyChangedSkipped = changeSet.changedFiles().stream().anyMatch(file -> {
                    FileFactCache.FileFactEntry e = preliminaryEntries.get(file);
                    return e != null && e.materializedArtifacts().isEmpty() && !e.artifactIds().isEmpty();
                });
                if (anyChangedSkipped) {
                    FileFactCache.LoadSeam forcedSeam = new FileFactCache.LoadSeam();
                    Optional<FileFactCache.CacheContents> forced = FileFactCache.loadStreaming(
                            workspacePath(projectRoot), safeProducers, changeSet.changedFiles(), forcedSeam);
                    if (forced.filter(verified -> publication.generation()
                            .equals(verified.header().ownerGenerationId())).isPresent()) {
                        cache = forced;
                        cacheLoadSeam = forcedSeam;
                    }
                }
            }
            clock.factCacheLoadMillis = (System.nanoTime() - clock.cacheLoadStartNanos) / 1_000_000L;
        return new FactCacheLoad(cache, cacheLoadSeam, changeSet);
    }

    /**
     * Phase 3 of {@link #doIndex} — classify the change set against the cache header and the
     * per-file-safe rule, producing the incremental / full-rebuild / no-op decision.
     *
     * <p>Feature 331: the NOOP short-circuit deliberately stays an early return in doIndex rather
     * than moving in here as a flag. Encoding it as a flag would make "skip everything" a property
     * of every later call site instead of one statement.
     */
    private ChangePlan classifyChanges(RunSetup setup, FactCacheLoad cacheLoad, boolean force) {
        Optional<FileFactCache.CacheContents> cache = cacheLoad.cache();
        ChangeDetector.ChangeSet changeSet = cacheLoad.changeSet();
        Set<String> safeProducers = setup.safeProducers();
        String profileInputHash = setup.profileInputHash();
        List<String> activePluginIds = setup.activePluginIds();
        boolean anySafePlugin = setup.anySafePlugin();
        boolean allProducersPerFileSafe = setup.allProducersPerFileSafe();
            Map<String, FileFactCache.FileFactEntry> cachedEntries = cache
                    .map(FileFactCache.CacheContents::entries).orElseGet(Map::of);
            // Feature 165 (T016/FR-002/FR-007): the prior run's committed content fingerprints (id → hash),
            // the basis for the incremental changed-write-set diff. Absent (pre-165 cache / first run) → empty
            // map → the conservative full-union fallback below.
            Map<String, String> priorFingerprints = cache
                    .map(FileFactCache.CacheContents::committedContentFingerprints).orElseGet(Map::of);
            // Feature 162 (D2): for a single-file MODIFY, is the changed file owned by ≥1 per-file-safe
            // plugin? Derived from the prior cache entry's producerPluginIds ∩ safeProducers (the file
            // existed last run for a MODIFY). Absent entry → not safe-owned → fallback (correctness over
            // coverage). Generic (cache-derived), never file-extension hardcoded.
            boolean changedFileSafeOwned = changeSet.isSingleFileModify()
                    && changedFileSafeOwned(changeSet, cachedEntries, safeProducers);
            // Feature 174 (C1): thread the recovery force flag — force ⇒ fullRebuild("forced_recovery") short
            // circuit BEFORE any cache-header check (so re-extraction is never skipped on a forced recovery).
            IncrementalIndexingPlan plan = IncrementalIndexingPlan.decide(cache, profileInputHash,
                    activePluginIds, LUCENE_INDEX_SCHEMA_VERSION, changeSet, anySafePlugin,
                    allProducersPerFileSafe, changedFileSafeOwned, force);
        return new ChangePlan(cachedEntries, priorFingerprints, changedFileSafeOwned, plan);
    }

    /**
     * Feature 517 (FR-011, plan D4): the plugins whose previous generation read another project file are not
     * per-file safe this run. They leave the safe set before the change plan reads it, so a constant edited in
     * file B re-extracts the plugin over every file instead of reloading A's cached value; and a generation of
     * the plugin that reads no other file (recorded at {@link #writeFactCache}) returns it to the fast path.
     */
    private RunSetup narrowForCrossFileInputs(RunSetup setup, Optional<FileFactCache.CacheContents> cache,
            List<Diagnostic> globalDiagnostics, String generationId) {
        Set<String> prior = cache.map(FileFactCache.CacheContents::header)
                .map(FileFactCache.CacheHeader::crossFileProducerIds).<Set<String>>map(Set::copyOf).orElse(Set.of());
        RunSetup narrowed = setup.narrowedByCrossFileInputs(prior);
        List<String> removed = setup.safeProducers().stream()
                .filter(pluginId -> !narrowed.safeProducers().contains(pluginId)).sorted().toList();
        if (!removed.isEmpty()) {
            globalDiagnostics.add(incrementalDiagnostic(IndexDiagnosticCodes.INCREMENTAL_CROSS_FILE_INPUTS,
                    "Re-extracting " + String.join(", ", removed) + " over every file: annotation values of the "
                            + "previous generation depended on other project files.",
                    generationId, Map.of("pluginIds", removed)));
        }
        return narrowed;
    }

    /**
     * Feature 331 — the values {@link #resolveRunSetup} produces and the later phases consume.
     *
     * <p>A carrier record rather than a wide parameter list: 23 locals cross this boundary, so
     * plain extract-method would have produced a 23-argument signature — the telescoping shape
     * feature 330 has just frozen on {@code RetrievalService}, reintroduced one file over.
     *
     * <p>The mutable run ACCUMULATORS ({@code artifacts}, {@code links}, {@code globalDiagnostics},
     * {@code globalDiagnosticSummaries}, {@code excludedFileReads}) are deliberately NOT here. They
     * stay owned by {@code doIndex}, because {@code excludedFileReads} is reassigned with {@code +=}
     * and the collections are appended to by several phases; hiding them in a carrier would make
     * shared mutation look like a value.
     *
     * <p>{@code pluginFileSelectors} and {@code pluginExcludedFileReads} ARE here despite being
     * mutable maps: they are populated once by the setup phase and thereafter read, and they are
     * carried by reference exactly as before.
     */
    private record RunSetup(
            ProjectProfileResolver.ResolvedProjectProfile resolvedProfile,
            ProjectProfile profile,
            FileSelector fileSelector,
            Predicate<String> secretSkip,
            FrameworkSelectionStore frameworkSelectionStore,
            io.effective.retrieval.core.api.plugin.ParseRunState parseRunState,
            List<io.effective.retrieval.core.api.version.VersionEvidence> pomVersionEvidence,
            List<PluginStatusBuilder> builders,
            Map<String, PluginStatusBuilder> buildersByPluginId,
            Map<String, FileSelector> pluginFileSelectors,
            Map<String, Long> pluginExcludedFileReads,
            List<String> activePluginIds,
            String profileInputHash,
            Set<String> safeProducers,
            boolean anySafePlugin,
            boolean allProducersPerFileSafe,
            // Feature 517 (FR-011): the previous generation's cross-file producers (empty until narrowed).
            Set<String> crossFileProducerIds,
            // Feature 533 (T019): this run's skip collector and produced-path record, shared by every context.
            io.effective.retrieval.core.runtime.index.receipts.ReceiptTap receiptTap) {

        /** This setup with {@code crossFile} plugins no longer per-file safe (plan D4). */
        RunSetup narrowedByCrossFileInputs(Set<String> crossFile) {
            if (crossFile.isEmpty()) {
                return this;
            }
            Set<String> safe = new LinkedHashSet<>(safeProducers);
            boolean removed = safe.removeAll(crossFile);
            return new RunSetup(resolvedProfile, profile, fileSelector, secretSkip, frameworkSelectionStore,
                    parseRunState, pomVersionEvidence, builders, buildersByPluginId, pluginFileSelectors,
                    pluginExcludedFileReads, activePluginIds, profileInputHash, Set.copyOf(safe), !safe.isEmpty(),
                    allProducersPerFileSafe && !removed, Set.copyOf(crossFile), receiptTap);
        }
    }

    /**
     * Phase 1 of {@link #doIndex} — resolve everything the run needs before any file is read:
     * the profile, the file selectors, the per-run shared stores, the plugin roster and the
     * incremental-planning inputs.
     *
     * <p>Feature 331: extracted from {@code doIndex} unchanged. {@code globalDiagnostics} is a
     * parameter rather than a return value because it is an ACCUMULATOR the orchestrator owns and
     * every later phase appends to; returning a fresh list here would silently drop the resolver
     * and per-plugin validation diagnostics this phase seeds it with.
     */
    private RunSetup resolveRunSetup(Path projectRoot, String generationId,
            List<Diagnostic> globalDiagnostics) {
            List<Diagnostic> profileDiagnostics = new ArrayList<>();
            // Feature 098: read the FULL profile (pluginSettings + top-level sourceRoots/include/exclude)
            // and thread sourceRoots/include/exclude into configuredProfile so the resolver's per-kind
            // override and the FileSelector actually receive them (the old wiring hardcoded empties here).
            ProjectProfileLoader profileLoader = new ProjectProfileLoader();
            ProjectProfileLoader.LoadedProfile loaded = profileLoader.loadProfile(projectRoot, profileDiagnostics);
            ProjectProfile configuredProfile = new ProjectProfile("default", projectRoot,
                    loaded.includePatterns(), loaded.excludePatterns(), loaded.pluginSettings(),
                    loaded.manualLinks(), loaded.sourceRoots(), generationId);
            ProjectProfileResolver.ResolvedProjectProfile resolvedProfile =
                    new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(projectRoot, configuredProfile);
            ProjectProfile profile = resolvedProfile.profile();
            // Feature 098: the project-wide file selector (accept-all when no include/exclude → back-compat)
            // and the always-on secret-skip base (FR-003b), built once and installed on every context.
            // Feature 104 US2: when the operator configured NEITHER include NOR exclude (raw LoadedProfile),
            // apply the generic DEFAULT generated-dir excludes so generated/local-index output is not indexed.
            // An explicit profile (any include/exclude) DISABLES the defaults — selection becomes the
            // operator's responsibility, so a default-excluded path can be re-included.
            boolean defaultExcludesActive = GeneratedDirExcludes.defaultsActive(loaded);
            List<String> effectiveExcludes = defaultExcludesActive
                    ? DEFAULT_GENERATED_DIR_EXCLUDES
                    : profile.excludePatterns();
            FileSelector fileSelector = FileSelector.of(profile.includePatterns(), effectiveExcludes);
            Predicate<String> secretSkip = profileLoader::shouldExclude;
            // Feature 122 (D1/D2): one shared framework-version decision store for the whole run, plus the
            // generic framework-agnostic POM version-evidence pre-pass. The pre-pass is a pure mapping over the
            // pom version tuples the profile resolver already surfaced off its single Maven DOM pass — no pom is
            // parsed a second time. Both are injected on every extraction/link context below.
            FrameworkSelectionStore frameworkSelectionStore = FrameworkSelectionStore.empty();
            // Feature 241 (FR-003/SC-003, D3): ONE per-run, type-neutral parse-state holder created here and
            // injected on every extraction/link context below, so a Java source file is parsed once per run
            // across all Java-aware extractors. Core holds it opaquely (no JavaParser/ASM import); the
            // retrieval-java-parse library stores its parse cache + bytecode-fact index inside it.
            io.effective.retrieval.core.api.plugin.ParseRunState parseRunState =
                    io.effective.retrieval.core.api.plugin.ParseRunState.create();
            // Feature 241 (FR-001, D5): resolve the Maven compiler Java major ONCE from the root pom (both
            // <properties> and maven-compiler-plugin <configuration>) and stash it opaquely so the parse
            // seam's language-level resolver consumes it (MAVEN tier) without a second pom parse. Empty when
            // no compiler signal — the resolver then falls through to the running-JDK tier.
            new MavenProjectRootDetector().mavenCompilerMajor(projectRoot).ifPresent(major ->
                    parseRunState.computeIfAbsent("java-parse.maven-compiler-major", () -> major));
            List<io.effective.retrieval.core.api.version.VersionEvidence> pomVersionEvidence =
                    new PomVersionEvidenceCollector().collect(resolvedProfile.pomVersionTuples());
            globalDiagnostics.addAll(resolvedProfile.diagnostics());
            globalDiagnostics.addAll(profileDiagnostics);
            // Feature 104 US2 (FR-009): when defaults are active and a known local-index directory is present
            // at the project root, surface it (an O(1) directory probe — never a walk of the excluded tree).
            if (defaultExcludesActive) {
                generatedDirSkippedDiagnostic(projectRoot, generationId).ifPresent(globalDiagnostics::add);
            }
            // Feature 499 (FR-012): every addArtifacts site counts a declared-aggregate id once.
            Set<String> statusAggregateKinds = CrossFileAggregateAssembly.aggregateKinds(plugins);
            List<PluginStatusBuilder> builders = plugins.stream()
                    .map(plugin -> new PluginStatusBuilder(plugin, generationId, statusAggregateKinds))
                    .toList();
            Map<String, PluginStatusBuilder> buildersByPluginId = builders.stream()
                    .collect(java.util.stream.Collectors.toMap(PluginStatusBuilder::pluginId, builder -> builder,
                            (left, right) -> left, LinkedHashMap::new));
            Map<String, FileSelector> pluginFileSelectors = new LinkedHashMap<>();
            Map<String, Long> pluginExcludedFileReads = new LinkedHashMap<>();
            // Feature 122 (FR-013/014): load + validate each plugin's frameworkSupport YAML bands/support-levels
            // via FrameworkSupportLoader (the production consumer of that loader). Invalid-range / duplicate-band
            // descriptor diagnostics are surfaced into the run; the validated band metadata is retained per plugin.
            Map<String, FrameworkSupportLoader.FrameworkSupport> frameworkSupportByPlugin = new LinkedHashMap<>();
            FrameworkSupportLoader frameworkSupportLoader = new FrameworkSupportLoader();
            for (PluginStatusBuilder builder : builders) {
                List<Diagnostic> selectorDiagnostics = new ArrayList<>();
                FileSelector pluginSelector = PluginRootResolver.pluginFileSelector(
                        profile, builder.pluginId(), selectorDiagnostics::add);
                pluginFileSelectors.put(builder.pluginId(), pluginSelector);
                if (!selectorDiagnostics.isEmpty()) {
                    builder.addDiagnostics(selectorDiagnostics);
                    globalDiagnostics.addAll(selectorDiagnostics);
                }
                // Feature 100 T039/US3: validate plugin settings against declared configSchema.
                // Per-plugin isolated (FR-012): one plugin's unknown keys never suppress another.
                // Skip-when-empty-schema (FR-010) is enforced inside PluginConfigValidator.validate().
                // Validation runs only on the indexing path (C-4); introspection is purely declarative.
                Map<String, Object> rawPluginSettings = profile.pluginSettings();
                Map<String, Object> thisPluginSettings = null;
                if (rawPluginSettings != null) {
                    Object perPlugin = rawPluginSettings.get(builder.pluginId());
                    if (perPlugin instanceof Map<?, ?> m) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> typed = (Map<String, Object>) m;
                        thisPluginSettings = typed;
                    }
                }
                List<Diagnostic> validationDiagnostics = new ArrayList<>();
                PluginConfigValidator.validate(builder.pluginId(), builder.plugin().descriptor(),
                        thisPluginSettings, validationDiagnostics::add);
                if (!validationDiagnostics.isEmpty()) {
                    builder.addDiagnostics(validationDiagnostics);
                    globalDiagnostics.addAll(validationDiagnostics);
                }
                // Feature 122 (FR-013/014): consume the plugin's frameworkSupport descriptor block.
                List<Diagnostic> frameworkSupportDiagnostics = new ArrayList<>();
                FrameworkSupportLoader.FrameworkSupport support = loadFrameworkSupport(builder.plugin(),
                        builder.pluginId(), frameworkSupportLoader, frameworkSupportDiagnostics::add);
                frameworkSupportByPlugin.put(builder.pluginId(), support);
                if (!frameworkSupportDiagnostics.isEmpty()) {
                    builder.addDiagnostics(frameworkSupportDiagnostics);
                    globalDiagnostics.addAll(frameworkSupportDiagnostics);
                }
            }

            if (plugins.isEmpty()) {
                globalDiagnostics.add(diagnostic("index.no_plugins", DiagnosticSeverity.INFO,
                        "No retrieval plugins were active for this indexing run.", generationId));
            }

            // Feature 157 (FR-003/FR-009/FR-010/FR-020): decide the incremental vs full-rebuild path BEFORE
            // extraction so the changed-file selector can gate artifact extraction (D3). The profile-input
            // hash is computed from scratch over the resolved inputs (D8); the cache is loaded; the fallback
            // router classifies the change set against the cache header + per-file-safe rule.
            List<String> activePluginIds = builders.stream().map(PluginStatusBuilder::pluginId).sorted().toList();
            // Feature 490 (R7): a plugin-side built-in default is an index input the YAML need not express; each
            // plugin names its effective value through indexInputFingerprint, opaque to core.
            java.util.Map<String, String> pluginFingerprints = new java.util.TreeMap<>();
            for (RetrievalPlugin plugin : plugins) {
                pluginFingerprints.put(plugin.descriptor().id(), plugin.indexInputFingerprint(profile));
            }
            String profileInputHash = ProfileInputHash.compute(profile, effectiveExcludes, activePluginIds,
                    LUCENE_INDEX_SCHEMA_VERSION,
                    LuceneArtifactSearch.resolveTokenizationMode(profile), pluginFingerprints);
            // Feature 162 (D1/FR-002): per-file-safety is a plugin-declared CAPABILITY read GENERICALLY
            // (core names no plugin id — plugin-first modularity). safeProducers = the plugin-id set of the
            // active plugins that declare PER_FILE_SAFE; it is the key for BOTH the per-plugin extraction
            // selector (D1) and the cache reload. NOTE (feature 355): this comment used to add "filter
            // key = Artifact.producer(), which equals the plugin id for every declared plugin — asserted
            // by each guard test". That invariant was FALSE and no test asserted it; a plugin may mint
            // under a producer id that is not its own, and every such artifact was silently destroyed on
            // every incremental re-index (ROADMAP #217). The reload no longer assumes it — see
            // reloadsEveryCachedArtifact — and NonPluginProducerGuardTest is the test the old comment
            // claimed already existed.
            Set<String> safeProducers = plugins.stream()
                    .filter(p -> p.descriptor() != null && p.descriptor().capabilities() != null
                            && p.descriptor().capabilities().contains(
                                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE))
                    .map(p -> p.descriptor().id())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            boolean anySafePlugin = !safeProducers.isEmpty();
            // FR-011: the NOOP short-circuit (157 precedence) requires EVERY active producer to be per-file-
            // safe; with an intrinsically-cross-file producer active a no-change run still fully rebuilds.
            boolean allProducersPerFileSafe = !plugins.isEmpty()
                    && plugins.stream().allMatch(p -> safeProducers.contains(p.descriptor() == null
                            ? null : p.descriptor().id()));
        return new RunSetup(resolvedProfile, profile, fileSelector, secretSkip,
                frameworkSelectionStore, parseRunState, pomVersionEvidence, builders,
                buildersByPluginId, pluginFileSelectors, pluginExcludedFileReads, activePluginIds,
                profileInputHash, safeProducers, anySafePlugin, allProducersPerFileSafe, Set.of(),
                new io.effective.retrieval.core.runtime.index.receipts.ReceiptTap(projectRoot));
    }

    private static boolean projectInputs(PluginStatusBuilder builder) {
        return builder.descriptor().capabilities().contains(
                io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PROJECT_INPUTS);
    }

    private boolean pluginVersionsChanged(Path projectRoot) {
        return manifestStore.load(manifestPath(projectRoot))
                .map(prior -> !prior.matchesPluginVersions(plugins.stream().map(RetrievalPlugin::descriptor).toList()))
                .orElse(true);
    }

    /** Returns null when the caller must retry with full extraction in the same write lock. */
    private IndexRun doIndex(Path projectRoot, boolean force, boolean rebind) {
        long startNanos = System.nanoTime();
        String generationId = generationId();
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        List<Diagnostic> globalDiagnostics = new ArrayList<>();
        List<DiagnosticSummary> globalDiagnosticSummaries = new ArrayList<>();
        long excludedFileReads = 0;

        RunSetup resolvedSetup = resolveRunSetup(projectRoot, generationId, globalDiagnostics);
        // Local aliases for the setup values the phases below read. Deliberate: aliasing leaves
        // every downstream reference in this method byte-identical to the pre-extraction source,
        // so the extraction cannot change behaviour by mis-editing a use site.
        ProjectProfile profile = resolvedSetup.profile();
        List<io.effective.retrieval.core.api.version.VersionEvidence> pomVersionEvidence =
                resolvedSetup.pomVersionEvidence();
        PhaseClock clock = new PhaseClock();
        clock.startNanos = startNanos;
        GenerationPublication.State publication = GenerationPublication.inspect(projectRoot);
        Path workspace = workspacePath(projectRoot);
        GenerationPublication.Receipt checking = GenerationPublication.beginChecking(workspace, publication);
        FactCacheLoad observed = loadFactCache(projectRoot, resolvedSetup, clock, publication);
        Optional<FileFactCache.CacheContents> attribution = observed.cache();
        FactCacheLoad cacheLoad = publication.reusable() ? observed
                : new FactCacheLoad(Optional.empty(), new FileFactCache.LoadSeam(), observed.changeSet());
        Optional<FileFactCache.CacheContents> cache = cacheLoad.cache();
        ChangeDetector.ChangeSet changeSet = cacheLoad.changeSet();
        long factCacheLoadMillis = clock.factCacheLoadMillis;

        // Feature 517 (FR-011): per-file safety is per generation. The streaming load above used the declared
        // safe set, which can only materialize MORE of the cache than the narrowed set needs (conservative).
        RunSetup setup = narrowForCrossFileInputs(resolvedSetup, cache, globalDiagnostics, generationId);
        ChangePlan changePlan = classifyChanges(setup, cacheLoad, force);
        Map<String, FileFactCache.FileFactEntry> cachedEntries = changePlan.cachedEntries();
        IncrementalIndexingPlan plan = changePlan.plan();
        if (rebind) {
            plan = IncrementalIndexingPlan.fullRebuild("artifact_rebind", changeSet);
        } else if (!force && cache.isEmpty() && publication.priorGeneration() != null
                && !publication.degradedExtraction()) {
            plan = IncrementalIndexingPlan.fullRebuild("unverified_generation_cache", changeSet);
        } else if (plan.decision() != IncrementalIndexingPlan.Decision.FULL_REBUILD
                && pluginVersionsChanged(projectRoot)) {
            plan = IncrementalIndexingPlan.fullRebuild("plugin_version_changed", changeSet);
        }
        // Feature 449 (IDX-13): the previous run kept a failed link extractor's links as last-known-good;
        // they are unverified. Retry from source even when no byte changed (pre-empts NOOP), via a full
        // rebuild: the bounded lane cannot retry the failed scope (the edited owner falls outside the next
        // closure). A plan that is already a full rebuild (force included) keeps its own reason.
        if (plan.decision() != IncrementalIndexingPlan.Decision.FULL_REBUILD
                && retainsFailedLinks(manifestStore.load(manifestPath(projectRoot))
                        .map(IndexingManifest::diagnostics).orElse(List.of()))) {
            plan = IncrementalIndexingPlan.fullRebuild("prior_link_extractor_failure", changeSet);
        }

        // Unchanged source files do not prove a prior optional cluster operation completed.
        if (plan.decision() == IncrementalIndexingPlan.Decision.NOOP
                && !ClusterIndexingLifecycle.canSkipNoOp(workspace, clusteringEnabled(profile.pluginSettings()),
                        cache.map(FileFactCache.CacheContents::clusteringProjectionSignature).orElse(null),
                        manifestStore.load(manifestPath(projectRoot)))) {
            plan = IncrementalIndexingPlan.fullRebuild("cluster_state_unverified", changeSet);
        }

        // FR-020/D11: a no-change run with an unchanged profile-input hash is a fast no-op reporting the
        // existing generation FRESH — no wipe/rebuild, no new generationId.
        if (plan.decision() == IncrementalIndexingPlan.Decision.NOOP) {
            var unchanged = noOpManifest(projectRoot, startNanos, globalDiagnostics);
            GenerationPublication.completeCheck(workspace, checking);
            return new IndexRun(unchanged, null);
        }

        boolean incremental = plan.decision() == IncrementalIndexingPlan.Decision.INCREMENTAL;
        PluginSkipPlan skipPlan = planPluginSkips(setup, changeSet, plan, cache, cacheLoad.cacheLoadSeam(),
                incremental, globalDiagnostics, generationId);

        // Feature 162 (D1/FR-001): on the incremental path the artifact-extraction selector is chosen
        // PER PLUGIN (below, in the extractor loop) — a per-file-safe plugin gets the changed-file
        // selector (skip unchanged files; their artifacts reload from the cache), an unsafe plugin gets
        // the unrestricted project selector (re-extract EVERY file, so its cross-file-derived artifacts
        // are always current). Link extraction ALWAYS runs over the full union (re-link-all, FR-004).
        // Feature 157 (T-5 component split): time the three incremental components separately. The
        // extraction span covers the cache-reload of unchanged files + the changed-file-only extraction
        // (the "re-extraction-skipped" component — its cost is what incremental saves vs a full rebuild).
        ArtifactExtraction extraction = extractArtifacts(projectRoot, setup, clock, changeSet,
                cachedEntries, skipPlan.skippedPlugins(), incremental, artifacts, globalDiagnostics,
                globalDiagnosticSummaries, excludedFileReads, plan, generationId);
        boolean degradedExtraction = extraction.failedArtifactProducer() != null;
        if (degradedExtraction) {
            if (publication.incomplete() || publication.priorGeneration() != null || Files.exists(manifestPath(projectRoot))) {
                setup.parseRunState().releaseTransient();
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("pluginId", extraction.failedArtifactProducer());
                if (publication.priorGeneration() != null) {
                    details.put("priorGenerationId", publication.priorGeneration());
                }
                throw new IndexAttemptFailure(new Diagnostic("index.artifact_extraction_refused",
                        DiagnosticSeverity.ERROR, "Artifact extraction failed before publication.",
                        List.of(), null, List.of(), "Resolve the extractor failure and reindex.",
                        generationId, "indexing-coordinator", details), null, globalDiagnostics);
            }
            globalDiagnostics.add(diagnostic(IndexDiagnosticCodes.ARTIFACT_EXTRACTION_INCOMPLETE, DiagnosticSeverity.WARN,
                    "Published surviving facts from an incomplete first extraction. Reindex to retry.", generationId));
        }
        // CHECKING preserves attribution to the serving generation during the full retry.
        Set<String> priorArtifactIds = attribution.map(FileFactCache.CacheContents::committedContentFingerprints)
                .orElseGet(Map::of).keySet();
        Set<String> reboundIds = PriorArtifactRebinding.collect(degradedExtraction ? List.of() : plugins,
                artifacts, priorArtifactIds, setup.parseRunState(), changeSet, publication,
                graphSnapshotPath(projectRoot), graphSnapshotStore);
        if (incremental && !reboundIds.isEmpty()) {
            setup.parseRunState().releaseTransient();
            return null;
        }
        Map<String, List<Diagnostic>> extractionDiagnosticsByPlugin =
                extraction.extractionDiagnosticsByPlugin();
        excludedFileReads = extraction.excludedFileReads();

        // Feature 157 (T-5): the re-link-all span begins here (the full-tree link pass). Feature 163
        // BOUNDS the re-parsing extractor's pass to a resolution-aware closure on the incremental path.
        LinkExtraction linkExtraction = extractLinks(projectRoot, setup, clock, changeSet,
                cachedEntries, cache, incremental, artifacts, links, globalDiagnostics,
                globalDiagnosticSummaries, extractionDiagnosticsByPlugin, extraction.lookup(), excludedFileReads,
                generationId);
        artifacts = linkExtraction.artifacts();
        links = linkExtraction.links();
        excludedFileReads = linkExtraction.excludedFileReads();

        // Feature 337 (FR-004): the shrink guard runs HERE — before commitToLucene, saveSnapshot and
        // persistRunState — because 174 writes the manifest last, so a refusal any later would arrive
        // after the wipe was already durable and the fact cache already rebuilt from it (332).
        // A profile change is only a profile change when BOTH hashes exist and DIFFER. An ABSENT cache
        // header is "no baseline", which is a completely different thing: it is FR-005 case 6
        // (unattributable ⇒ unaccounted ⇒ refuse), not a licence to publish. Defaulting this to true
        // would have silently disabled the whole shrink guard on the common recovery path where the
        // manifest survives but the fact cache does not — silence becoming permission, which is the one
        // inversion FR-005 exists to forbid.
        String currentProfileInputHash = setup.profileInputHash();
        boolean profileInputsChanged = currentProfileInputHash != null
                && !currentProfileInputHash.isBlank()
                && attribution.map(FileFactCache.CacheContents::header)
                        .map(FileFactCache.CacheHeader::profileInputHash)
                        .filter(prior -> prior != null && !prior.isBlank())
                        .map(prior -> !currentProfileInputHash.equals(prior))
                        .orElse(false);
        if (attribution.isEmpty() && publication.priorGeneration() != null) {
            reboundIds.addAll(verifiedLegacyWithdrawals(projectRoot, publication.priorGeneration(),
                    artifacts, setup.fileSelector(), setup.secretSkip()));
        } else if (!reboundIds.isEmpty()) {
            reboundIds.retainAll(priorArtifactIds);
            artifacts.forEach(artifact -> reboundIds.remove(artifact.id()));
        }
        IndexingManifest shrinkRefusal = shrinkGuardRefusal(projectRoot, setup, artifacts, changeSet,
                attribution.map(FileFactCache.CacheContents::entries).orElseGet(Map::of),
                force, globalDiagnostics, generationId, startNanos, profileInputsChanged, reboundIds);
        if (shrinkRefusal != null) {
            return new IndexRun(shrinkRefusal, null);
        }
        GenerationPublication.Receipt pending = GenerationPublication.begin(workspacePath(projectRoot),
                generationId, publication.priorGeneration());
        String stage = "lucene";
        try {
            // Feature 157 (T-5): the link span ends and the Lucene-commit+snapshot span begins here.
            CanonicalGraph canonicalGraph = commitToLucene(projectRoot, setup, clock, changeSet,
                    cachedEntries, changePlan.priorFingerprints(), incremental, artifacts, links, globalDiagnostics,
                    generationId);
            stage = "graph";
            GraphSnapshot snapshot = canonicalGraph.snapshot();
            SnapshotSave snapshotSave = saveSnapshot(projectRoot, setup, clock, canonicalGraph, cache,
                    incremental, globalDiagnostics, generationId);
            long snapshotBuildSaveMillis = clock.snapshotBuildSaveMillis;
            stage = "cache";
            CoverageCensusProjector.WalkInventory walkInventory = persistRunState(projectRoot, setup, clock,
                    linkExtraction, snapshotSave, snapshot, changeSet,
                    cache, skipPlan, incremental, snapshotSave.snapshotBodyReSerialized(), artifacts, links,
                    extractionDiagnosticsByPlugin, extraction.crossFileProducerIds(), globalDiagnostics, generationId,
                    degradedExtraction);

            Map<String, Integer> kindCounts = kindCounts(artifacts);
            // Feature 107 (FR-006): persist the validation-summary fields that previously lived only on the
            // async-job state, so index_status can rebuild the summary from the on-disk manifest alone.
            List<PluginStatus> pluginStatuses = setup.builders().stream().map(PluginStatusBuilder::build).toList();
            Map<String, Integer> linkTypeCounts = linkTypeCounts(links);
            List<String> activePlugins = pluginStatuses.stream().map(PluginStatus::pluginId).toList();
            long elapsedMillis = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            // Feature 174 (FR-001): stamp the current-build compatibility fingerprint into the manifest. The
            // manifest is written LAST (after the Lucene commit + graph-snapshot save above), so a current
            // fingerprint never sits over a half-written/older index (writer-ordering crash-safety, R7).
            CompatibilityFingerprint fingerprint = CompatibilityFingerprint.current();
            // Feature 345 (T037): the census is projected HERE, from the walk persistRunState already did,
            // over the FINAL post-dedup artifacts and the SAME pluginStatuses roster the manifest persists —
            // FR-036 defines the active extractor set as exactly those ids, and building it from any other
            // list would let a serve-time verdict disagree with the generation it describes. This task emits
            // NO diagnostic: CoverageVerdictEvaluator is the single producer, at serve time.
            Map<String, FileSelector> typeDomains = typeDomains(setup);
            CoverageCensus census = CoverageCensusProjector.project(generationId, walkInventory,
                    pluginStatuses, typeDomains,
                    artifacts.stream().map(IndexingCoordinator::fileOf).toList(), artifacts.size());
            // Feature 533 (T019, D8): the receipt set, its sidecar written BEFORE the manifest that names its
            // digest, inside this publication attempt.
            stage = "receipts";
            census = publishReceipts(projectRoot, setup, census, walkInventory, typeDomains, activePlugins,
                    incremental, changeSet, skipPlan, globalDiagnostics, generationId);
            IndexingManifest manifest = new IndexingManifest(generationId, artifacts.size(), kindCounts,
                    pluginStatuses, globalDiagnostics,
                    mergeDiagnosticSummaries(globalDiagnosticSummaries),
                    Instant.now().toString(), rootOriginCounts(setup.resolvedProfile().roots()), profile.sourceRoots(),
                    links.size(), linkTypeCounts, activePlugins, elapsedMillis, (int) snapshot.linkCount(),
                    // Feature 122 (D9): the sorted-key store snapshot (file-scope + path-scope conflict decisions)
                    // is persisted so the manifest carries the full records; artifacts carry only compact fields.
                    setup.frameworkSelectionStore().snapshot(),
                    fingerprint.engineIndexSchemaVersion(), fingerprint.luceneMajorMinor(),
                    fingerprint.producerBuild(),
                    CoverageCensus.CENSUS_SCHEMA_VERSION, census);
            stage = "manifest";
            manifestStore.save(manifestPath(projectRoot), manifest);
            GenerationPublication.complete(workspacePath(projectRoot), pending, degradedExtraction);
            return new IndexRun(manifest, snapshot);
        } catch (IndexAttemptFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw GenerationPublication.failure(generationId, stage, failure);
        }
    }

    /**
     * Feature 533 (T019, T021, D8, D10) — assembles this run's receipt set, writes its sidecar and returns the census
     * carrying its summary. Wiring only: the rules are {@code ReceiptAssembly}'s. On an incremental run whose prior
     * set cannot be read, no sidecar is left behind, the summary says why, and an INFO diagnostic is added.
     */
    private CoverageCensus publishReceipts(Path projectRoot, RunSetup setup, CoverageCensus census,
            CoverageCensusProjector.WalkInventory walkInventory, Map<String, FileSelector> typeDomains,
            List<String> activePlugins, boolean incremental, ChangeDetector.ChangeSet changeSet,
            PluginSkipPlan skipPlan, List<Diagnostic> globalDiagnostics, String generationId) {
        Path workspace = workspacePath(projectRoot);
        io.effective.retrieval.core.runtime.index.receipts.ReceiptAssembly.Incremental carry = null;
        if (incremental) {
            Optional<io.effective.retrieval.core.runtime.index.receipts.ReceiptSet> prior;
            try {
                prior = manifestStore.load(manifestPath(projectRoot))
                        .map(IndexingManifest::coverageCensus)
                        .map(CoverageCensus::receiptSummary)
                        .filter(io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary::available)
                        .flatMap(summary -> io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar
                                .read(workspace, summary.sidecarSha256()));
            } catch (RuntimeException unreadablePrior) {
                prior = Optional.empty();
            }
            Set<String> changedOrDeleted = new java.util.HashSet<>(changeSet.changedFiles());
            changedOrDeleted.addAll(changeSet.deleted());
            carry = new io.effective.retrieval.core.runtime.index.receipts.ReceiptAssembly.Incremental(prior,
                    changeSet.unchanged(), changedOrDeleted, setup.safeProducers(),
                    skipPlan.skippedPlugins().keySet());
        }
        List<String> walked = walkInventory.acceptedPaths().stream()
                .filter(path -> !CoverageCensusProjector.isOwnWorkspacePath(path)).toList();
        Optional<io.effective.retrieval.core.runtime.index.receipts.ReceiptSet> set =
                io.effective.retrieval.core.runtime.index.receipts.ReceiptAssembly.assemble(walked,
                        typeDomains, activePlugins, setup.receiptTap(), carry);
        if (set.isEmpty()) {
            io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar.delete(workspace);
            globalDiagnostics.add(new Diagnostic(IndexDiagnosticCodes.RECEIPTS_PRIOR_UNAVAILABLE,
                    DiagnosticSeverity.INFO,
                    "Skip receipts are unavailable for this generation: the prior generation's receipt set could not "
                            + "be carried forward.",
                    List.of(), null, List.of(), "Run a full index (--force) to restore skip receipts.", generationId,
                    "indexing-coordinator", Map.of("reason",
                            io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary.CARRY_FORWARD_UNAVAILABLE)));
            return census.withReceipts(io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary.unavailable(
                    io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary.CARRY_FORWARD_UNAVAILABLE),
                    Map.of());
        }
        String sha256 = io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar.write(workspace,
                set.get());
        Map<String, Integer> skipped = new LinkedHashMap<>();
        activePlugins.forEach(plugin -> skipped.put(plugin, 0));
        skipped.putAll(set.get().skippedFileCountByPlugin());
        return census.withReceipts(
                io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary.of(set.get(), sha256), skipped);
    }

    /**
     * Feature 345 (T036) — each active plugin's resolved type domain, keyed by plugin id. An ABSENT key
     * is FR-013: the plugin declares no usable {@code filePatterns}, so its domain is undeterminable and
     * its census row publishes NO match count rather than a zero one.
     */
    private static Map<String, FileSelector> typeDomains(RunSetup setup) {
        Map<String, FileSelector> domains = new LinkedHashMap<>();
        for (PluginStatusBuilder builder : setup.builders()) {
            PluginTypeDomain.resolve(builder.plugin().descriptor(), setup.profile(), builder.pluginId())
                    .ifPresent(domain -> domains.put(builder.pluginId(), domain));
        }
        return domains;
    }

    /**
     * Feature 337 (FR-004/FR-006) — run the shrink guard and, on an unaccounted loss, return the
     * refusal manifest that {@code doIndex} propagates instead of publishing. Returns {@code null} when
     * the run may proceed.
     *
     * <p>The refusal manifest deliberately carries the PRIOR generation id: nothing was published, so
     * the generation still being served is the old one, and reporting a fresh id would imply a new
     * generation exists on disk.
     */
    private IndexingManifest shrinkGuardRefusal(Path projectRoot, RunSetup setup, List<Artifact> artifacts,
            ChangeDetector.ChangeSet changeSet, Map<String, FileFactCache.FileFactEntry> cachedEntries,
            boolean force, List<Diagnostic> globalDiagnostics, String generationId, long startNanos,
            boolean profileInputsChanged, Set<String> verifiedWithdrawals) {
        // An unreadable or corrupt prior manifest is treated as NO prior, not as a suspicious one.
        // Without a baseline the guard cannot compute a loss, and refusing here would block re-indexing
        // at precisely the moment a corrupt manifest makes re-indexing the necessary remedy. The publish
        // path never loaded this file before feature 337, so a corrupt manifest used to be harmless and
        // must stay harmless (IndexingCoordinatorDefaultExcludesTest caught the propagated throw).
        IndexingManifest prior;
        try {
            prior = manifestStore.load(manifestPath(projectRoot)).orElse(null);
        } catch (RuntimeException ex) {
            prior = null;
        }
        List<PluginStatus> statuses = setup.builders().stream().map(PluginStatusBuilder::build).toList();
        GenerationShrinkGuard.ShrinkAssessment assessment = verifiedWithdrawals.isEmpty()
                ? shrinkGuard.assess(prior, artifacts.size(), changeSet, cachedEntries, statuses, force,
                        profileInputsChanged)
                : shrinkGuard.assess(prior, artifacts.size(), changeSet, cachedEntries, statuses, force,
                        profileInputsChanged, verifiedWithdrawals);
        if (!assessment.refuse() && !assessment.overridden()) {
            return null;
        }
        Map<String, Object> details = Map.of(
                IndexDiagnosticCodes.SHRINK_DETAIL_PRIOR_COUNT, prior == null ? 0 : prior.artifactCount(),
                IndexDiagnosticCodes.SHRINK_DETAIL_NEW_COUNT, artifacts.size(),
                IndexDiagnosticCodes.SHRINK_DETAIL_UNACCOUNTED, assessment.unaccounted(),
                IndexDiagnosticCodes.SHRINK_DETAIL_PRIOR_GENERATION,
                prior == null ? "" : prior.generationId());
        if (assessment.overridden()) {
            globalDiagnostics.add(new Diagnostic(IndexDiagnosticCodes.SHRINK_OVERRIDE,
                    DiagnosticSeverity.WARN,
                    "--force published a generation that lost " + assessment.unaccounted()
                            + " artifact(s) nothing in this run accounts for.",
                    List.of(), null, List.of(),
                    "Confirm the loss was intended; otherwise re-index from a clean workspace.",
                    generationId, "indexing-coordinator", details));
            return null;
        }
        String failed = assessment.failedPriorContributors().isEmpty() ? ""
                : " Plugins that previously contributed artifacts and did not succeed this run: "
                        + assessment.failedPriorContributors() + ".";
        globalDiagnostics.add(new Diagnostic(IndexDiagnosticCodes.SHRINK_REFUSED, DiagnosticSeverity.ERROR,
                "Refusing to publish: this run produced " + artifacts.size() + " artifacts against "
                        + (prior == null ? 0 : prior.artifactCount()) + " previously, and "
                        + assessment.unaccounted() + " of the loss is not accounted for by the files this "
                        + "run re-extracted or deleted." + failed + " The previous generation is still served.",
                List.of(), null, List.of(),
                "Investigate the loss, then re-index. Pass --force to publish the smaller generation anyway.",
                generationId, "indexing-coordinator", details));
        return new IndexingManifest(
                prior == null ? generationId : prior.generationId(),
                prior == null ? 0 : prior.artifactCount(),
                prior == null ? Map.of() : prior.kindCounts(),
                List.of(), List.copyOf(globalDiagnostics), List.of(),
                Instant.now().toString(), Map.of(), Map.of(),
                prior == null ? 0 : prior.linkCount(),
                prior == null ? Map.of() : prior.linkTypeCounts(), List.of(),
                Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L),
                // The five components the 13-arg overload used to default, restated so the two feature-345
                // ones can be appended without changing anything else about this manifest.
                null, Map.of(), null, null, null,
                // Feature 345 (T017a): this return republishes the PRIOR generation — same id, same
                // counts — and that generation still has a census on disk, so it must republish the prior
                // census and marker too. Dropping them would make manage_project_index action=reindex
                // report completeness UNKNOWN for the very generation action=inspect reports with a real
                // ratio. Stamping a marker with NO census is the other forbidden answer: it would demote a
                // refusal that PROTECTED a good generation.
                prior == null ? null : prior.censusSchemaVersion(),
                prior == null ? null : prior.coverageCensus());
    }

    private static List<DiagnosticSummary> mergeDiagnosticSummaries(List<DiagnosticSummary> summaries) {
        Map<String, int[]> counts = new LinkedHashMap<>();
        summaries.stream()
                .sorted(Comparator.comparing(DiagnosticSummary::code))
                .forEach(summary -> {
                    int[] values = counts.computeIfAbsent(summary.code(), ignored -> new int[2]);
                    values[0] += summary.sampledCount();
                    values[1] += summary.omittedCount();
                });
        return counts.entrySet().stream()
                .map(entry -> new DiagnosticSummary(entry.getKey(), entry.getValue()[0], entry.getValue()[1],
                        entry.getValue()[0] + entry.getValue()[1]))
                .toList();
    }

    private Map<String, Integer> rootOriginCounts(List<ProjectProfileRootResolver.ResolvedRoot> roots) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        roots.stream().filter(ProjectProfileRootResolver.ResolvedRoot::included)
                .sorted(Comparator.comparing(ProjectProfileRootResolver.ResolvedRoot::origin))
                .forEach(root -> counts.merge(root.origin(), 1, Integer::sum));
        return counts;
    }

    private Map<String, Integer> kindCounts(List<Artifact> artifacts) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        artifacts.stream().sorted(Comparator.comparing(Artifact::kind)).forEach(artifact ->
                counts.merge(artifact.kind(), 1, Integer::sum));
        return counts;
    }

    /** Feature 107 (FR-006): per-link-type counts persisted on the manifest for index_status. */
    private Map<String, Integer> linkTypeCounts(List<Link> links) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        links.stream().sorted(Comparator.comparing(Link::type)).forEach(link ->
                counts.merge(link.type(), 1, Integer::sum));
        return counts;
    }

    /**
     * Feature 051 D5: invoke the plugin's summarize(artifact) for each extracted
     * artifact and replace summary if the plugin returns something different from
     * the default. Wrapped in defensive try/catch — a buggy plugin override MUST
     * NOT crash indexing; on exception, original artifact is preserved.
     */
    private List<Artifact> applySummarize(io.effective.retrieval.core.api.plugin.RetrievalPlugin plugin,
                                          List<Artifact> extracted) {
        if (extracted == null || extracted.isEmpty()) return extracted;
        List<Artifact> rewritten = new java.util.ArrayList<>(extracted.size());
        for (Artifact a : extracted) {
            String summary;
            try {
                summary = plugin.summarize(a);
            } catch (RuntimeException ex) {
                summary = a.summary(); // Fallback per RetrievalPlugin.summarize contract.
            }
            if (summary == null || summary.isBlank() || summary.equals(a.summary())) {
                rewritten.add(a);
                continue;
            }
            rewritten.add(new Artifact(a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(),
                    summary, a.searchableText(), a.sourceLocation(), a.fields(),
                    a.producer(), a.generationId(), a.evidence()));
        }
        return rewritten;
    }

    private ArtifactLookup lookup(List<Artifact> artifacts) {
        return query -> {
            List<String> candidates = artifacts.stream()
                    .filter(artifact -> query.artifactKinds().isEmpty() || query.artifactKinds().contains(artifact.kind()))
                    .filter(artifact -> query.module() == null || query.module().equals(artifact.module()))
                    .filter(artifact -> query.canonicalName() == null || query.canonicalName().equals(artifact.qualifiedName()))
                    .filter(artifact -> query.name() == null || artifact.name().contains(query.name())
                            || artifact.id().contains(query.name()))
                    .map(Artifact::id)
                    .sorted()
                    .limit(query.maxCandidates())
                    .toList();
            ResolutionState state = candidates.isEmpty()
                    ? ResolutionState.UNRESOLVED
                    : candidates.size() == 1 ? ResolutionState.UNIQUE : ResolutionState.AMBIGUOUS;
            return new ArtifactLookupResult(query, candidates, state, List.of());
        };
    }

    private String generationId() {
        return "generation-" + UUID.randomUUID();
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generationId) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                "Inspect indexing diagnostics and retry.", generationId, "indexing-coordinator");
    }

    /**
     * Feature 164 (FR-012, plan-critique C2): re-emit a skipped unsafe plugin's prior-run extraction
     * diagnostics with their {@code generationId} RE-STAMPED to the current run's id, so a skipped
     * plugin's per-plugin diagnostics equal a full rebuild's at field granularity (the {@link Diagnostic}
     * record forbids a blank generationId; re-emitting verbatim would inject a stale id that diverges from
     * a full rebuild). Every other field — code, severity, message, evidence, details — is preserved
     * byte-for-byte. The {@code details} map carries no run-scoped value for the eligible plugins'
     * extraction diagnostics (recorded in ANALYSIS.md); if a future plugin adds one, re-stamp it here.
     */
    private static List<Diagnostic> restampDiagnostics(List<Diagnostic> priorDiagnostics, String generationId) {
        if (priorDiagnostics == null || priorDiagnostics.isEmpty()) {
            return List.of();
        }
        List<Diagnostic> restamped = new ArrayList<>(priorDiagnostics.size());
        for (Diagnostic prior : priorDiagnostics) {
            restamped.add(new Diagnostic(prior.code(), prior.severity(), prior.message(),
                    prior.affectedArtifactIds(), prior.sourceLocation(), prior.evidence(),
                    prior.recommendedAction(), generationId, prior.producer(), prior.details()));
        }
        return restamped;
    }

    /**
     * Feature 101 manual-link diagnostic with the per-code {@link ManualLinkDiagnosticCodes#recommendedAction}.
     * Producer is {@code "indexing-coordinator"} (the index-time-diagnostic owner); the LINK/EVIDENCE
     * producer is {@link #MANUAL_LINK_PRODUCER} ({@code "retrieval-profile"}).
     */
    private static Diagnostic manualLinkDiagnostic(String code, DiagnosticSeverity severity, String message,
            String generationId) {
        return new Diagnostic(code, severity, message, List.of(), MANUAL_LINK_SOURCE_PATH, List.of(),
                ManualLinkDiagnosticCodes.recommendedAction(code), generationId, "indexing-coordinator");
    }

    /**
     * Feature 101: validate + emit each operator-declared {@link ManualLinkSpec} as a {@code MANUAL}
     * {@link Link}, appended to a mutable copy of {@code links} which is returned (the caller reassigns
     * it before the snapshot build + link-type counts). The input {@code links} is immutable.
     *
     * <p>Validation runs in declaration order; the FIRST failing rule wins (one diagnostic per offending
     * entry), and every reject path emits a named {@code manual_link.*} diagnostic and adds NO link:
     * <ol>
     *   <li>blank {@code from}/{@code to} → {@code manual_link.unresolved} (FR-009);</li>
     *   <li>{@code from == to} → {@code manual_link.self_link} (FR-010);</li>
     *   <li>blank {@code rationale} → {@code manual_link.missing_rationale} (FR-008);</li>
     *   <li>type AND-gate {@code (known OR manual.-prefixed) AND syntactically valid} fails →
     *       {@code manual_link.invalid_type}, caught HERE so it never reaches the throwing {@code Link}
     *       ctor (I3, FR-006/007);</li>
     *   <li>{@code from}/{@code to} not in the post-dedup id-set → {@code manual_link.unresolved}
     *       (FR-004/005).</li>
     * </ol>
     * On pass, in-run dedup is by the ACTUAL {@code (from,type,to)} TRIPLE (matching the snapshot key,
     * {@code InMemoryGraphSnapshot}), NOT the non-injective rendered id (I1, FR-012); a repeat triple →
     * one {@code manual_link.duplicate} INFO + skip. A single aggregate {@code manual_link.emitted} INFO
     * carries the count of APPENDED links (Q3/O1). The known-type set is collected generically from the
     * live plugin descriptors — no hard-coded framework knowledge (FR-016).
     */
    private List<Link> emitManualLinks(ProjectProfile profile, List<Artifact> artifacts, List<Link> links,
            String generationId, List<Diagnostic> globalDiagnostics) {
        List<ManualLinkSpec> specs = profile.manualLinks();
        if (specs.isEmpty()) {
            // FR-N01: absent/empty manualLinks → zero links, zero diagnostics. Return the input unchanged.
            return links;
        }
        Set<String> artifactIds = artifacts.stream().map(Artifact::id)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        // Feature 178 (FR-009): source the known-type set from the edge-type registry when it is wired
        // (the production path), else fall back to the per-descriptor union (legacy/standalone ctors).
        // Both yield the same set for real corpora; the registry's isKnownType also owns the manual.*
        // prefix rule, which the explicit startsWith below preserves for the fallback path.
        Set<String> knownTypes = edgeTypeRegistry != null
                ? edgeTypeRegistry.knownTypes()
                : plugins.stream()
                        .flatMap(plugin -> plugin.descriptor().linkTypes().stream())
                        .collect(Collectors.toUnmodifiableSet());
        List<Link> result = new ArrayList<>(links);
        Set<String> emittedTriples = new LinkedHashSet<>();
        int emittedCount = 0;
        for (ManualLinkSpec spec : specs) {
            String from = spec.from();
            String to = spec.to();
            String type = spec.type();
            String rationale = spec.rationale();
            if (from.isEmpty() || to.isEmpty()) {
                globalDiagnostics.add(manualLinkDiagnostic(ManualLinkDiagnosticCodes.UNRESOLVED,
                        DiagnosticSeverity.WARN,
                        "manualLinks entry has a blank from/to (from='" + from + "', to='" + to
                                + "'); rationale: " + rationale, generationId));
                continue;
            }
            if (from.equals(to)) {
                globalDiagnostics.add(manualLinkDiagnostic(ManualLinkDiagnosticCodes.SELF_LINK,
                        DiagnosticSeverity.WARN,
                        "manualLinks entry is a self-link (from == to == '" + from + "'); rationale: "
                                + rationale, generationId));
                continue;
            }
            if (rationale.isEmpty()) {
                globalDiagnostics.add(manualLinkDiagnostic(ManualLinkDiagnosticCodes.MISSING_RATIONALE,
                        DiagnosticSeverity.WARN,
                        "manualLinks entry " + from + " -> " + to + " (type '" + type
                                + "') is missing a rationale; the rationale is the auditable evidence",
                        generationId));
                continue;
            }
            boolean policyAccepts = knownTypes.contains(type) || type.startsWith("manual.");
            boolean syntacticallyValid = MANUAL_LINK_TYPE_PATTERN.matcher(type).matches();
            if (!(policyAccepts && syntacticallyValid)) {
                globalDiagnostics.add(manualLinkDiagnostic(ManualLinkDiagnosticCodes.INVALID_TYPE,
                        DiagnosticSeverity.WARN,
                        "manualLinks entry " + from + " -> " + to + " has invalid type '" + type
                                + "' (use a known engine type or a 'manual.'-prefixed lower-case "
                                + "namespaced type); rationale: " + rationale, generationId));
                continue;
            }
            if (!artifactIds.contains(from) || !artifactIds.contains(to)) {
                String unresolved = !artifactIds.contains(from) ? from : to;
                globalDiagnostics.add(manualLinkDiagnostic(ManualLinkDiagnosticCodes.UNRESOLVED,
                        DiagnosticSeverity.WARN,
                        "manualLinks entry references unresolved artifact id '" + unresolved
                                + "' (from='" + from + "', to='" + to + "', type='" + type
                                + "'); rationale: " + rationale, generationId));
                continue;
            }
            // I1: dedup on the ACTUAL triple (matching the snapshot's sourceId|type|targetId key),
            // NOT the non-injective rendered id below.
            String triple = from + "|" + type + "|" + to;
            if (!emittedTriples.add(triple)) {
                globalDiagnostics.add(manualLinkDiagnostic(ManualLinkDiagnosticCodes.DUPLICATE,
                        DiagnosticSeverity.INFO,
                        "manualLinks entry " + from + " -> " + to + " (type '" + type
                                + "') duplicates an earlier entry this run; only one link was emitted",
                        generationId));
                continue;
            }
            String id = "manual:" + type + ":" + from + "->" + to;
            Evidence evidence = new Evidence(MANUAL_LINK_PRODUCER, MANUAL_LINK_SOURCE_PATH, null, null, null, rationale,
                    Confidence.MANUAL, EvidencePrecision.FILE_LEVEL);
            result.add(new Link(id, from, to, type, Confidence.MANUAL, rationale,
                    Map.of("resolutionStrategy", "MANUAL", "candidateCount", 1),
                    MANUAL_LINK_PRODUCER, generationId, List.of(evidence)));
            emittedCount++;
        }
        if (emittedCount > 0) {
            // O1/Q3: a SINGLE aggregate INFO per run counting APPENDED links (pre snapshot-merge).
            globalDiagnostics.add(manualLinkDiagnostic(ManualLinkDiagnosticCodes.EMITTED,
                    DiagnosticSeverity.INFO,
                    "Emitted " + emittedCount + " manual link(s) from retrieval-profile.yml", generationId));
        }
        return result;
    }

    /**
     * Feature 104 US2 (FR-009): when default generated-dir excludes are active, emit one INFO naming a
     * present-and-skipped known local-index directory and listing the active default-exclude globs. Uses
     * an O(1) {@link Files#isDirectory} probe per known dir — it never walks the excluded tree. Returns
     * empty when no known local-index directory is present (so a clean project gets no diagnostic).
     */
    private Optional<Diagnostic> generatedDirSkippedDiagnostic(Path projectRoot, String generationId) {
        for (String dir : KNOWN_LOCAL_INDEX_DIRS) {
            boolean present = OWN_WORKSPACE_DIR.equals(dir)
                    ? hasOwnPriorOutput(projectRoot.resolve(dir))
                    : hasAnyContent(projectRoot.resolve(dir));
            if (present) {
                return Optional.of(new Diagnostic(IndexDiagnosticCodes.GENERATED_DIR_SKIPPED,
                        DiagnosticSeverity.INFO,
                        "Skipped generated/local-index directory '" + dir + "/' by default; active default "
                                + "excludes: " + String.join(", ", DEFAULT_GENERATED_DIR_EXCLUDES) + ".",
                        List.of(), null, List.of(),
                        "These directories are excluded by default to avoid indexing generated output; "
                                + "configure include/exclude in retrieval-profile.yml to override.",
                        generationId, "indexing-coordinator",
                        Map.of("skippedDirectory", dir + "/",
                                "activeDefaultExcludes", DEFAULT_GENERATED_DIR_EXCLUDES)));
            }
        }
        return Optional.empty();
    }

    /**
     * Feature 104 US2: true iff OUR OWN workspace dir holds PRIOR index OUTPUT (a persisted manifest /
     * graph / cluster snapshot from an earlier run) — NOT merely the index-writer lock and async-job
     * state this run just created. An O(1) existence probe of the known output markers; never a walk.
     */
    private boolean hasOwnPriorOutput(Path workspaceDir) {
        if (!Files.isDirectory(workspaceDir)) {
            return false;
        }
        for (String marker : OWN_PRIOR_OUTPUT_MARKERS) {
            if (Files.isRegularFile(workspaceDir.resolve(marker))) {
                return true;
            }
        }
        return false;
    }

    /** True iff another tool's known local-index dir exists with any content (bounded peek, no walk). */
    private boolean hasAnyContent(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (var stream = Files.newDirectoryStream(dir)) {
            return stream.iterator().hasNext();
        } catch (IOException ex) {
            // Feature 252 (site 3, FINE/FR-006): benign bounded peek; log at FINE (never WARNING) and
            // keep the false fallback.
            LOG.log(java.util.logging.Level.FINE,
                    "bounded content peek failed for " + dir, ex);
            return false;
        }
    }

    /** Feature 098 (FR-008): bounded aggregate of files skipped by the user include/exclude selection. */
    private Diagnostic filesExcludedDiagnostic(long count, String generationId) {
        return new Diagnostic(ProfileDiagnosticCodes.FILES_EXCLUDED, DiagnosticSeverity.INFO,
                "Project-wide file selection skipped " + count + " file read(s) via include/exclude patterns.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Review the include/exclude globs in retrieval-profile.yml if this count is unexpected.",
                generationId, "indexing-coordinator", Map.of("excludedFileCount", count));
    }

    /** Feature 099: bounded aggregate of files skipped by one plugin's selector refinement. */
    private Diagnostic pluginFilesExcludedDiagnostic(String pluginId, long count, String generationId) {
        return new Diagnostic(ProfileDiagnosticCodes.PLUGIN_FILES_EXCLUDED, DiagnosticSeverity.INFO,
                "Plugin " + pluginId + " skipped " + count
                        + " file read(s) via pluginSettings." + pluginId + ".include/exclude patterns.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Review pluginSettings." + pluginId
                        + ".include/exclude in retrieval-profile.yml if this count is unexpected.",
                generationId, "indexing-coordinator",
                Map.of("pluginId", pluginId, "excludedFileCount", count));
    }

    /**
     * Feature 157 (FR-020/D11): the fast no-op manifest for a re-index with NO file change and an
     * unchanged profile-input hash. Reports the EXISTING on-disk generation as FRESH — no wipe/rebuild,
     * no new generationId. Returns the prior manifest verbatim (plus the no-op INFO diagnostic) when one
     * exists; if no prior manifest exists, the router would not have reached NOOP (cache absence forces a
     * full rebuild), so this defends with a minimal empty manifest carrying the no-op diagnostic.
     */
    private IndexingManifest noOpManifest(Path projectRoot, long startNanos, List<Diagnostic> globalDiagnostics) {
        Optional<IndexingManifest> prior = manifestStore.load(manifestPath(projectRoot));
        String generationId = prior.map(IndexingManifest::generationId).orElseGet(this::generationId);
        Diagnostic noop = incrementalDiagnostic(IndexDiagnosticCodes.INCREMENTAL_NOOP,
                "No file change and an unchanged profile-input hash; the existing generation is FRESH "
                        + "(no rebuild, no new generationId).", generationId, Map.of());
        if (prior.isPresent()) {
            IndexingManifest p = prior.get();
            List<Diagnostic> diags = new ArrayList<>(p.diagnostics());
            diags.add(noop);
            // Feature 174 (robustness): carry the prior manifest's compatibility fingerprint through so the
            // in-memory NOOP manifest keeps its provenance. Harmless today (noOpManifest is never re-saved),
            // but defends against a future caller persisting a fingerprint-less manifest that the next load
            // would classify MISSING_METADATA → INCOMPATIBLE.
            return new IndexingManifest(p.generationId(), p.artifactCount(), p.kindCounts(),
                    p.pluginStatuses(), diags, p.diagnosticSummaries(), p.completedAt(), p.rootOriginCounts(),
                    p.profileRoots(), p.linkCount(), p.linkTypeCounts(), p.activePlugins(), p.elapsedMillis(),
                    p.graphLinkCount(), p.frameworkSelections(),
                    p.engineIndexSchemaVersion(), p.luceneMajorMinor(), p.producerBuild(),
                    // Feature 345 (T051/F3a): this branch REBUILDS the record component by component, so
                    // a component not restated here is silently dropped. It republishes the prior
                    // generationId, so it must republish that generation's census and marker too —
                    // otherwise a no-op re-index reports completeness UNKNOWN for the very generation
                    // action=inspect reports with a real ratio.
                    p.censusSchemaVersion(), p.coverageCensus());
        }
        long elapsedMillis = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        List<Diagnostic> diags = new ArrayList<>(globalDiagnostics);
        diags.add(noop);
        // Feature 345 (T051/F3b): the no-prior branch synthesizes a FRESH generation id backed by
        // nothing on disk. It stamps the marker with NO census so FR-037 fires (INVALID +
        // index.census_missing) rather than publishing FRESH-and-empty. Fabricating a census for a walk
        // that never ran is the one thing worse, and routing this to FR-021 is wrong too: that exemption
        // is scoped to generations persisted BEFORE this feature.
        return new IndexingManifest(generationId, 0, Map.of(), List.of(), diags, List.of(),
                Instant.now().toString(), Map.of(), Map.of(), 0, Map.of(), List.of(), elapsedMillis, 0,
                Map.of(), null, null, null, CoverageCensus.CENSUS_SCHEMA_VERSION, null);
    }

    /** Feature 157: an {@code index.*} diagnostic carrying structured details for the incremental path. */
    /**
     * Feature 332 (FR-005) — a bounded extractor emitted a link type it did not declare, so the cached
     * links of that type for every non-closure file were about to be dropped.
     *
     * <p>ERROR, not WARN: this is silent data loss in the making, and the whole reason the defect
     * survived so long is that nothing said anything. The details carry both sets so the fix is
     * obvious from the manifest alone.
     */
    private Diagnostic boundedLinkLossDiagnostic(String pluginId, Set<String> undeclaredTypes,
            Set<String> declaredTypes, String generationId) {
        return new Diagnostic("index.bounded_relink_link_loss", DiagnosticSeverity.ERROR,
                "Bounded extractor for plugin " + pluginId + " emitted link type(s) " + undeclaredTypes
                        + " it did not declare (declared: " + declaredTypes + "); bounding was abandoned "
                        + "and all files were re-linked.", List.of(), null, List.of(),
                "Declare every link type the extractor emits in LinkExtractor.boundedOwnedLinkTypes.",
                generationId, "indexing-coordinator",
                Map.of("pluginId", pluginId,
                        "undeclaredLinkTypes", List.copyOf(undeclaredTypes),
                        "declaredLinkTypes", List.copyOf(declaredTypes)));
    }

    /**
     * Feature 332 — builds a configured {@link LinkContext}. Extracted because the FR-005 remedy must
     * re-run an extractor with a FRESH context: the abandoned bounded pass has already accumulated
     * diagnostics, diagnostic summaries and consulted resolution keys, and reusing its context would
     * double-count all three in the run's output.
     *
     * <p>The excluded-file counters ({@code excludedFileCount} / {@code pluginExcludedFileCount}) are
     * deliberately read from the FRESH context only after an abandon — the unbounded pass re-walks
     * every file, so its count is a superset of the abandoned pass's. Do not "fix" this by summing
     * both passes; that would double-count the FR-008 aggregate.
     */
    private LinkContext newLinkContext(RunSetup setup, ArtifactLookup lookup, List<Artifact> artifacts,
            String pluginId, FileSelector fileSelector) {
        LinkContext context = new LinkContext(setup.profile(), lookup, artifacts,
                LinkExtractionScope.PROJECT_WIDE);
        context.setPluginId(pluginId);
        setup.receiptTap().installLink(context, pluginId); // Feature 533 (D6): a link pass, never carried
        context.setFileSelector(fileSelector);
        context.setProjectInputSelector(setup.fileSelector());
        context.setPluginFileSelector(setup.pluginFileSelectors().get(pluginId));
        context.setSecretSkip(setup.secretSkip());
        context.setFrameworkSelectionStore(setup.frameworkSelectionStore());
        context.setPomVersionEvidence(setup.pomVersionEvidence());
        context.setParseRunState(setup.parseRunState());
        return context;
    }

    private Diagnostic incrementalDiagnostic(String code, String message, String generationId,
            Map<String, Object> details) {
        return new Diagnostic(code, DiagnosticSeverity.INFO, message, List.of(), null, List.of(),
                "Incremental re-index acceleration; no action required.", generationId,
                "indexing-coordinator", details);
    }

    /**
     * Feature 157 (T016): the ids the changed files used to produce (from the cache) that the FINAL
     * artifact set no longer contains — these must be evicted from the persistent Lucene index. Sorted
     * for determinism.
     */
    private static List<String> evictedIds(ChangeDetector.ChangeSet changeSet,
            Map<String, FileFactCache.FileFactEntry> cachedEntries, Set<String> finalIds) {
        Set<String> evicted = new java.util.TreeSet<>();
        for (String changedFile : changeSet.changedFiles()) {
            FileFactCache.FileFactEntry entry = cachedEntries.get(changedFile);
            if (entry == null) {
                continue;
            }
            for (String priorId : entry.artifactIds()) {
                if (!finalIds.contains(priorId)) {
                    evicted.add(priorId);
                }
            }
        }
        return List.copyOf(evicted);
    }

    /**
     * Feature 162 (D2/FR-010): for a single-file MODIFY, is the changed file claimed by ≥1 per-file-safe
     * plugin? Uses the PRIOR cache entry's {@code producerPluginIds} (the file existed last run for a
     * MODIFY) intersected with {@code safeProducers}. An absent entry → not safe-owned → fallback
     * (correctness over coverage). Generic — derived from the cache, never from file-extension matching.
     */
    private static boolean changedFileSafeOwned(ChangeDetector.ChangeSet changeSet,
            Map<String, FileFactCache.FileFactEntry> cachedEntries, Set<String> safeProducers) {
        for (String changedFile : changeSet.changedFiles()) {
            FileFactCache.FileFactEntry entry = cachedEntries.get(changedFile);
            if (entry == null) {
                return false;
            }
            boolean ownedBySafe = entry.producerPluginIds().stream().anyMatch(safeProducers::contains);
            if (!ownedBySafe) {
                return false;
            }
        }
        return true;
    }

    private static final java.util.logging.Logger BOUNDED_RELINK_LOG =
            java.util.logging.Logger.getLogger(IndexingCoordinator.class.getName() + ".boundedRelink");

    /**
     * Feature 163 (FR-005): merges this run's freshly-captured per-file consulted keys with the prior
     * persisted keys. On a full pass {@code closureFiles == null} → every file was re-parsed, so the
     * fresh captures stand alone (complete). On a bounded run the non-closure files were NOT re-parsed, so
     * they retain their prior keys (from the inverted prior index) and only the closure files take fresh
     * keys — keeping the persisted index complete by construction for the next run.
     */
    private static Map<String, Set<String>> mergeResolutionKeys(ResolutionKeyIndex priorIndex,
            Map<String, Set<String>> freshConsultedKeysByFile, Set<String> closureFiles) {
        Map<String, Set<String>> merged = new LinkedHashMap<>();
        if (closureFiles != null) {
            // Bounded run: start from the prior keys of files NOT re-parsed this run.
            priorIndex.byFile().forEach((file, keys) -> {
                if (!closureFiles.contains(file)) {
                    merged.put(file, new java.util.TreeSet<>(keys));
                }
            });
        }
        // The freshly re-parsed files (closure files on a bounded run, ALL files on a full pass) take the
        // fresh captures, REPLACING any prior keys (their cardinality is now current).
        freshConsultedKeysByFile.forEach((file, keys) -> merged.put(file, new java.util.TreeSet<>(keys)));
        return merged;
    }

    /**
     * Feature 163 (FR-001/FR-002/FR-006/FR-010): decides the bounded-relink closure for an incremental
     * run. Returns a tight {@link BoundedRelinkClosure.Closure} (the files the BOUNDED_RELINK_SAFE
     * extractor re-parses) or null when bounding cannot apply — no bounded plugin, no deriver, the change
     * is not a single-file MODIFY, or the FR-006 conservative fallback fires (each emits a NAMED
     * diagnostic). A null result means re-link-all this run (correctness floor). Emits a NAMED closure-
     * membership INFO (file set + size) harvestable by the oracle/latency tests so they can assert an
     * unchanged file WAS pulled in (not a trivial re-parse-all pass).
     */
    private BoundedRelinkClosure.Decision computeBoundedRelinkClosure(
            List<RetrievalPlugin> plugins,
            ChangeDetector.ChangeSet changeSet,
            Map<String, FileFactCache.FileFactEntry> cachedEntries,
            List<Artifact> freshUnion,
            ResolutionKeyIndex priorKeyIndex,
            String generationId,
            List<Diagnostic> globalDiagnostics) {
        // The deriver is supplied by the plugin that owns a BOUNDED_RELINK_SAFE extractor; first one wins
        // (java-source is the only one in v1). No deriver → cannot bound → re-link-all.
        java.util.Optional<io.effective.retrieval.core.api.plugin.ResolutionKeyDeriver> deriver =
                plugins.stream().map(RetrievalPlugin::resolutionKeyDeriver)
                        .flatMap(java.util.Optional::stream).findFirst();
        if (deriver.isEmpty()) {
            return null;
        }
        Set<String> changedFiles = changeSet.changedFiles();
        // Derive the changed files' cached + fresh artifacts (no re-parse; cached from the prior entry,
        // fresh from this run's union attributed back to the file).
        Map<String, List<Artifact>> cachedArtifactsByFile = new LinkedHashMap<>();
        for (String file : changedFiles) {
            FileFactCache.FileFactEntry entry = cachedEntries.get(file);
            cachedArtifactsByFile.put(file, entry == null ? null : entry.materializedArtifacts());
        }
        Map<String, List<Artifact>> freshArtifactsByFile = new LinkedHashMap<>();
        for (Artifact artifact : freshUnion) {
            String file = fileOf(artifact);
            if (file != null && changedFiles.contains(file)) {
                freshArtifactsByFile.computeIfAbsent(file, ignored -> new ArrayList<>()).add(artifact);
            }
        }
        BoundedRelinkClosure.Decision decision = BoundedRelinkClosure.decide(changedFiles,
                cachedArtifactsByFile, freshArtifactsByFile, freshUnion, priorKeyIndex, deriver.get());
        if (decision instanceof BoundedRelinkClosure.Fallback fb) {
            globalDiagnostics.add(incrementalDiagnostic("index.bounded_relink_fallback",
                    "Bounded re-link fell back to re-link-all: " + fb.reason() + ".", generationId,
                    Map.of("reason", fb.reason())));
            return null;
        }
        BoundedRelinkClosure.Closure closure = (BoundedRelinkClosure.Closure) decision;
        BOUNDED_RELINK_LOG.info(() -> "163 bounded re-link closure: size=" + closure.files().size()
                + " files=" + closure.files());
        globalDiagnostics.add(incrementalDiagnostic("index.bounded_relink_closure",
                "Bounded re-link closure: " + closure.files().size() + " file(s) re-parsed.", generationId,
                Map.of("closureSize", closure.files().size(),
                        "closureFiles", List.copyOf(closure.files()))));
        return closure;
    }

    /**
     * Feature 163 (FR-001): the cached raw links a BOUNDED_RELINK_SAFE extractor would have re-emitted for
     * NON-closure files — reloaded from the cache and unioned with the closure's freshly re-parsed links.
     * Ownership filter: the link's producer equals the bounded plugin id AND its type is one the bounded
     * extractor DECLARED it owns ({@code LinkExtractor.boundedOwnedLinkTypes}), so the plugin's
     * artifact-driven extractors' links (declares/has_risk) are never double-loaded here.
     *
     * <p>Feature 332 (ROADMAP #151): {@code ownedTypes} was previously derived as
     * {@code cachedBoundedLinkTypes ∪ boundedLinkTypesThisRun} — INFERRED from what the extractor
     * happened to emit. A closure whose files emit no links then owned nothing, and every cached link
     * for every non-closure file was silently dropped. Measured on ofbiz-framework: 83,282 {@code calls}
     * edges to zero, persisted into the fact cache in the same run, recoverable only by
     * {@code index --force}. The set is now DECLARED and is the single source of truth.
     */
    private static List<Link> reloadNonClosureBoundedLinks(
            Map<String, FileFactCache.FileFactEntry> cachedEntries,
            Set<String> closureFiles,
            String pluginId,
            Set<String> ownedTypes) {
        List<Link> reloaded = new ArrayList<>();
        for (Map.Entry<String, FileFactCache.FileFactEntry> entry : cachedEntries.entrySet()) {
            if (closureFiles.contains(entry.getKey())) {
                continue;
            }
            for (Link link : entry.getValue().rawLinks()) {
                if (pluginId.equals(link.producer()) && ownedTypes.contains(link.type())) {
                    reloaded.add(link);
                }
            }
        }
        return reloaded;
    }

    /**
     * Feature 333 (ROADMAP #152): the owned-link-type set to reinstate for an extractor that THREW.
     *
     * <p>Read here rather than reused from the loop's {@code declaredOwnedTypes} because that value is
     * deliberately {@code Set.of()} unless the extractor is bounded-relink-safe — it exists to gate
     * BOUNDING, and bounding is not what this asks. A declared owner is an owner whether or not this
     * particular run bounded it, so the unbounded lane's one-run link-less index is repaired too.
     *
     * <p>Three properties of this method are load-bearing:
     *
     * <ul>
     *   <li><b>A FRESH context.</b> The failed pass's context has already accumulated diagnostics,
     *       summaries and consulted resolution keys; feature 332's FR-005a remedy exists precisely
     *       because reusing one double-counts all three. This context is DISCARDED — its only job is
     *       to satisfy the SPI signature.</li>
     *   <li><b>Guarded.</b> An extractor whose declaration itself throws must not turn a run that
     *       merely lost one extractor into a run that aborts. A throwing declaration degrades to
     *       "declares nothing", which is the conservative outcome and the FR-004 no-op.</li>
     *   <li><b>Called only from the catch.</b> Hoisting the unconditional read to the loop body would
     *       put a new, unguarded SPI call on the HEALTHY path — and the healthy path being untouched
     *       is what makes this feature's blast radius readable rather than merely tested.</li>
     * </ul>
     */
    private Set<String> declaredOwnedTypesForFailure(LinkExtractor extractor, RunSetup setup,
            ArtifactLookup lookup, List<Artifact> artifacts, String pluginId, FileSelector fileSelector) {
        try {
            Set<String> declared = extractor.boundedOwnedLinkTypes(
                    newLinkContext(setup, lookup, artifacts, pluginId, fileSelector));
            return declared == null ? Set.of() : declared;
        } catch (RuntimeException ex) {
            LOG.log(java.util.logging.Level.FINE,
                    "owned-link-type declaration failed for plugin " + pluginId + "; reinstating nothing", ex);
            return Set.of();
        }
    }

    /**
     * Feature 333 (ROADMAP #152): the cached links a FAILED extractor would have re-emitted — its
     * last-known-good contribution, folded back into the run so the failure cannot delete it.
     *
     * <p>Deliberately NOT {@link #reloadNonClosureBoundedLinks}, which serves the SUCCESS path and
     * differs in both interesting properties:
     *
     * <ul>
     *   <li><b>No closure skip.</b> The sibling skips closure files because they were just re-parsed.
     *       Here nothing was re-parsed. Reinstating only non-closure files would write the edited
     *       file's owned links away empty — and a file edited in run N is normally OUTSIDE run N+1's
     *       closure, so it is never re-parsed again and ITS links are lost permanently. Narrowing the
     *       wipe is not closing it.</li>
     *   <li><b>Duplicate exclusion.</b> The sibling needs none — its reload and the closure's fresh
     *       links are disjoint by file. Here the run's list may already carry a triple emitted by a
     *       healthy sibling extractor of the same producer, so the snapshot dedup key
     *       {@code sourceId|type|targetId} is excluded both against the run's list and within this
     *       method's own output.</li>
     * </ul>
     *
     * <p>Scoped by the DECLARED types, never by {@code producer} alone: {@link Link#producer()} is the
     * PLUGIN id, and one plugin can expose several link extractors (java-source has four, all stamping
     * the same producer). A producer-scoped reinstatement would copy the healthy siblings' cached links
     * on top of what they just emitted, and would resurrect deletions they made honestly this run.
     *
     * <p>An empty {@code ownedTypes} reinstates NOTHING — it must not widen to the producer. That is
     * the accepted, announced residual for an extractor that opted out of declaring.
     *
     * <p>{@code cachedEntries} is built as {@code cache.map(CacheContents::entries).orElseGet(Map::of)},
     * so a first-ever index yields an empty map and this returns an empty list; a null guard here would
     * be dead code.
     */
    private static Reinstatement reinstateFailedExtractorLinks(
            Map<String, FileFactCache.FileFactEntry> cachedEntries,
            String pluginId,
            Set<String> ownedTypes,
            List<Link> alreadyEmitted,
            ChangeDetector.ChangeSet changeSet) {
        if (ownedTypes.isEmpty()) {
            return new Reinstatement(List.of(), 0);
        }
        Set<String> seen = new LinkedHashSet<>();
        for (Link link : alreadyEmitted) {
            seen.add(dedupKey(link));
        }
        List<Link> reinstated = new ArrayList<>();
        int fromChanged = 0;
        for (Map.Entry<String, FileFactCache.FileFactEntry> entry : cachedEntries.entrySet()) {
            // Feature 449 (FR-002): a file deleted this run has no source left to retain its links from.
            if (changeSet.deleted().contains(entry.getKey())) {
                continue;
            }
            boolean changed = changeSet.added().contains(entry.getKey())
                    || changeSet.modified().contains(entry.getKey());
            for (Link link : entry.getValue().rawLinks()) {
                if (pluginId.equals(link.producer()) && ownedTypes.contains(link.type())
                        && seen.add(dedupKey(link))) {
                    reinstated.add(link);
                    fromChanged += changed ? 1 : 0;
                }
            }
        }
        return new Reinstatement(reinstated, fromChanged);
    }

    /** Feature 449: the reinstated links, and how many belong to files this run added or modified. */
    private record Reinstatement(List<Link> links, int fromChangedFiles) {
    }

    /** Feature 449: a saved manifest's diagnostics record 333's link-extractor failure (ERROR + count key). */
    static boolean retainsFailedLinks(List<Diagnostic> priorDiagnostics) {
        return priorDiagnostics.stream().anyMatch(d -> "index.extractor_failed".equals(d.code())
                && d.severity() == DiagnosticSeverity.ERROR && d.details().containsKey("reinstatedLinkCount"));
    }

    /** Feature 333: the snapshot's own link identity — see {@link #canonicalLinkOrder}. */
    private static String dedupKey(Link link) {
        return link.sourceId() + "|" + link.type() + "|" + link.targetId();
    }

    /**
     * Feature 333 (ROADMAP #152) — a link extractor threw, so its links came from the cache rather than
     * from source.
     *
     * <p>ERROR, not WARN. The whole reason this defect survived is that the run which destroyed the
     * graph said so once, quietly, and every run after it looked clean. {@code DiagnosticSeverity} has
     * no value above ERROR, and ERROR does not fail the job — a completed run still reports
     * {@code SUCCEEDED}/{@code FRESH}, matching feature 332's posture for
     * {@code index.bounded_relink_link_loss}.
     *
     * <p>The details are not decoration. Reinstated links for a file this run CHANGED predate the edit,
     * so an operator needs to know that links were restored from a prior run and how many. The
     * ARTIFACT-extractor catch keeps the message-only WARN form: its loss was measured to self-heal via
     * the full-rebuild fallback, and raising it here would be a bundled change on unmeasured ground.
     */
    private Diagnostic extractorFailedDiagnostic(String pluginId, RuntimeException ex,
            Set<String> declaredTypes, int reinstatedCount, int fromChangedFiles, String generationId) {
        List<String> declared = List.copyOf(new java.util.TreeSet<>(declaredTypes));
        return new Diagnostic("index.extractor_failed", DiagnosticSeverity.ERROR,
                "Link extractor failed for plugin " + pluginId + ": " + ex.getClass().getSimpleName()
                        + "; reinstated " + reinstatedCount + " cached link(s) of declared type(s) "
                        + declared + " so the failure could not delete them."
                        + " The next index run retries this scope from source.",
                List.of(), null, List.of(),
                "Fix the extractor. Links of its declared types are last-known-good and may predate "
                        + "edits made in this run; re-index once the extractor succeeds, or run "
                        + "index --force to rebuild from source.",
                generationId, "indexing-coordinator",
                Map.of("pluginId", pluginId,
                        "declaredLinkTypes", declared,
                        "reinstatedLinkCount", reinstatedCount,
                        "reinstatedFromChangedFiles", fromChangedFiles));
    }

    /**
     * Feature 157 (FR-001): builds and persists the fact cache from the FINAL post-dedup artifacts +
     * emitted links. Each artifact/link is attributed to a project-relative file
     * via its primary evidence's {@code sourcePath} (fallback: the artifact's {@code sourceLocation}
     * path portion). Files with no determinable path are grouped under a stable synthetic key so they
     * round-trip without polluting change detection (they will simply look "deleted+added" if their
     * source ever becomes determinable — still oracle-safe because the result is a full rebuild).
     */
    /**
     * Feature 164 (FR-002/FR-004): builds each UNSAFE plugin's complete-artifact snapshot from
     * {@code rawArtifacts} (post-role, PRE-dedup) grouped by {@link Artifact#producer()}, for every unsafe
     * plugin with a determinable type domain (FR-013: an undeterminable domain is never skip-eligible, so
     * it is not snapshotted — it always re-extracts). Diagnostics come from this run's extraction capture.
     * The producer id equals the plugin id (asserted across the codebase). Keyed by a {@link java.util.TreeMap}
     * (sorted plugin id) so the persisted cache file is byte-reproducible independent of builder order; each
     * plugin's artifact list preserves {@code rawArtifacts} order for determinism.
     */
    private static Map<String, FileFactCache.PluginExtractionSnapshot> buildUnsafePluginSnapshots(
            List<PluginStatusBuilder> builders, Set<String> safeProducers, ProjectProfile profile,
            List<Artifact> rawArtifacts, Map<String, List<Diagnostic>> extractionDiagnosticsByPlugin) {
        Map<String, List<Artifact>> artifactsByProducer = new LinkedHashMap<>();
        for (Artifact artifact : rawArtifacts) {
            artifactsByProducer.computeIfAbsent(artifact.producer(), k -> new ArrayList<>()).add(artifact);
        }
        Map<String, FileFactCache.PluginExtractionSnapshot> snapshots = new java.util.TreeMap<>();
        for (PluginStatusBuilder builder : builders) {
            String pluginId = builder.pluginId();
            if (safeProducers.contains(pluginId) || projectInputs(builder)) {
                continue; // Neither class of plugin uses a whole-plugin snapshot.
            }
            if (PluginTypeDomain.resolve(builder.plugin().descriptor(), profile, pluginId).isEmpty()) {
                continue; // FR-013: undeterminable type domain → never skip-eligible → no snapshot needed.
            }
            List<Artifact> producerArtifacts = artifactsByProducer.getOrDefault(pluginId, List.of());
            List<Diagnostic> diagnostics = extractionDiagnosticsByPlugin.getOrDefault(pluginId, List.of());
            snapshots.put(pluginId, new FileFactCache.PluginExtractionSnapshot(
                    List.copyOf(producerArtifacts), List.copyOf(diagnostics)));
        }
        return snapshots;
    }

    private void writeFactCache(Path projectRoot,
            Set<String> allFiles, Map<String, String> observedHashes,
            List<Artifact> artifacts, List<Link> links, String profileInputHash, List<String> activePluginIds,
            Map<String, Set<String>> consultedResolutionKeysByFile, List<String> boundedLinkTypes,
            Map<String, FileFactCache.PluginExtractionSnapshot> unsafePluginSnapshots,
            Map<String, String> committedContentFingerprints,
            String committedSnapshotSignature, String clusteringProjectionSignature, String generationId,
            Set<String> crossFileProducerIds) {
        Map<String, List<Artifact>> artifactsByFile = new LinkedHashMap<>();
        Map<String, LinkedHashSet<String>> producersByFile = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            String relpath = fileOf(artifact);
            if (relpath == null) {
                continue;
            }
            artifactsByFile.computeIfAbsent(relpath, k -> new ArrayList<>()).add(artifact);
            producersByFile.computeIfAbsent(relpath, k -> new LinkedHashSet<>()).add(artifact.producer());
        }
        Map<String, List<Link>> linksByFile = new LinkedHashMap<>();
        for (Link link : links) {
            String relpath = fileOf(link);
            if (relpath == null) {
                continue;
            }
            linksByFile.computeIfAbsent(relpath, k -> new ArrayList<>()).add(link);
        }
        // CRITICAL (FR-002 symmetry): the cache keyset MUST equal the change-detection walk universe (the
        // same project selector + secret-skip). Create an entry for EVERY walked file — even one that
        // produced NO surviving artifact (e.g. its only artifact was dedup-merged into another file's
        // canonical survivor) — so it does not look "added" next run. Files that produced artifacts carry
        // them; the rest carry an empty fact list but a correct content hash.
        //
        // Feature 162 (D2 fix): an artifact/link path that the walk does NOT see (a producer that attributes
        // to a LIBRARY-RESOLVED logical name with no on-disk file — e.g. the liquibase plugin's logical
        // master-changelog names) must NOT become a cache key: it would always be classified "deleted" on
        // the next run (a phantom entry) and force a permanent unsupported_edit_class fallback. Such paths
        // belong only to NON-per-file-safe producers (which re-extract fully every run, so their facts are
        // never reloaded from the cache anyway), so dropping them from the keyset is loss-free. We intersect
        // the artifact/link paths with the walked set rather than unioning, keeping the keyset == walk set.
        Map<String, FileFactCache.FileFactEntry> entries = new LinkedHashMap<>();
        for (String relpath : allFiles) {
            String contentHash = observedHashes.get(relpath);
            List<Artifact> fileArtifacts = artifactsByFile.getOrDefault(relpath, List.of());
            List<String> artifactIds = fileArtifacts.stream().map(Artifact::id).toList();
            entries.put(relpath, new FileFactCache.FileFactEntry(contentHash, fileArtifacts,
                    linksByFile.getOrDefault(relpath, List.of()),
                    List.copyOf(producersByFile.getOrDefault(relpath, new LinkedHashSet<>())), artifactIds));
        }
        // Feature 163 (FR-002/FR-005): the persisted resolution-key reverse index, built from the merged
        // per-file consulted keys (closure-fresh + prior non-closure). The closure's correctness basis.
        Map<String, List<String>> resolutionKeyMap = ResolutionKeyIndex.build(consultedResolutionKeysByFile).asMap();
        FileFactCache.CacheHeader header = new FileFactCache.CacheHeader(
                FileFactCache.CACHE_SCHEMA_VERSION, LUCENE_INDEX_SCHEMA_VERSION,
                activePluginIds, profileInputHash, generationId,
                crossFileProducerIds == null ? List.of() : List.copyOf(crossFileProducerIds));
        FileFactCache.save(workspacePath(projectRoot), new FileFactCache.CacheContents(header, entries,
                resolutionKeyMap, boundedLinkTypes == null ? List.of() : boundedLinkTypes,
                unsafePluginSnapshots == null ? Map.of() : unsafePluginSnapshots,
                committedContentFingerprints == null ? Map.of() : committedContentFingerprints,
                committedSnapshotSignature == null ? "" : committedSnapshotSignature,
                clusteringProjectionSignature == null ? "" : clusteringProjectionSignature), cacheSink);
    }

    /**
     * Feature 157: the project-relative source file an artifact was extracted FROM — its primary
     * evidence's {@code sourcePath}, falling back to the path portion of {@code sourceLocation} (a
     * trailing {@code :L<start>-L<end>} suffix is stripped). Returns null when no path is determinable.
     */
    private static String fileOf(Artifact artifact) {
        for (Evidence evidence : artifact.evidence()) {
            String path = evidence.sourcePath();
            if (path != null && !path.isBlank()) {
                return path;
            }
        }
        return stripLineSuffix(artifact.sourceLocation());
    }

    /** Feature 157: the project-relative source file a link was emitted FROM (its primary evidence). */
    private static String fileOf(Link link) {
        for (Evidence evidence : link.evidence()) {
            String path = evidence.sourcePath();
            if (path != null && !path.isBlank()) {
                return path;
            }
        }
        return null;
    }

    /**
     * Feature 157: the set of project-relative files the change-detection walk will see (the same
     * project {@code fileSelector} + {@code secretSkip} {@link ChangeDetector} uses). Used so the fact
     * cache has an entry for EVERY indexed file, keeping change detection symmetric (FR-002).
     *
     * <p>Feature 345 returns an INVENTORY rather than a bare set: the coverage census rides this walk
     * and must never add a second traversal of the project.
     */
    private CoverageCensusProjector.WalkInventory verifyLateInputs(Path projectRoot,
            FileSelector selector, Predicate<String> secretSkip, Map<String, String> observedHashes, String generationId) {
        Set<String> accepted = new LinkedHashSet<>();
        int[] excluded = {0};
        try {
            inputAccess.visit(projectRoot, path -> ChangeDetector.excludedFromWalk(projectRoot, selector, path), file -> {
                String relative = projectRoot.relativize(file).toString().replace(java.io.File.separatorChar, '/');
                if (relative.isEmpty() || ChangeDetector.ownWorkspace(relative)) {
                    return;
                }
                if (secretSkip.test(relative) || !selector.accepts(relative)) {
                    if (Files.isRegularFile(file)) {
                        excluded[0]++;
                    }
                } else if (ChangeDetector.regularFile(projectRoot, file)) {
                    String hash = ChangeDetector.readHash(projectRoot, file, inputAccess);
                    if (!hash.equals(observedHashes.get(relative))) {
                        throw changedInput(relative, observedHashes.containsKey(relative) ? "content" : "inventory",
                                generationId);
                    }
                    accepted.add(relative);
                }
            });
        } catch (IOException | java.io.UncheckedIOException ex) {
            throw ChangeDetector.inputFailure(projectRoot, "enumerate", null, ex);
        }
        observedHashes.keySet().stream().filter(path -> !accepted.contains(path)).sorted().findFirst().ifPresent(path -> {
            throw changedInput(path, "inventory", generationId);
        });
        return new CoverageCensusProjector.WalkInventory(accepted, excluded[0], false);
    }

    private static IndexAttemptFailure changedInput(String path, String observation, String generationId) {
        return new IndexAttemptFailure(new Diagnostic("index.input_changed", DiagnosticSeverity.ERROR,
                "Selected inputs changed during indexing.", List.of(), null, List.of(),
                "Retry indexing when the input is stable.", generationId, "indexing-coordinator",
                Map.of("path", path, "observation", observation)));
    }

    private Set<String> verifiedLegacyWithdrawals(Path root, String generation, List<Artifact> current,
            FileSelector selector, Predicate<String> secretSkip) {
        try {
            IndexingManifest prior = manifestStore.load(manifestPath(root)).orElse(null);
            if (prior == null || !generation.equals(prior.generationId()) || prior.artifactCount() <= current.size()) {
                return Set.of();
            }
            GraphSnapshot snapshot = graphSnapshotStore.load(graphSnapshotPath(root));
            if (!generation.equals(snapshot.graphGenerationId())
                    || !generation.equals(snapshot.artifactGenerationId())) {
                return Set.of();
            }
            Set<String> liveIds = current.stream().map(Artifact::id).collect(java.util.stream.Collectors.toSet());
            Set<String> withdrawn = new LinkedHashSet<>();
            for (Artifact artifact : snapshot.artifacts()) {
                if (!liveIds.contains(artifact.id()) && !artifact.evidence().isEmpty()
                        && artifact.evidence().stream().allMatch(evidence -> {
                            String source = evidence.sourcePath();
                            if (source == null || source.isBlank()) {
                                return false;
                            }
                            Path path = root.resolve(source).normalize();
                            return path.startsWith(root.normalize())
                                    && (secretSkip.test(source) || !selector.accepts(source) || Files.notExists(path));
                        })) {
                    withdrawn.add(artifact.id());
                }
            }
            return withdrawn;
        } catch (RuntimeException ex) {
            return Set.of();
        }
    }

    private static String stripLineSuffix(String sourceLocation) {
        if (sourceLocation == null || sourceLocation.isBlank()) {
            return null;
        }
        int idx = sourceLocation.indexOf(":L");
        return idx >= 0 ? sourceLocation.substring(0, idx) : sourceLocation;
    }

    /**
     * Deduplicates artifacts whose id collides with an earlier one (first occurrence wins,
     * kind-agnostic) and COMPACTS the duplicates into the retained artifact: the dropped
     * occurrences' evidence is merged (capped at {@link #MERGED_EVIDENCE_CAP}) and the total
     * occurrence count is recorded under {@link #DUPLICATE_OCCURRENCES_FIELD}. Each merge
     * emits a bounded-sampled {@value #DUPLICATE_ARTIFACT_MERGED} WARN naming the colliding id
     * with the kept and merged source locations, plus a summary of any omitted samples.
     * Returns the input list unchanged when no collisions are present so the common (clean)
     * case allocates nothing extra.
     */
    /**
     * Feature 355: the status builder to credit a reloaded artifact to when its own producer string is
     * not a plugin id.
     *
     * <p>The artifact was minted by whichever plugin owns the file, and that plugin's id is recorded
     * beside the synthetic producer in the same {@code producerPluginIds} list — the same fact
     * {@link #reloadsEveryCachedArtifact} rests on. Returns that plugin's builder when the file records
     * exactly ONE plugin id, and {@code null} when it records several, because then the owner is
     * genuinely ambiguous and inventing an attribution would be worse than declining one: a wrong
     * per-plugin count is harder to notice than a missing one, and the count is compared against a full
     * rebuild's (162 FR-011).
     */
    private static PluginStatusBuilder soleOwningBuilder(List<String> recordedProducers,
            Map<String, PluginStatusBuilder> buildersByPluginId) {
        PluginStatusBuilder sole = null;
        for (String producer : recordedProducers) {
            PluginStatusBuilder candidate = buildersByPluginId.get(producer);
            if (candidate == null) {
                continue;
            }
            if (sole != null && sole != candidate) {
                return null;
            }
            sole = candidate;
        }
        return sole;
    }

    /**
     * Feature 355 (FR-002/FR-003): may an unchanged file's cached artifacts be reloaded WHOLESALE,
     * without inspecting each artifact's own producer string?
     *
     * <p>Yes exactly when the file records at least one per-file-safe plugin and no UNSAFE one.
     *
     * <p><b>The subtlety is that the recorded list is not what its name says.</b>
     * {@code FileFactEntry.producerPluginIds} is populated from {@code Artifact.producer()}, so it
     * holds producer strings, not plugin ids — and a plugin may mint artifacts under a producer id
     * that is not its own. A rule demanding that every recorded entry BE a per-file-safe plugin id
     * therefore rejects exactly the files this exists to fix. The rule that works uses a fact the two
     * namespaces supply between them: <b>a producer string matching no declared plugin id cannot be
     * an unsafe plugin</b> — it is a synthetic producer minted by whichever plugin owns the file, and
     * that plugin's own safety is already represented in the same list. So an unrecognised producer is
     * ignored, an unsafe plugin id vetoes, and a safe plugin id is required.
     *
     * <p><b>An inactive plugin id cannot reach this.</b> The predicate treats any producer that is not
     * an active plugin id as ignorable, which would be wrong for a producer belonging to a plugin that
     * was active when the cache was written and is not active now — its artifacts would reload though
     * a full rebuild would not mint them. That state is unreachable: the active plugin roster is one
     * of the sections of {@code ProfileInputHash.compute}, so changing it moves the persisted
     * profile-input hash and the run is planned as a FULL REBUILD, which never consults this rule.
     * Stated because the reasoning is not local to this method.
     *
     * <p><b>Two checks are load-bearing rather than defensive.</b> The emptiness check: "no unsafe
     * plugin" is vacuously true of an empty list, so without it an entry with no recorded producers
     * would reload anything at all — the one thing feature 162 exists to prevent. And the
     * "at least one safe plugin" check: without it a list of nothing but unrecognised producers would
     * also pass, having demonstrated no ownership by anything.
     */
    static boolean reloadsEveryCachedArtifact(List<String> recordedProducers, Set<String> safeProducers,
            Collection<String> activePluginIds) {
        if (recordedProducers == null || recordedProducers.isEmpty()) {
            return false;
        }
        boolean anyUnsafePlugin = recordedProducers.stream()
                .anyMatch(producer -> activePluginIds.contains(producer) && !safeProducers.contains(producer));
        boolean anySafePlugin = recordedProducers.stream().anyMatch(safeProducers::contains);
        return !anyUnsafePlugin && anySafePlugin;
    }

    /**
     * Feature 173 (lever a byte-identity): a stable, TOTAL canonical order for the snapshot's artifact
     * union. Post-dedup ids are unique, so {@code id} is a total key — this fully determines the on-disk
     * body order independent of how the union arrived (full per-plugin extraction vs incremental
     * cache-reload-then-extract). Returns a fresh list; the input is left untouched.
     */
    private static List<Artifact> canonicalArtifactOrder(List<Artifact> artifacts) {
        List<Artifact> ordered = new ArrayList<>(artifacts);
        ordered.sort(Comparator.comparing(Artifact::id));
        return ordered;
    }

    /**
     * Feature 173 (lever a byte-identity), made total by feature 462: the snapshot's link union in
     * {@link CanonicalLinkOrder#ORDER}, so the builder's pairwise {@link io.effective.retrieval.core.api.model.Link#merge}
     * runs in an identical sequence in BOTH paths and gives identical merged survivors. Returns a fresh
     * list; the input is left untouched.
     */
    private static List<Link> canonicalLinkOrder(List<Link> links) {
        return CanonicalLinkOrder.sort(links);
    }

    private List<Artifact> deduplicateArtifactsById(List<Artifact> artifacts, List<Diagnostic> globalDiagnostics,
            List<DiagnosticSummary> globalDiagnosticSummaries, String generationId,
            FrameworkSelectionStore frameworkSelectionStore,
            java.util.Optional<io.effective.retrieval.core.api.version.VersionConflictPlan> conflictPlan,
            Set<String> aggregateKinds) {
        // Feature 499 (D3): declared-aggregate contributions are assembled IN PLACE first, so the merge
        // below sees a unique id (no WARN, no count); a contract violation is left to it.
        artifacts = CrossFileAggregateAssembly.assemble(artifacts, aggregateKinds);
        // Feature 157 (D5/FR-005, RISK-5): ORDER-INDEPENDENT dedup in the SHARED (full + incremental)
        // path. The canonical survivor among duplicate ids is the one with the MIN sourceLocation, then
        // the MIN id; merged evidence is ALL occurrences' evidence deterministically SORTED then capped
        // at MERGED_EVIDENCE_CAP AFTER sorting; the 122 band-conflict capture is re-keyed off the
        // canonical survivor. Achieved by processing duplicate ids in a canonical occurrence order
        // (sourceLocation then id) so first-occurrence == canonical survivor regardless of union assembly
        // order. The clean (no-collision) common case still allocates nothing extra (early return below).
        Map<String, Artifact> kept = new LinkedHashMap<>();
        Map<String, List<Evidence>> mergedEvidence = new LinkedHashMap<>();
        Map<String, Integer> occurrenceCounts = new LinkedHashMap<>();
        // Feature 122 (FR-012, D7): PHASE ONE captures, per colliding id, the two disagreeing opaque
        // versionBand values + both bare relpaths — WITHOUT rewriting the survivor here. The reconstruction
        // loop applies the rewrite keyed at min(relpath). Non-conflicting ids keep today's behavior.
        Map<String, BandConflictCapture> bandConflicts = new LinkedHashMap<>();
        DiagnosticBudget budget = new DiagnosticBudget(DUPLICATE_ARTIFACT_MERGED, DUPLICATE_ARTIFACT_SAMPLE_LIMIT);
        // Canonical occurrence order: min sourceLocation, then min id. nullsFirst keeps a null/blank
        // sourceLocation deterministic. This is the SINGLE place arrival order is removed.
        List<Artifact> ordered = new ArrayList<>(artifacts);
        ordered.sort(Comparator
                .comparing((Artifact a) -> a.sourceLocation(),
                        Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(Artifact::id));
        for (Artifact artifact : ordered) {
            Artifact existing = kept.putIfAbsent(artifact.id(), artifact);
            if (existing == null) {
                continue;
            }
            occurrenceCounts.merge(artifact.id(), 1, Integer::sum);
            // The accumulator is seeded once (on the first duplicate) from the canonical survivor's own
            // evidence; it is a shared mutable list so later occurrences of the same id keep appending
            // into it. Because `ordered` is sorted, the evidence is appended in a deterministic order; it
            // is RE-SORTED and capped below (after all occurrences are gathered).
            List<Evidence> accumulated = mergedEvidence.computeIfAbsent(artifact.id(),
                    ignored -> new ArrayList<>(existing.evidence()));
            accumulated.addAll(artifact.evidence());
            budget.record(diagnostic(DUPLICATE_ARTIFACT_MERGED, DiagnosticSeverity.WARN,
                    "Duplicate artifact id " + artifact.id() + " at " + artifact.sourceLocation()
                            + " merged into the occurrence at " + existing.sourceLocation() + ".",
                    generationId), globalDiagnostics::add);
            // Capture a band disagreement for the reconstruction loop (no survivor rewrite here). Keyed off
            // the canonical survivor (`existing`) because `ordered` makes it the min-sourceLocation entry.
            if (conflictPlan.isPresent() && bandConflicts.get(artifact.id()) == null) {
                String survivorBand = bandValue(existing);
                String otherBand = bandValue(artifact);
                if (survivorBand != null && otherBand != null && !survivorBand.equals(otherBand)) {
                    bandConflicts.put(artifact.id(), new BandConflictCapture(existing, artifact));
                }
            }
        }
        if (occurrenceCounts.isEmpty()) {
            return artifacts;
        }
        budget.summary().ifPresent(globalDiagnosticSummaries::add);
        // Feature 122: the budgeted core conflict diagnostic (mirrors the duplicate-merge sampler).
        ArtifactConflictResolver conflictResolver = new ArtifactConflictResolver();
        DiagnosticBudget conflictBudget = conflictPlan
                .map(plan -> new DiagnosticBudget(plan.conflictDiagnosticCode(), FRAMEWORK_VERSION_SAMPLE_LIMIT))
                .orElse(null);
        List<Artifact> result = new ArrayList<>(kept.size());
        for (Artifact artifact : kept.values()) {
            Integer mergedDuplicates = occurrenceCounts.get(artifact.id());
            if (mergedDuplicates == null) {
                result.add(artifact);
                continue;
            }
            Map<String, Object> fields = new LinkedHashMap<>(artifact.fields());
            fields.put(DUPLICATE_OCCURRENCES_FIELD, mergedDuplicates + 1);
            // Feature 157 (D5): deterministically sort the gathered evidence (by sourcePath, lineStart,
            // lineEnd, reason, snippet) then cap at MERGED_EVIDENCE_CAP AFTER sorting — so the survivor's
            // evidence is identical regardless of union assembly order (oracle dimension 3).
            List<Evidence> sortedEvidence = sortAndCapEvidence(mergedEvidence.get(artifact.id()));
            Artifact rebuilt = new Artifact(artifact.id(), artifact.kind(), artifact.module(), artifact.name(),
                    artifact.qualifiedName(), artifact.summary(), artifact.searchableText(),
                    artifact.sourceLocation(), fields, artifact.producer(), artifact.generationId(),
                    sortedEvidence);
            // PHASE TWO: a captured band disagreement rewrites the survivor to the plugin sentinel +
            // path-scope decision (keyed at min(relpath)) and registers the conflict; both original
            // file-scope decisions stay intact in the store.
            BandConflictCapture capture = bandConflicts.get(artifact.id());
            if (capture != null && conflictPlan.isPresent()) {
                io.effective.retrieval.core.api.version.VersionConflictPlan plan = conflictPlan.get();
                Optional<Artifact> resolved = conflictResolver.resolve(rebuilt, capture.other(),
                        frameworkSelectionStore, plan);
                if (resolved.isPresent()) {
                    rebuilt = resolved.get();
                    conflictBudget.record(diagnostic(plan.conflictDiagnosticCode(), DiagnosticSeverity.WARN,
                            "Framework-version conflict for " + artifact.id() + ": bands "
                                    + bandValue(capture.survivor()) + " (" + capture.survivor().sourceLocation()
                                    + ") and " + bandValue(capture.other()) + " (" + capture.other().sourceLocation()
                                    + ") disagree; survivor demoted to the conflict band.",
                            generationId), globalDiagnostics::add);
                }
            }
            result.add(rebuilt);
        }
        if (conflictBudget != null) {
            conflictBudget.summary().ifPresent(globalDiagnosticSummaries::add);
        }
        return result;
    }

    /**
     * Feature 122 (FR-013/014): the production consumer of {@link FrameworkSupportLoader}. Reads the
     * plugin's own {@code META-INF/retrieval-plugin.yml} (from the plugin's class loader, so the right
     * descriptor is matched even with a multi-plugin classpath), parses + validates its
     * {@code frameworkSupport} bands/support-levels, and surfaces any descriptor-validation diagnostics
     * (invalid range / duplicate band id). A missing/unreadable descriptor yields an empty support set.
     */
    private static FrameworkSupportLoader.FrameworkSupport loadFrameworkSupport(RetrievalPlugin plugin,
            String pluginId, FrameworkSupportLoader loader, Consumer<Diagnostic> diagnosticSink) {
        ClassLoader pluginLoader = plugin.getClass().getClassLoader();
        if (pluginLoader == null) {
            pluginLoader = IndexingCoordinator.class.getClassLoader();
        }
        try (var in = pluginLoader.getResourceAsStream("META-INF/retrieval-plugin.yml")) {
            if (in == null) {
                return new FrameworkSupportLoader.FrameworkSupport(List.of());
            }
            String yaml = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            return loader.load(yaml, pluginId, diagnosticSink);
        } catch (IOException | RuntimeException ex) {
            // Resilient: a malformed/unreadable descriptor must not abort indexing.
            return new FrameworkSupportLoader.FrameworkSupport(List.of());
        }
    }

    /**
     * Feature 157 (D5): deterministic merged-evidence ordering for the dedup canonical survivor.
     * Sorts by (sourcePath, lineStart, lineEnd, reason, snippet, producer, confidence) — all
     * null-tolerant — then caps at {@link #MERGED_EVIDENCE_CAP}. The cap is applied AFTER the sort so
     * the kept subset is itself order-independent. Returns an immutable list (never empty: the seed is
     * the survivor's own non-empty evidence).
     */
    private static List<Evidence> sortAndCapEvidence(List<Evidence> evidence) {
        // Feature 499: the rule now lives in core-api, shared with aggregate producers; moved verbatim.
        return io.effective.retrieval.core.api.model.AggregateEvidence.sortAndCap(evidence);
    }

    private static String bandValue(Artifact artifact) {
        // Feature 122 (C-01): version fields only ever ride a plugin-stamped artifact's open fields map
        // (e.g. jpa.entity). A db.table artifact is never stamped, so it carries no versionBand here and is
        // never demoted — no active "strip" step is needed (FR-009, D12).
        Object band = artifact.fields().get("versionBand");
        return band instanceof String s && !s.isBlank() ? s : null;
    }

    /** Feature 122 (D7): PHASE-ONE capture of a same-id band disagreement for the reconstruction loop. */
    private record BandConflictCapture(Artifact survivor, Artifact other) {
    }

    private static final class PluginStatusBuilder {
        private final RetrievalPlugin plugin;
        private final List<Diagnostic> diagnostics = new ArrayList<>();
        private final List<DiagnosticSummary> diagnosticSummaries = new ArrayList<>();
        private final Set<String> aggregateKinds;
        private final Set<String> countedAggregateIds = new java.util.HashSet<>();
        private int artifactCount;
        private int linkCount;
        private int failures;

        private PluginStatusBuilder(RetrievalPlugin plugin, String generationId, Set<String> aggregateKinds) {
            this.plugin = plugin;
            this.aggregateKinds = aggregateKinds == null ? Set.of() : aggregateKinds;
        }

        private RetrievalPlugin plugin() {
            return plugin;
        }

        private String pluginId() {
            return descriptor().id();
        }

        private void addArtifacts(List<Artifact> artifacts) {
            artifactCount += CrossFileAggregateAssembly.countRecords(artifacts, aggregateKinds, countedAggregateIds);
        }

        private void addLinks(List<Link> links) {
            linkCount += links == null ? 0 : links.size();
        }

        private void addDiagnostics(List<Diagnostic> diagnostics) {
            this.diagnostics.addAll(diagnostics == null ? List.of() : diagnostics);
        }

        private void addDiagnosticSummaries(List<DiagnosticSummary> summaries) {
            this.diagnosticSummaries.addAll(summaries == null ? List.of() : summaries);
        }

        private void addFailure(Diagnostic diagnostic) {
            failures++;
            diagnostics.add(diagnostic);
        }

        private PluginStatus build() {
            PluginRunStatus status = failures == 0
                    ? PluginRunStatus.COMPLETED
                    : artifactCount == 0 && linkCount == 0 ? PluginRunStatus.FAILED : PluginRunStatus.PARTIAL;
            return new PluginStatus(pluginId(), descriptor().version(), status, artifactCount, linkCount, diagnostics,
                    mergeDiagnosticSummaries(diagnosticSummaries));
        }

        private PluginDescriptor descriptor() {
            return Optional.ofNullable(plugin.descriptor()).orElseThrow();
        }
    }
}
