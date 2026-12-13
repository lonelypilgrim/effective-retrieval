package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Feature 157 (T021): the full-rebuild oracle harness. Builds a real {@link IndexingCoordinator} over
 * a project tree with the supplied plugins, runs an index, and captures the result as a comparable
 * value over the 5 oracle dimensions (D9/FR-014):
 *
 * <ol>
 *   <li>artifact-id SET;</li>
 *   <li>per-id canonical survivor (sourceLocation, dupOccurrenceCount, name/qn/kind/module, fields);</li>
 *   <li>merged-evidence canonical sorted list (cap 8);</li>
 *   <li>post-dangling-drop snapshot LINK set (id,type,sourceId,targetId,confidence,reason,evidence);</li>
 *   <li>merged-link FIELD parity for colliding {@code sourceId|type|targetId} keys.</li>
 * </ol>
 *
 * <p>generationId + timestamps are EXCLUDED from comparison (they legitimately differ per run).
 */
public final class IncrementalOracleHarness {

    private IncrementalOracleHarness() {
    }

    /** A comparable capture of one index run's graph (5 oracle dimensions). */
    public record IndexCapture(
            Map<String, ArtifactView> artifactsById,
            Map<String, LinkView> linksByKey) {
    }

    /** Dimensions 1-3: the canonical survivor + its sorted merged evidence. */
    public record ArtifactView(
            String id, String kind, String module, String name, String qualifiedName,
            String sourceLocation, Object duplicateOccurrenceCount, Map<String, Object> fields,
            List<String> evidence) {
    }

    /** Dimensions 4-5: the post-dangling-drop snapshot link + its merged fields. */
    public record LinkView(
            String key, String type, String sourceId, String targetId, String confidence,
            String reason, List<String> evidence, Map<String, Object> fields) {
    }

    /** Which path a re-index run actually took (asserted by the oracle to prove the mechanism). */
    public enum RunType { INCREMENTAL_REINDEX, INCREMENTAL_FALLBACK, NOOP, UNKNOWN }

    /**
     * Classifies which path {@code manifest} took by its terminal incremental diagnostic. The oracle
     * asserts this so a "passing" comparison cannot silently be a full-vs-full run that proves nothing
     * about the incremental path.
     */
    public static RunType runType(IndexingManifest manifest) {
        boolean reindex = manifest.diagnostics().stream()
                .anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_REINDEX));
        boolean fallback = manifest.diagnostics().stream()
                .anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_FALLBACK));
        boolean noop = manifest.diagnostics().stream()
                .anyMatch(d -> d.code().equals(IndexDiagnosticCodes.INCREMENTAL_NOOP));
        if (reindex) {
            return RunType.INCREMENTAL_REINDEX;
        }
        if (fallback) {
            return RunType.INCREMENTAL_FALLBACK;
        }
        if (noop) {
            return RunType.NOOP;
        }
        return RunType.UNKNOWN;
    }

    /** Runs a FULL or incremental index (the coordinator auto-selects based on the on-disk cache). */
    public static IndexingManifest index(Path projectRoot, List<RetrievalPlugin> plugins) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        return new IndexingCoordinator(search, graphStore, manifestStore, plugins).index(projectRoot);
    }

    /**
     * Feature 162 (T010): like {@link #index} but wires the REAL clustering step (the no-op default
     * leaves clustering inert in tests). The coordinator still gates execution on
     * {@code pluginSettings.clustering.enabled} at index time, so the project profile controls it.
     */
    public static IndexingManifest indexWithClustering(Path projectRoot, List<RetrievalPlugin> plugins) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        IndexingCoordinator coordinator = new IndexingCoordinator(search, new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins);
        coordinator.setClusterStep(new io.effective.retrieval.cluster.core.DefaultClusterIndexingStep(
                io.effective.retrieval.cluster.core.ClusteringLinkScope.frozen(),
                io.effective.retrieval.cluster.core.ClusteringConfig.defaults()));
        return coordinator.index(projectRoot);
    }

    /**
     * Feature 164: the per-plugin decision the run made for each UNSAFE plugin — SKIP (reused N prior
     * artifacts) vs RE-EXTRACT — read from the per-plugin {@code PluginStatus.diagnostics()}. A plugin id
     * maps to a {@link UnsafeDecision} so a test can assert skip-vs-re-extract per plugin with exact counts.
     */
    public record UnsafeDecision(String pluginId, boolean skipped, int reusedArtifactCount) {
    }

    /**
     * Feature 164 (T011): per-plugin skip/re-extract decision codes for this run, keyed by plugin id.
     * Built from each {@link io.effective.retrieval.core.api.model.PluginStatus}'s diagnostics
     * ({@code index.unsafe_plugin_reextraction_skipped} / {@code index.unsafe_plugin_reextracted}). A
     * plugin absent from the map emitted neither (e.g. a per-file-safe plugin, or a full rebuild).
     */
    public static Map<String, UnsafeDecision> unsafeDecisions(IndexingManifest manifest) {
        Map<String, UnsafeDecision> decisions = new TreeMap<>();
        for (var status : manifest.pluginStatuses()) {
            for (var d : status.diagnostics()) {
                if (d.code().equals(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTION_SKIPPED)) {
                    Object count = d.details().get("reusedArtifactCount");
                    int reused = count instanceof Number n ? n.intValue() : -1;
                    decisions.put(status.pluginId(), new UnsafeDecision(status.pluginId(), true, reused));
                } else if (d.code().equals(IndexDiagnosticCodes.UNSAFE_PLUGIN_REEXTRACTED)) {
                    decisions.putIfAbsent(status.pluginId(),
                            new UnsafeDecision(status.pluginId(), false, 0));
                }
            }
        }
        return decisions;
    }

    /** The set of plugin ids that SKIPPED re-extraction this run (FR-009). */
    public static java.util.Set<String> skippedPluginIds(IndexingManifest manifest) {
        return unsafeDecisions(manifest).values().stream()
                .filter(UnsafeDecision::skipped)
                .map(UnsafeDecision::pluginId)
                .collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    /** The set of plugin ids that RE-EXTRACTED this run (an in-domain change or no reusable snapshot). */
    public static java.util.Set<String> reextractedPluginIds(IndexingManifest manifest) {
        return unsafeDecisions(manifest).values().stream()
                .filter(d -> !d.skipped())
                .map(UnsafeDecision::pluginId)
                .collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    /**
     * Feature 164 (T041): the per-plugin diagnostics (FIELD granularity) for one plugin in a manifest,
     * EXCLUDING the run-mechanism 164/incremental codes, so a skipped plugin's reused extraction
     * diagnostics can be compared field-for-field (incl. the re-stamped generationId) against a full
     * rebuild's. Returned sorted by code for a stable comparison.
     */
    public static List<DiagnosticView> pluginDiagnostics(IndexingManifest manifest, String pluginId) {
        return manifest.pluginStatuses().stream()
                .filter(s -> s.pluginId().equals(pluginId))
                .flatMap(s -> s.diagnostics().stream())
                .filter(d -> !d.code().startsWith("index.unsafe_plugin")
                        && !d.code().startsWith("index.incremental")
                        && !d.code().startsWith("index.bounded_relink"))
                .map(d -> new DiagnosticView(d.code(), d.severity().name(), d.message(),
                        d.sourceLocation(), d.recommendedAction(), d.generationId(), d.producer(),
                        new TreeMap<>(d.details())))
                .sorted(Comparator.comparing(DiagnosticView::code).thenComparing(DiagnosticView::message))
                .collect(Collectors.toList());
    }

    /** A field-granularity comparable view of one diagnostic (T041, plan-critique C2). */
    public record DiagnosticView(
            String code, String severity, String message, String sourceLocation,
            String recommendedAction, String generationId, String producer, Map<String, Object> details) {
    }

    /** Loads the persisted snapshot for {@code projectRoot} and captures the comparable view. */
    public static IndexCapture capture(Path projectRoot) {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        Map<String, ArtifactView> artifacts = new TreeMap<>();
        for (Artifact a : snapshot.artifacts()) {
            artifacts.put(a.id(), new ArtifactView(a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(),
                    a.sourceLocation(), a.fields().get("duplicateOccurrenceCount"),
                    new TreeMap<>(a.fields()), evidenceStrings(a)));
        }
        Map<String, LinkView> links = new TreeMap<>();
        for (Link l : snapshot.linksUnboundedScan()) {
            String key = l.sourceId() + "|" + l.type() + "|" + l.targetId();
            links.put(key, new LinkView(key, l.type(), l.sourceId(), l.targetId(),
                    l.confidence().name(), l.reason(), linkEvidenceStrings(l), new TreeMap<>(l.fields())));
        }
        return new IndexCapture(artifacts, links);
    }

    /**
     * Feature 165 (T010): a LUCENE-SERVED read-back capture — for each id in the persisted graph snapshot,
     * read the SERVED (committed) Lucene artifact and record a comparable view INCLUDING the per-doc
     * {@code generationId} (which the graph-snapshot {@link #capture} also carries, but the Lucene served
     * path is the one the per-doc provenance semantic actually lives on, and the only one that proves the
     * written-id set via gen). The {@code generationId} is captured here EXPLICITLY (unlike the snapshot
     * {@link IndexCapture} which excludes it from comparison) so a test can assert changed-id == run gen
     * and unchanged-id == prior gen, and derive the written-id set.
     */
    public static Map<String, ServedView> captureServed(Path projectRoot) {
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        Map<String, ServedView> served = new TreeMap<>();
        for (Artifact a : snapshot.artifacts()) {
            Artifact s = search.getById(a.id()).orElse(null);
            if (s == null) {
                served.put(a.id(), null);
                continue;
            }
            served.put(s.id(), new ServedView(s.id(), s.kind(), s.module(), s.name(), s.qualifiedName(),
                    s.sourceLocation(), s.summary(), s.searchableText(),
                    s.fields().get("duplicateOccurrenceCount"), new TreeMap<>(s.fields()),
                    servedEvidenceStrings(s), s.generationId()));
        }
        return served;
    }

    /** The COMMIT (index-level) generation served by the persisted Lucene index — the freshness pointer. */
    public static String servedCommitGeneration(Path projectRoot) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(IndexingCoordinator.workspacePath(projectRoot));
        return search.currentGenerationId().orElse(null);
    }

    /**
     * Feature 165 (T010/FR-012): the set of ids whose SERVED per-doc generationId equals {@code runGen} —
     * the documents re-written this run (a changed/added/survivor doc gets the run gen; an unchanged doc
     * keeps its prior gen). Deterministic (TreeSet). This is the test view of the applyIncremental
     * written-id seam, derived from the served index (the per-doc provenance semantic).
     */
    public static java.util.Set<String> writtenIdSet(Path projectRoot, String runGen) {
        java.util.Set<String> written = new java.util.TreeSet<>();
        captureServed(projectRoot).forEach((id, view) -> {
            if (view != null && runGen != null && runGen.equals(view.generationId())) {
                written.add(id);
            }
        });
        return written;
    }

    /** A Lucene-served comparable view of one artifact INCLUDING its per-doc generationId (165 T010). */
    public record ServedView(
            String id, String kind, String module, String name, String qualifiedName,
            String sourceLocation, String summary, String searchableText, Object duplicateOccurrenceCount,
            Map<String, Object> fields, List<String> evidence, String generationId) {

        /** The served view with the per-doc generationId BLANKED — the byte-identity comparable (FR-005). */
        public ServedView withoutGeneration() {
            return new ServedView(id, kind, module, name, qualifiedName, sourceLocation, summary,
                    searchableText, duplicateOccurrenceCount, fields, evidence, "<gen-excluded>");
        }
    }

    private static List<String> servedEvidenceStrings(Artifact a) {
        return a.evidence().stream()
                .map(e -> e.producer() + "|" + e.sourcePath() + "|" + e.lineStart() + "|" + e.lineEnd()
                        + "|" + e.snippet() + "|" + e.reason() + "|" + e.confidence())
                .sorted()
                .collect(Collectors.toList());
    }

    /** All served views with per-doc generationId excluded — the whole-corpus byte-identity comparable. */
    public static Map<String, ServedView> captureServedGenExcluded(Path projectRoot) {
        Map<String, ServedView> out = new TreeMap<>();
        captureServed(projectRoot).forEach((id, view) ->
                out.put(id, view == null ? null : view.withoutGeneration()));
        return out;
    }

    private static List<String> evidenceStrings(Artifact a) {
        return a.evidence().stream()
                .map(e -> e.producer() + "|" + e.sourcePath() + "|" + e.lineStart() + "|" + e.lineEnd()
                        + "|" + e.snippet() + "|" + e.reason() + "|" + e.confidence())
                .sorted()
                .collect(Collectors.toList());
    }

    private static List<String> linkEvidenceStrings(Link l) {
        return l.evidence().stream()
                .map(e -> e.producer() + "|" + e.sourcePath() + "|" + e.lineStart() + "|" + e.lineEnd()
                        + "|" + e.snippet() + "|" + e.reason() + "|" + e.confidence())
                .sorted()
                .collect(Collectors.toList());
    }

    /** Recursively copies a project tree (EXCLUDING the {@code .effective-retrieval} workspace). */
    public static void copyTreeExcludingWorkspace(Path source, Path target) throws IOException {
        try (Stream<Path> walk = Files.walk(source)) {
            List<Path> paths = walk.collect(Collectors.toCollection(ArrayList::new));
            paths.sort(Comparator.naturalOrder());
            for (Path p : paths) {
                Path rel = source.relativize(p);
                if (rel.toString().startsWith(".effective-retrieval")) {
                    continue;
                }
                Path dest = target.resolve(rel.toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dest);
                } else {
                    Files.createDirectories(dest.getParent());
                    Files.copy(p, dest);
                }
            }
        }
    }

    /** Convenience: build a per-run plugin list (fresh instances). */
    public static List<RetrievalPlugin> nodePlugins() {
        return List.of(new NodeFixturePlugin());
    }

    /** A normalized string snapshot for assertion diffing of one dimension. */
    public static Map<String, Object> asComparableMap(IndexCapture capture) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("artifacts", capture.artifactsById());
        out.put("links", capture.linksByKey());
        return out;
    }

    /**
     * Feature 163 (T004 OQ2): the SIXTH oracle dimension for the package-emptying (i) test. The 5-dim
     * {@link #capture} compares the artifact + snapshot-link sets, which a UNRESOLVED↔IGNORED diagnostic-
     * only flip (no link in either state) does NOT cover. This captures the manifest's diagnostic CODE
     * multiset (sorted), so (i) can assert the diagnostic set is byte-equal between bounded and full
     * (generationId-bearing fields are excluded — only the codes are compared).
     */
    public static List<String> diagnosticCodes(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .map(d -> d.code())
                .filter(IncrementalOracleHarness::isComparableDiagnosticCode)
                .sorted()
                .collect(Collectors.toList());
    }

    /**
     * The diagnostic codes that are STABLE between an incremental and a fresh full rebuild (the oracle
     * comparable set). Run-mechanism codes (incremental reindex/fallback/noop + the 163 bounded-relink
     * acceleration codes) legitimately differ — a bounded incremental emits them, a full rebuild does not
     * — so they are EXCLUDED, mirroring how generationId/timestamps are excluded from the 5-dim compare.
     */
    private static boolean isComparableDiagnosticCode(String code) {
        return !code.startsWith("index.incremental") && !code.startsWith("index.bounded_relink");
    }

    /**
     * Feature 163 (D6): harvests the coordinator's NAMED closure-membership INFO log so a test can assert
     * which files the bounded extractor re-parsed (the closure) — proving an unchanged file A WAS pulled
     * in (SC-001) and that a localized body edit's closure is materially smaller than the tree (tightness),
     * NOT a trivial re-parse-all pass. Mirrors the latency test's component-split log harvester.
     */
    public static final class BoundedRelinkProbe implements AutoCloseable {
        private static final java.util.regex.Pattern CLOSURE =
                java.util.regex.Pattern.compile("closure: size=(\\d+) files=\\[(.*?)\\]");
        private final java.util.logging.Logger logger;
        private final java.util.logging.Handler handler;
        private volatile java.util.List<String> lastClosure;
        private volatile int lastSize = -1;

        private BoundedRelinkProbe(java.util.logging.Logger logger, java.util.logging.Handler handler) {
            this.logger = logger;
            this.handler = handler;
        }

        public static BoundedRelinkProbe install() {
            java.util.logging.Logger logger = java.util.logging.Logger.getLogger(
                    "io.effective.retrieval.core.runtime.index.IndexingCoordinator.boundedRelink");
            logger.setLevel(java.util.logging.Level.INFO);
            BoundedRelinkProbe[] box = new BoundedRelinkProbe[1];
            java.util.logging.Handler h = new java.util.logging.Handler() {
                @Override
                public void publish(java.util.logging.LogRecord record) {
                    java.util.regex.Matcher m = CLOSURE.matcher(record.getMessage());
                    if (m.find() && box[0] != null) {
                        box[0].lastSize = Integer.parseInt(m.group(1));
                        String files = m.group(2).trim();
                        box[0].lastClosure = files.isEmpty() ? List.of()
                                : java.util.Arrays.stream(files.split(",\\s*")).collect(Collectors.toList());
                    }
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            logger.addHandler(h);
            BoundedRelinkProbe probe = new BoundedRelinkProbe(logger, h);
            box[0] = probe;
            return probe;
        }

        public void reset() {
            lastClosure = null;
            lastSize = -1;
        }

        /** The files in the most recent bounded-relink closure (empty Optional if none was emitted). */
        public java.util.Optional<List<String>> lastClosure() {
            return java.util.Optional.ofNullable(lastClosure);
        }

        public int lastSize() {
            return lastSize;
        }

        @Override
        public void close() {
            logger.removeHandler(handler);
        }
    }
}
