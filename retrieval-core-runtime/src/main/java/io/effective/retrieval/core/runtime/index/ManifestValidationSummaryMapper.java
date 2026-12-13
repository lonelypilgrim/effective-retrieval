package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Feature 107 (FR-005/FR-006): rebuilds an {@link IndexingValidationSummary} from a loaded on-disk
 * {@link IndexingManifest} ALONE — no async-job state, no graph snapshot — so {@code index_status} reports
 * the same generation/freshness/counts/diagnostics that {@code search}/{@code cluster} actually read.
 *
 * <p>Both {@code artifactGenerationId} and {@code graphGenerationId} map to the manifest's single
 * {@code generationId} (the project uses one generation id today). A loaded manifest represents a completed
 * generation, so {@code freshness} is {@link GenerationFreshnessState#CURRENT}. Lives in
 * {@code retrieval-core-runtime} to keep {@code retrieval-core-api} dependency-free.
 */
public class ManifestValidationSummaryMapper {

    /**
     * The standard aggregate-bucket bound, matching {@code RuntimeIndexingSummaryBuilder}'s default so the
     * manifest-derived {@code index_status} summary reports the SAME {@code truncation.maxItems} as the
     * in-session {@code index_project} summary (surface parity). A loaded manifest's bounded bucket maps
     * (kindCounts/linkTypeCounts/diagnosticCounts/rootOriginCounts/activePlugins/pluginStatuses) are already
     * small, so this never actually truncates here.
     */
    private static final int MAX_ITEMS = 100;

    /**
     * True when a loaded manifest predates feature 107 (no persisted validation-summary fields): it has no
     * {@code activePlugins} yet records {@code pluginStatuses}, and reports {@code elapsedMillis == 0} with a
     * zero {@code linkCount} and empty {@code linkTypeCounts}. Such a manifest still yields a (partial)
     * summary; the facade pairs it with an {@code index.manifest_summary_unavailable} diagnostic.
     */
    public boolean lacksPersistedSummary(IndexingManifest manifest) {
        return manifest.activePlugins().isEmpty()
                && !manifest.pluginStatuses().isEmpty()
                && manifest.linkCount() == 0
                && manifest.linkTypeCounts().isEmpty()
                && manifest.elapsedMillis() == 0L;
    }

    public IndexingValidationSummary toSummary(IndexingManifest manifest) {
        String generationId = manifest.generationId();
        Map<String, Integer> artifactKindCounts = sorted(manifest.kindCounts());
        Map<String, Integer> linkTypeCounts = sorted(manifest.linkTypeCounts());
        Map<String, Integer> diagnosticCounts = sorted(manifest.diagnostics().stream()
                .collect(Collectors.groupingBy(Diagnostic::code, LinkedHashMap::new,
                        Collectors.summingInt(diagnostic -> 1))));
        Map<String, Integer> rootOriginCounts = sorted(manifest.rootOriginCounts());
        List<String> activePlugins = activePlugins(manifest);
        List<DiagnosticSummary> diagnosticSummaries = manifest.diagnosticSummaries();
        List<IndexingValidationSummary.PluginStatusSummary> pluginStatuses = manifest.pluginStatuses().stream()
                .map(status -> new IndexingValidationSummary.PluginStatusSummary(status.pluginId(),
                        status.version(), status.runStatus().name(), status.artifactCount(), status.linkCount(),
                        status.diagnostics().size()))
                .toList();

        return new IndexingValidationSummary(
                generationId,
                generationId,
                generationId,
                GenerationFreshnessState.CURRENT,
                manifest.elapsedMillis(),
                activePlugins,
                manifest.artifactCount(),
                artifactKindCounts,
                // Feature 112: generated = manifest.linkCount(); graph = persisted manifest.graphLinkCount()
                // (null for a legacy manifest, which degrades the summary to a partial graph count).
                manifest.linkCount(),
                manifest.graphLinkCount(),
                linkTypeCounts,
                diagnosticCounts,
                diagnosticSummaries,
                pluginStatuses,
                rootOriginCounts,
                false,
                IndexingValidationSummary.Truncation.none(MAX_ITEMS),
                List.of("Use index_status to compare artifact and graph freshness."));
    }

    private List<String> activePlugins(IndexingManifest manifest) {
        if (!manifest.activePlugins().isEmpty()) {
            return manifest.activePlugins();
        }
        // Older manifest: derive from pluginStatuses so the summary still names the producers.
        return manifest.pluginStatuses().stream().map(PluginStatus::pluginId).toList();
    }

    private Map<String, Integer> sorted(Map<String, Integer> values) {
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        return values.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (left, right) -> left, LinkedHashMap::new));
    }
}
