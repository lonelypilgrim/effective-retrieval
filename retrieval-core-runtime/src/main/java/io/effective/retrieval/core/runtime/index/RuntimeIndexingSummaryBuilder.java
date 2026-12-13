package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class RuntimeIndexingSummaryBuilder {
    public IndexingValidationSummary build(
            IndexingManifest manifest,
            GraphSnapshot snapshot,
            GenerationFreshnessState freshness,
            long elapsedMillis,
            int maxItems
    ) {
        int effectiveMaxItems = Math.max(1, maxItems);
        Map<String, Integer> artifactKindCounts = sorted(manifest.kindCounts());
        Map<String, Integer> linkTypeCounts = sorted(java.util.stream.StreamSupport
                .stream(snapshot.linksUnboundedScan().spliterator(), false)
                .collect(Collectors.groupingBy(Link::type, LinkedHashMap::new, Collectors.summingInt(link -> 1))));
        Map<String, Integer> diagnosticCounts = sorted(manifest.diagnostics().stream()
                .collect(Collectors.groupingBy(Diagnostic::code, LinkedHashMap::new,
                        Collectors.summingInt(diagnostic -> 1))));
        List<DiagnosticSummary> diagnosticSummaries = limit(mergedDiagnosticSummaries(manifest.diagnosticSummaries()),
                effectiveMaxItems);
        Map<String, Integer> rootOriginCounts = sorted(manifest.rootOriginCounts());
        List<String> activePlugins = manifest.pluginStatuses().stream()
                .map(PluginStatus::pluginId)
                .toList();
        List<IndexingValidationSummary.PluginStatusSummary> pluginStatuses = manifest.pluginStatuses().stream()
                .map(status -> new IndexingValidationSummary.PluginStatusSummary(status.pluginId(), status.version(),
                        status.runStatus().name(), status.artifactCount(), status.linkCount(),
                        status.diagnostics().size()))
                .toList();

        int originalItems = totalSize(artifactKindCounts, linkTypeCounts, diagnosticCounts, rootOriginCounts,
                activePlugins, pluginStatuses, mergedDiagnosticSummaries(manifest.diagnosticSummaries()));
        int returnedItems = returnedSize(effectiveMaxItems, artifactKindCounts, linkTypeCounts, diagnosticCounts,
                rootOriginCounts, activePlugins, pluginStatuses, diagnosticSummaries);
        boolean truncated = originalItems > returnedItems;
        IndexingValidationSummary.Truncation truncation = truncated
                ? IndexingValidationSummary.Truncation.bounded(effectiveMaxItems, originalItems, returnedItems,
                        "items")
                : IndexingValidationSummary.Truncation.none(effectiveMaxItems);

        return new IndexingValidationSummary(manifest.generationId(), snapshot.artifactGenerationId(),
                snapshot.graphGenerationId(), freshness, elapsedMillis,
                limit(activePlugins, effectiveMaxItems),
                manifest.artifactCount(),
                limit(artifactKindCounts, effectiveMaxItems),
                // Feature 112: generated = producer-emitted (manifest.linkCount); graph = navigable snapshot.
                manifest.linkCount(),
                (int) snapshot.linkCount(),
                limit(linkTypeCounts, effectiveMaxItems),
                limit(diagnosticCounts, effectiveMaxItems),
                diagnosticSummaries,
                limit(pluginStatuses, effectiveMaxItems),
                limit(rootOriginCounts, effectiveMaxItems),
                truncated,
                truncation,
                followUpHints(truncated, manifest.diagnosticSummaries()));
    }

    private List<DiagnosticSummary> mergedDiagnosticSummaries(List<DiagnosticSummary> summaries) {
        Map<String, int[]> counts = new LinkedHashMap<>();
        summaries.stream()
                .sorted(java.util.Comparator.comparing(DiagnosticSummary::code))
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

    private Map<String, Integer> sorted(Map<String, Integer> values) {
        return values.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (left, right) -> left, LinkedHashMap::new));
    }

    private Map<String, Integer> limit(Map<String, Integer> values, int maxItems) {
        return values.entrySet().stream()
                .limit(maxItems)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (left, right) -> left, LinkedHashMap::new));
    }

    private <T> List<T> limit(List<T> values, int maxItems) {
        return values.stream().limit(maxItems).toList();
    }

    @SafeVarargs
    private final int totalSize(Map<String, Integer> first, Map<String, Integer> second,
            Map<String, Integer> third, Map<String, Integer> fourth, List<?>... lists) {
        int total = first.size() + second.size() + third.size() + fourth.size();
        for (List<?> list : lists) {
            total += list.size();
        }
        return total;
    }

    @SafeVarargs
    private final int returnedSize(int maxItems, Map<String, Integer> first, Map<String, Integer> second,
            Map<String, Integer> third, Map<String, Integer> fourth, List<?>... lists) {
        int total = Math.min(first.size(), maxItems)
                + Math.min(second.size(), maxItems)
                + Math.min(third.size(), maxItems)
                + Math.min(fourth.size(), maxItems);
        for (List<?> list : lists) {
            total += Math.min(list.size(), maxItems);
        }
        return total;
    }

    private List<String> followUpHints(boolean truncated, List<DiagnosticSummary> summaries) {
        boolean omittedDiagnostics = summaries.stream().anyMatch(summary -> summary.omittedCount() > 0);
        List<String> hints = new java.util.ArrayList<>();
        if (truncated) {
            hints.add("Re-run validation summary with a higher maxItems value for more aggregate buckets.");
        }
        hints.add("Use index_status to compare artifact and graph freshness.");
        if (omittedDiagnostics) {
            hints.add("Inspect diagnosticSummaries for omitted diagnostic counts before requesting individual diagnostics.");
        }
        return List.copyOf(hints);
    }
}
