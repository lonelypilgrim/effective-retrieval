package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import java.util.List;
import java.util.Map;

/**
 * On-disk per-project indexing manifest.
 *
 * <p>Feature 107: extended to persist the validation-summary fields that were previously available only on
 * the in-memory async-job state ({@code linkCount}, {@code linkTypeCounts}, {@code activePlugins},
 * {@code elapsedMillis}), so {@code index_status} can rebuild an {@code IndexingValidationSummary} entirely
 * from the active on-disk manifest. The pre-public contract waiver (owner 2026-06-02) applies: these fields
 * are added in place with no version bump — re-index instead of migrating; an older on-disk manifest that
 * lacks them simply defaults to {@code linkCount==0} / empty maps+lists and is flagged by the status path.
 */
public record IndexingManifest(
        String generationId,
        int artifactCount,
        Map<String, Integer> kindCounts,
        List<PluginStatus> pluginStatuses,
        List<Diagnostic> diagnostics,
        List<DiagnosticSummary> diagnosticSummaries,
        String completedAt,
        Map<String, Integer> rootOriginCounts,
        Map<String, List<String>> profileRoots,
        int linkCount,
        Map<String, Integer> linkTypeCounts,
        List<String> activePlugins,
        long elapsedMillis,
        Integer graphLinkCount,
        // Feature 122 (D9): full framework-version decisions keyed by frameworkDecisionId; artifacts carry
        // only the 3 compact fields. A manifest lacking this key deserializes to an empty map; re-index
        // repopulates it (the pre-public waiver owes no back-compat — re-index is always the recovery path).
        Map<String, FrameworkSelection> frameworkSelections,
        // Feature 174 (FR-001): the persisted compatibility fingerprint — three additive flat fields read
        // PRE-OPEN at load time to decide compatibility before any heavy Lucene open. An older (pre-174)
        // manifest lacks all three keys → Jackson leaves them null → fingerprint() returns null →
        // MISSING_METADATA → INCOMPATIBLE (the pre-public waiver owes no back-compat; re-index recovers).
        // Written LAST (after Lucene commit + snapshot save), so a crash never leaves a current-fingerprint
        // manifest over a half-written/older index.
        String engineIndexSchemaVersion,
        String luceneMajorMinor,
        String producerBuild,
        // Feature 345 (FR-037): the census-schema MARKER. Present ⇒ this generation was produced by a
        // build that knows about the coverage census, so an ABSENT census means the evidence base went
        // missing (INVALID + index.census_missing). Absent ⇒ the generation predates this feature and
        // takes the FR-021 legacy path: readable, completeness UNKNOWN, NOT demoted. Marker presence,
        // not census presence, is what tells those two apart — which is why it is its own component.
        Integer censusSchemaVersion,
        // Feature 345 (FR-003): the coverage census, bound to this generation and read back at serve
        // time with NO filesystem access (FR-017).
        CoverageCensus coverageCensus
) {
    // Feature 112: {@code linkCount} is the GENERATED link total (producer-emitted, pre graph-snapshot
    // build). {@code graphLinkCount} is the navigable snapshot total (post dedup + dangling-endpoint
    // prune) persisted so the manifest-only status path can report it; {@code null} for a legacy
    // manifest written before this field existed (status then degrades to a partial graph count).
    // Feature 122: test-convenience overload that defaults frameworkSelections to an empty map, so the many
    // existing call sites that predate D9 need not thread it. NOT a back-compat shim (the pre-public waiver
    // owes none) — it just keeps the test surface terse.
    /** The installed roster must match the manifest before extraction can be skipped. */
    public boolean matchesPluginVersions(List<PluginDescriptor> plugins) {
        return pluginStatuses.size() == plugins.size() && plugins.stream().allMatch(plugin ->
                pluginStatuses.stream().anyMatch(status -> status.pluginId().equals(plugin.id())
                        && status.version() != null && status.version().equals(plugin.version())));
    }

    public IndexingManifest(
            String generationId,
            int artifactCount,
            Map<String, Integer> kindCounts,
            List<PluginStatus> pluginStatuses,
            List<Diagnostic> diagnostics,
            List<DiagnosticSummary> diagnosticSummaries,
            String completedAt,
            Map<String, Integer> rootOriginCounts,
            Map<String, List<String>> profileRoots,
            int linkCount,
            Map<String, Integer> linkTypeCounts,
            List<String> activePlugins,
            long elapsedMillis,
            Integer graphLinkCount
    ) {
        this(generationId, artifactCount, kindCounts, pluginStatuses, diagnostics, diagnosticSummaries,
                completedAt, rootOriginCounts, profileRoots, linkCount, linkTypeCounts, activePlugins,
                elapsedMillis, graphLinkCount, Map.of(), null, null, null);
    }

    /**
     * Feature 345: the pre-345 canonical call shape (18-arg, ending in {@code producerBuild}).
     *
     * <p>Defaults the two coverage components to <strong>marker ABSENT, census NULL</strong> — the
     * FR-021 legacy path, NOT demoted. That default is pinned, and the wrong one is not a small error:
     * defaulting the marker to PRESENT while the census defaults to {@code null} is exactly FR-037's
     * marker-present / census-absent shape, so all 118 pre-feature test-side manifests across 82 files
     * would deserialize into INVALID generations at once. The only sites that stamp the marker are the
     * real run manifest, the two NOOP branches, and the shrink refusal — each explicitly.
     */
    public IndexingManifest(
            String generationId,
            int artifactCount,
            Map<String, Integer> kindCounts,
            List<PluginStatus> pluginStatuses,
            List<Diagnostic> diagnostics,
            List<DiagnosticSummary> diagnosticSummaries,
            String completedAt,
            Map<String, Integer> rootOriginCounts,
            Map<String, List<String>> profileRoots,
            int linkCount,
            Map<String, Integer> linkTypeCounts,
            List<String> activePlugins,
            long elapsedMillis,
            Integer graphLinkCount,
            Map<String, FrameworkSelection> frameworkSelections,
            String engineIndexSchemaVersion,
            String luceneMajorMinor,
            String producerBuild
    ) {
        this(generationId, artifactCount, kindCounts, pluginStatuses, diagnostics, diagnosticSummaries,
                completedAt, rootOriginCounts, profileRoots, linkCount, linkTypeCounts, activePlugins,
                elapsedMillis, graphLinkCount, frameworkSelections, engineIndexSchemaVersion,
                luceneMajorMinor, producerBuild, null, null);
    }

    public IndexingManifest(
            String generationId,
            int artifactCount,
            Map<String, Integer> kindCounts,
            List<PluginStatus> pluginStatuses,
            List<Diagnostic> diagnostics,
            List<DiagnosticSummary> diagnosticSummaries,
            String completedAt,
            Map<String, Integer> rootOriginCounts,
            Map<String, List<String>> profileRoots,
            int linkCount,
            Map<String, Integer> linkTypeCounts,
            List<String> activePlugins,
            long elapsedMillis
    ) {
        this(generationId, artifactCount, kindCounts, pluginStatuses, diagnostics, diagnosticSummaries,
                completedAt, rootOriginCounts, profileRoots, linkCount, linkTypeCounts, activePlugins,
                elapsedMillis, null, Map.of(), null, null, null);
    }

    // Feature 174: the pre-174 canonical call shape (15-arg, ending in graphLinkCount + frameworkSelections)
    // — defaults the three additive fingerprint fields to null so existing call sites that do not stamp a
    // fingerprint (e.g. the no-op manifest path) compile unchanged. The full-fingerprint write site uses the
    // canonical 18-arg constructor directly (T015).
    public IndexingManifest(
            String generationId,
            int artifactCount,
            Map<String, Integer> kindCounts,
            List<PluginStatus> pluginStatuses,
            List<Diagnostic> diagnostics,
            List<DiagnosticSummary> diagnosticSummaries,
            String completedAt,
            Map<String, Integer> rootOriginCounts,
            Map<String, List<String>> profileRoots,
            int linkCount,
            Map<String, Integer> linkTypeCounts,
            List<String> activePlugins,
            long elapsedMillis,
            Integer graphLinkCount,
            Map<String, FrameworkSelection> frameworkSelections
    ) {
        this(generationId, artifactCount, kindCounts, pluginStatuses, diagnostics, diagnosticSummaries,
                completedAt, rootOriginCounts, profileRoots, linkCount, linkTypeCounts, activePlugins,
                elapsedMillis, graphLinkCount, frameworkSelections, null, null, null);
    }

    public IndexingManifest(
            String generationId,
            int artifactCount,
            Map<String, Integer> kindCounts,
            List<PluginStatus> pluginStatuses,
            List<Diagnostic> diagnostics,
            String completedAt
    ) {
        this(generationId, artifactCount, kindCounts, pluginStatuses, diagnostics, List.of(), completedAt,
                Map.of(), Map.of(), 0, Map.of(), List.of(), 0L);
    }

    public IndexingManifest(
            String generationId,
            int artifactCount,
            Map<String, Integer> kindCounts,
            List<PluginStatus> pluginStatuses,
            List<Diagnostic> diagnostics,
            String completedAt,
            Map<String, Integer> rootOriginCounts,
            Map<String, List<String>> profileRoots
    ) {
        this(generationId, artifactCount, kindCounts, pluginStatuses, diagnostics, List.of(), completedAt,
                rootOriginCounts, profileRoots, 0, Map.of(), List.of(), 0L);
    }

    public IndexingManifest(
            String generationId,
            int artifactCount,
            Map<String, Integer> kindCounts,
            List<PluginStatus> pluginStatuses,
            List<Diagnostic> diagnostics,
            List<DiagnosticSummary> diagnosticSummaries,
            String completedAt,
            Map<String, Integer> rootOriginCounts,
            Map<String, List<String>> profileRoots
    ) {
        this(generationId, artifactCount, kindCounts, pluginStatuses, diagnostics, diagnosticSummaries,
                completedAt, rootOriginCounts, profileRoots, 0, Map.of(), List.of(), 0L);
    }

    public IndexingManifest {
        if (generationId == null || generationId.isBlank()) {
            throw new IllegalArgumentException("generationId is required");
        }
        if (artifactCount < 0) {
            throw new IllegalArgumentException("artifactCount must be >= 0");
        }
        if (completedAt == null || completedAt.isBlank()) {
            throw new IllegalArgumentException("completedAt is required");
        }
        if (linkCount < 0) {
            throw new IllegalArgumentException("linkCount must be >= 0");
        }
        if (graphLinkCount != null && graphLinkCount < 0) {
            throw new IllegalArgumentException("graphLinkCount must be >= 0 when present");
        }
        // Feature 112: the navigable graph count can never exceed the generated total (the snapshot only
        // dedups/prunes); enforce it here so an invalid manifest fails loudly at construction, not later.
        if (graphLinkCount != null && graphLinkCount > linkCount) {
            throw new IllegalArgumentException(
                    "graphLinkCount (" + graphLinkCount + ") must be <= linkCount (" + linkCount + ")");
        }
        if (elapsedMillis < 0) {
            throw new IllegalArgumentException("elapsedMillis must be >= 0");
        }
        kindCounts = copyCounts(kindCounts);
        pluginStatuses = List.copyOf(pluginStatuses == null ? List.of() : pluginStatuses);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        diagnosticSummaries = List.copyOf(diagnosticSummaries == null ? List.of() : diagnosticSummaries);
        rootOriginCounts = copyCounts(rootOriginCounts);
        profileRoots = copyProfileRoots(profileRoots);
        linkTypeCounts = copyCounts(linkTypeCounts);
        activePlugins = List.copyOf(activePlugins == null ? List.of() : activePlugins);
        // Feature 122 (D9): a record component absent from the JSON is left null by Jackson — normalize an
        // older manifest's missing/null map to an empty map ("no decisions").
        frameworkSelections = Map.copyOf(frameworkSelections == null ? Map.of() : frameworkSelections);
        // Feature 174 (FR-001): normalize blank fingerprint fields to null so a partial/legacy fingerprint is
        // never assembled into a half-COMPATIBLE value (the fingerprint() accessor requires all three).
        engineIndexSchemaVersion = blankToNull(engineIndexSchemaVersion);
        luceneMajorMinor = blankToNull(luceneMajorMinor);
        producerBuild = blankToNull(producerBuild);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * Feature 174 (FR-001): the persisted compatibility fingerprint, or {@code null} when absent/partial (a
     * pre-174 manifest, or one missing any of the three fields). A {@code null} return ⇒ MISSING_METADATA ⇒
     * INCOMPATIBLE in the verdict.
     */
    public CompatibilityFingerprint fingerprint() {
        return CompatibilityFingerprint.fromManifestFields(
                engineIndexSchemaVersion, luceneMajorMinor, producerBuild);
    }

    private static Map<String, Integer> copyCounts(Map<String, Integer> counts) {
        if (counts == null || counts.isEmpty()) {
            return Map.of();
        }
        counts.forEach((key, value) -> {
            if (value == null || value < 0) {
                throw new IllegalArgumentException("manifest counts must be >= 0 (key " + key + ")");
            }
        });
        return Map.copyOf(counts);
    }

    private static Map<String, List<String>> copyProfileRoots(Map<String, List<String>> roots) {
        if (roots == null || roots.isEmpty()) {
            return Map.of();
        }
        java.util.LinkedHashMap<String, List<String>> copy = new java.util.LinkedHashMap<>();
        roots.forEach((key, value) -> copy.put(key, List.copyOf(value == null ? List.of() : value)));
        return Map.copyOf(copy);
    }
}
