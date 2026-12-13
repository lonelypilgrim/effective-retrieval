package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.file.Path;
import java.util.List;

/**
 * Feature 107 (FR-005/FR-008): the SHARED, surface-agnostic reader that turns the active on-disk
 * {@link IndexingManifest} into a manifest-derived {@code index_status} payload. Both the MCP facade and the
 * CLI facade delegate their {@code index_status}/{@code switch_project} status build to this one component
 * (MCP/CLI parity, constitution V) so the two surfaces report identical generation, freshness, diagnostics,
 * and validation-summary counts for the same manifest. Offline + best-effort: an absent/unreadable manifest
 * yields a bounded {@code NOT_INDEXED} status with {@code index.not_indexed}; never throws.
 */
public class ManifestStatusReader {
    private final IndexingManifestStore manifestStore;
    private final ManifestValidationSummaryMapper summaryMapper;

    public ManifestStatusReader() {
        this(new IndexingManifestStore(), new ManifestValidationSummaryMapper());
    }

    public ManifestStatusReader(IndexingManifestStore manifestStore, ManifestValidationSummaryMapper summaryMapper) {
        this.manifestStore = manifestStore;
        this.summaryMapper = summaryMapper;
    }

    /**
     * Feature 264 (T004): the three states a manifest read can resolve to for the {@code linkResolution}
     * aggregate. ABSENT = no manifest on disk (not-indexed). CORRUPT = a present manifest that could not be
     * loaded/mapped (unparseable, or a reconciliation-invalid manifest whose constructor rejected it).
     * PRESENT = a loadable manifest with its {@link IndexingValidationSummary}.
     */
    public enum ManifestSummaryKind {
        ABSENT,
        CORRUPT,
        PUBLICATION_INCOMPLETE,
        PRESENT
    }

    /**
     * Feature 264 (T004): the lean, surface-agnostic manifest-summary read used by {@code quality_report} to
     * compute the {@code linkResolution} block. Carries the {@link ManifestSummaryKind} discriminator and the
     * {@link IndexingValidationSummary} (non-null only when {@link #kind()} is
     * {@link ManifestSummaryKind#PRESENT}).
     */
    public record ManifestSummarySource(ManifestSummaryKind kind, IndexingValidationSummary summary,
            boolean lacksPersistedSummary) {
        public ManifestSummarySource {
            java.util.Objects.requireNonNull(kind, "kind");
            if ((kind == ManifestSummaryKind.PRESENT) == (summary == null)) {
                throw new IllegalArgumentException(
                        "summary must be present iff kind == PRESENT (kind=" + kind + ")");
            }
            if (kind != ManifestSummaryKind.PRESENT && lacksPersistedSummary) {
                throw new IllegalArgumentException(
                        "lacksPersistedSummary is only meaningful when kind == PRESENT");
            }
        }

        static ManifestSummarySource absent() {
            return new ManifestSummarySource(ManifestSummaryKind.ABSENT, null, false);
        }

        static ManifestSummarySource corrupt() {
            return new ManifestSummarySource(ManifestSummaryKind.CORRUPT, null, false);
        }

        static ManifestSummarySource present(IndexingValidationSummary summary, boolean lacksPersistedSummary) {
            return new ManifestSummarySource(ManifestSummaryKind.PRESENT, summary, lacksPersistedSummary);
        }
    }

    /**
     * Feature 264 (T004): load the active on-disk manifest for {@code root} and map it to its
     * {@link IndexingValidationSummary}, distinguishing ABSENT / CORRUPT / PRESENT. Unlike
     * {@link #manifestDerived(Path, String, String)} this deliberately does NOT apply the compatibility
     * fingerprint gate — {@code quality_report} wants the raw summary counts regardless of Lucene/engine
     * compatibility (an incompatible index still has a truthful generated/graph split). Never throws: a
     * present-but-unparseable manifest, OR a reconciliation-invalid manifest whose constructor/mapper
     * rejects it at load, is classified CORRUPT (the production origin of the agent-visible
     * {@code manifest-corrupt} reason, FR-006/FR-014).
     */
    public ManifestSummarySource validationSummaryForRoot(Path root) {
        Path manifestPath = IndexingCoordinator.manifestPath(root);
        IndexingManifest manifest;
        try {
            manifest = manifestStore.load(manifestPath).orElse(null);
        } catch (RuntimeException ex) {
            // Present-but-unloadable: unparseable JSON, or a constructor-rejected (e.g. graph > generated)
            // manifest. Disambiguate from absent the same way manifestDerived does — only an existing file
            // can be corrupt; a missing file is ABSENT.
            return java.nio.file.Files.exists(manifestPath)
                    ? ManifestSummarySource.corrupt()
                    : ManifestSummarySource.absent();
        }
        if (GenerationPublication.hasReceipt(root) && GenerationPublication.inspect(root, manifest).incomplete()) {
            return new ManifestSummarySource(ManifestSummaryKind.PUBLICATION_INCOMPLETE, null, false);
        }
        if (manifest == null) {
            return ManifestSummarySource.absent();
        }
        try {
            return ManifestSummarySource.present(summaryMapper.toSummary(manifest),
                    summaryMapper.lacksPersistedSummary(manifest));
        } catch (RuntimeException ex) {
            // Defensive: a manifest that loaded but whose mapping to a summary violates an invariant is
            // surfaced as CORRUPT rather than propagated (the boundary must never throw at quality_report).
            return ManifestSummarySource.corrupt();
        }
    }

    /** Bounded NOT_INDEXED status with a coded {@code index.not_indexed} diagnostic (no fabricated summary). */
    public RetrievalStatus notIndexed(String message) {
        return RetrievalStatus.async("NOT_INDEXED", null, null, null, null, "NOT_INDEXED",
                java.time.Instant.now(), null, null, null, 0,
                List.of(diagnostic("index.not_indexed", DiagnosticSeverity.WARN, message)), null);
    }

    /** Bounded NOT_INDEXED status carrying {@code index.switch_failed} (used by a failed switch_project). */
    public RetrievalStatus switchFailed(Path requestedRoot) {
        return RetrievalStatus.async("NOT_INDEXED", requestedRoot.toString(), null, null, null, "NOT_INDEXED",
                java.time.Instant.now(), null, null, null, 0,
                List.of(diagnostic(IndexDiagnosticCodes.SWITCH_FAILED, DiagnosticSeverity.WARN,
                        "No FRESH on-disk index exists at " + requestedRoot + "; the active project binding "
                                + "is unchanged. Index this project before switching to it.")), null);
    }

    /**
     * Builds a manifest-derived SUCCEEDED status for {@code root}. Returns {@code Optional.empty()} when no
     * manifest is present/readable (the caller then renders its NOT_INDEXED status). When present, the entire
     * payload (generation, freshness, validationSummary, diagnostics) comes from the manifest; an older
     * manifest lacking the persisted summary fields adds {@code index.manifest_summary_unavailable}; the
     * supplied {@code asyncGenerationId}/{@code asyncJobId} (nullable; the CLI passes null) drive the 104
     * {@code index.generation_mismatch} WARN when the last-requested async generation differs.
     */
    public java.util.Optional<RetrievalStatus> manifestDerived(Path root, String asyncGenerationId,
                                                               String asyncJobId) {
        Path manifestPath = IndexingCoordinator.manifestPath(root);
        IndexingManifest manifest;
        try {
            manifest = manifestStore.load(manifestPath).orElse(null);
        } catch (RuntimeException ex) {
            // Feature 174 (FR-014): disambiguate corrupt from absent. A present-but-unparseable manifest is
            // INCOMPATIBLE/corrupt-metadata (never masked as NOT_INDEXED); only an ABSENT file → empty
            // Optional → the caller renders NOT_INDEXED.
            if (java.nio.file.Files.exists(manifestPath)) {
                return java.util.Optional.of(incompatibleStatus(root,
                        IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_CORRUPT,
                        IndexDiagnosticCodes.INCOMPATIBLE_COMPONENT_MANIFEST,
                        "", "", "", "", "",
                        "Stored index manifest is corrupt or unparseable."));
            }
            return java.util.Optional.empty();
        }
        if (manifest == null) {
            var publication = GenerationPublication.inspect(root, null);
            return publication.incomplete()
                    ? java.util.Optional.of(GenerationPublication.unavailable(root, publication))
                    : java.util.Optional.empty();
        }
        // Feature 174 (FR-013): compare the sidecar fingerprint the manifest already carries; a non-COMPATIBLE
        // verdict returns INCOMPATIBLE (not FRESH from mere manifest existence) so the MCP indexStatus(Path)
        // auto-bind fast path cannot report FRESH for an incompatible index.
        CompatibilityFingerprint current = CompatibilityFingerprint.current();
        CompatibilityFingerprint stored = manifest.fingerprint();
        CompatibilityVerdict.Category verdict = CompatibilityVerdict.evaluate(current, stored);
        if (verdict != CompatibilityVerdict.Category.COMPATIBLE) {
            return java.util.Optional.of(incompatibleFromVerdict(root, verdict, current, stored));
        }
        var publication = GenerationPublication.inspect(root, manifest);
        if (publication.incomplete()) {
            return java.util.Optional.of(GenerationPublication.unavailable(root, publication));
        }
        String generation = publication.generation();
        if (publication.degradedExtraction()) {
            return java.util.Optional.of(RetrievalStatus.async("FAILED", root.toString(), asyncJobId,
                    generation, generation, "PARTIAL", java.time.Instant.now(), null, null, null, 0,
                    manifest.diagnostics(), null));
        }
        IndexingValidationSummary summary = summaryMapper.toSummary(manifest);
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(manifest.diagnostics());
        if (summaryMapper.lacksPersistedSummary(manifest)) {
            diagnostics.add(diagnostic(IndexDiagnosticCodes.MANIFEST_SUMMARY_UNAVAILABLE, DiagnosticSeverity.WARN,
                    "The active on-disk manifest predates the persisted validation-summary fields; re-index "
                            + "to populate link counts, active plugins, and elapsed time."));
        }
        if (asyncGenerationId != null && !asyncGenerationId.equals(generation)) {
            diagnostics.add(generationMismatch(generation, asyncGenerationId, asyncJobId));
        }
        // Feature 345 (T038): the SAME serve-time overlay RetrievalService.status() applies, on the
        // other construction that derives a status from a persisted manifest. Naming only the two
        // RetrievalService returns would have shipped the demotion where no agent looks: this reader is
        // what MCP `manage_project_index action=inspect` actually renders in async (production) wiring,
        // and it hard-codes "FRESH" from mere manifest presence. The verdict is built by
        // CoverageVerdictEvaluator — the single producer — and only overlaid here.
        CoverageVerdictEvaluator.Verdict coverage = CoverageVerdictEvaluator.evaluate(manifest);
        diagnostics.addAll(coverage.diagnostics());
        // Feature 345 (T060): the completeness group and the census summary ride this construction too.
        // RetrievalStatus.async defaults both to null, so building through it alone would publish
        // UNKNOWN on the very surface MCP `action=inspect` renders in production wiring — the payload an
        // agent polls — while RetrievalService.status() published the real ratio for the same manifest.
        return java.util.Optional.of(new RetrievalStatus(generation, generation,
                CoverageVerdictEvaluator.aggregate("FRESH", coverage), diagnostics, "SUCCEEDED",
                root.toString(), asyncJobId, null, null, null, null, 0L, summary,
                coverage.completeness(), coverage.censusSummary()));
    }

    private Diagnostic generationMismatch(String activeGeneration, String asyncGeneration, String jobId) {
        return new Diagnostic(IndexDiagnosticCodes.GENERATION_MISMATCH, DiagnosticSeverity.WARN,
                "Active on-disk index generation " + activeGeneration + " differs from the last requested "
                        + "async index job generation " + asyncGeneration + " (jobId " + jobId + "); "
                        + "search and cluster use the active generation.",
                List.of(), null, List.of(),
                "The on-disk index was re-indexed out-of-band (e.g. a CLI reindex). Re-run index_project "
                        + "via MCP to align the async job state if you need it to match.",
                activeGeneration, "mcp-retrieval-facade",
                java.util.Map.of("activeGeneration", activeGeneration,
                        "lastRequestedJobGeneration", asyncGeneration == null ? "" : asyncGeneration,
                        "jobId", jobId == null ? "" : jobId));
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                "Call index_project / switch_project with a projectRoot to bind or reuse a stored index.",
                "not-indexed", "manifest-status-reader");
    }

    /**
     * Feature 174 (FR-013): builds the manifest-derived INCOMPATIBLE status from the verdict + expected/found
     * fingerprint fields (source=manifest-fingerprint, mirroring the loadStoredIndex pre-open gate so both
     * surfaces report identical structured detail — FR-008 parity).
     */
    private RetrievalStatus incompatibleFromVerdict(Path root, CompatibilityVerdict.Category verdict,
            CompatibilityFingerprint current, CompatibilityFingerprint stored) {
        String category = CompatibilityVerdict.categoryDetail(verdict);
        String foundEngine = stored == null ? "" : nullToEmpty(stored.engineIndexSchemaVersion());
        String foundLucene = stored == null ? "" : nullToEmpty(stored.luceneMajorMinor());
        String foundProducer = stored == null ? "" : nullToEmpty(stored.producerBuild());
        String message = "Stored index is incompatible (" + category + "): expected Lucene "
                + current.luceneMajorMinor() + " / engine-schema " + current.engineIndexSchemaVersion()
                + ", found Lucene " + (foundLucene.isEmpty() ? "<none>" : foundLucene)
                + " / engine-schema " + (foundEngine.isEmpty() ? "<none>" : foundEngine) + ".";
        return incompatibleStatus(root, category, IndexDiagnosticCodes.INCOMPATIBLE_COMPONENT_LUCENE,
                current.engineIndexSchemaVersion(), foundEngine,
                current.luceneMajorMinor(), foundLucene, foundProducer, message);
    }

    private RetrievalStatus incompatibleStatus(Path root, String category, String component,
            String expectedEngine, String foundEngine, String expectedLucene, String foundLucene,
            String foundProducer, String message) {
        // Feature 174 (SC-004): the inner Diagnostic/details are built by the ONE shared canonical builder
        // (CompatibilityVerdict.incompatibleDiagnostic) so this manifest-derived fast path stays
        // field-for-field identical to the RetrievalService pre-open gate. Only the outer
        // RetrievalStatus.async wrapper and the producer attribution ("manifest-status-reader") are local.
        Diagnostic diagnostic = CompatibilityVerdict.incompatibleDiagnostic(category, component,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_MANIFEST_FINGERPRINT,
                expectedEngine, foundEngine, expectedLucene, foundLucene, foundProducer, message,
                "manifest-status-reader");
        return RetrievalStatus.async("INCOMPATIBLE", root.toString(), null, null, null, "INCOMPATIBLE",
                java.time.Instant.now(), null, null, null, 0, List.of(diagnostic), null);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
