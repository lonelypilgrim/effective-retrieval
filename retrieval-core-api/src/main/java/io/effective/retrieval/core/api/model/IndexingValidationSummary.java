package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record IndexingValidationSummary(
        String generationId,
        String artifactGenerationId,
        String graphGenerationId,
        GenerationFreshnessState freshness,
        long elapsedMillis,
        List<String> activePlugins,
        int artifactCount,
        Map<String, Integer> artifactKindCounts,
        int generatedLinkCount,
        Integer graphLinkCount,
        Map<String, Integer> linkTypeCounts,
        Map<String, Integer> diagnosticCounts,
        List<DiagnosticSummary> diagnosticSummaries,
        List<PluginStatusSummary> pluginStatuses,
        Map<String, Integer> rootOriginCounts,
        boolean truncated,
        Truncation truncation,
        List<String> followUpHints
) {
    /** Feature 112: fixed explanation of why generated &gt; graph (drops happen at snapshot build). */
    public static final String LINK_COUNT_REASON =
            "Dropped links were removed during graph-snapshot construction "
                    + "(link dedup + dangling-endpoint pruning).";

    public IndexingValidationSummary(
            String generationId,
            String artifactGenerationId,
            String graphGenerationId,
            GenerationFreshnessState freshness,
            long elapsedMillis,
            List<String> activePlugins,
            int artifactCount,
            Map<String, Integer> artifactKindCounts,
            int generatedLinkCount,
            Integer graphLinkCount,
            Map<String, Integer> linkTypeCounts,
            Map<String, Integer> diagnosticCounts,
            List<PluginStatusSummary> pluginStatuses,
            Map<String, Integer> rootOriginCounts,
            boolean truncated,
            Truncation truncation,
            List<String> followUpHints
    ) {
        this(generationId, artifactGenerationId, graphGenerationId, freshness, elapsedMillis, activePlugins,
                artifactCount, artifactKindCounts, generatedLinkCount, graphLinkCount, linkTypeCounts,
                diagnosticCounts, List.of(), pluginStatuses, rootOriginCounts, truncated, truncation,
                followUpHints);
    }

    public IndexingValidationSummary {
        generationId = required(generationId, "generationId");
        artifactGenerationId = required(artifactGenerationId, "artifactGenerationId");
        graphGenerationId = required(graphGenerationId, "graphGenerationId");
        freshness = Objects.requireNonNull(freshness, "freshness");
        if (elapsedMillis < 0) {
            throw new IllegalArgumentException("elapsedMillis must be >= 0");
        }
        if (artifactCount < 0 || generatedLinkCount < 0) {
            throw new IllegalArgumentException("counts must be >= 0");
        }
        // Feature 112: graphLinkCount is nullable (a legacy manifest cannot substantiate it). When
        // present it must be non-negative and not exceed generated (else the reconciliation identity
        // generated = graph + dropped would yield a negative dropped — an invariant violation).
        if (graphLinkCount != null) {
            if (graphLinkCount < 0) {
                throw new IllegalArgumentException("graphLinkCount must be >= 0");
            }
            if (graphLinkCount > generatedLinkCount) {
                throw new IllegalArgumentException(
                        "graphLinkCount (" + graphLinkCount + ") must be <= generatedLinkCount ("
                                + generatedLinkCount + ")");
            }
        }
        activePlugins = copyList(activePlugins);
        artifactKindCounts = copyMap(artifactKindCounts);
        linkTypeCounts = copyMap(linkTypeCounts);
        diagnosticCounts = copyMap(diagnosticCounts);
        diagnosticSummaries = List.copyOf(diagnosticSummaries == null ? List.of() : diagnosticSummaries);
        pluginStatuses = List.copyOf(pluginStatuses == null ? List.of() : pluginStatuses);
        rootOriginCounts = copyMap(rootOriginCounts);
        truncation = Objects.requireNonNull(truncation, "truncation");
        followUpHints = copyList(followUpHints);
    }

    /**
     * Feature 112: derived navigable-vs-generated delta. {@code null} exactly when
     * {@link #graphLinkCount()} is {@code null} (legacy manifest); otherwise
     * {@code generatedLinkCount - graphLinkCount}, guaranteeing the identity
     * {@code generated = graph + dropped} by construction. Not a stored component, so there is no
     * third field to drift and JSON round-trips reconstruct it.
     */
    public Integer droppedLinkCount() {
        return graphLinkCount == null ? null : generatedLinkCount - graphLinkCount;
    }

    /** Feature 112: fixed reason summary; {@code null} when there is nothing dropped or graph is unknown. */
    public String linkCountReason() {
        Integer dropped = droppedLinkCount();
        return dropped != null && dropped > 0 ? LINK_COUNT_REASON : null;
    }

    public record PluginStatusSummary(
            String pluginId,
            String version,
            String runStatus,
            int artifactCount,
            int linkCount,
            int diagnosticCount
    ) {
        public PluginStatusSummary {
            pluginId = required(pluginId, "pluginId");
            version = required(version, "version");
            runStatus = required(runStatus, "runStatus");
            if (artifactCount < 0 || linkCount < 0 || diagnosticCount < 0) {
                throw new IllegalArgumentException("plugin counts must be >= 0");
            }
        }
    }

    public record Truncation(
            int maxItems,
            int originalItems,
            int returnedItems,
            int omittedItems,
            String reason
    ) {
        public Truncation {
            if (maxItems <= 0) {
                throw new IllegalArgumentException("maxItems must be positive");
            }
            if (originalItems < 0 || returnedItems < 0 || omittedItems < 0) {
                throw new IllegalArgumentException("truncation counts must be >= 0");
            }
            if (returnedItems > originalItems) {
                throw new IllegalArgumentException("returnedItems must be <= originalItems");
            }
            if (omittedItems != originalItems - returnedItems) {
                throw new IllegalArgumentException("omittedItems must equal originalItems - returnedItems");
            }
        }

        /**
         * An EMPTY list that was not truncated — zero entries offered, zero returned.
         *
         * <p>Not the general "nothing was dropped" factory: it asserts {@code originalItems == 0}, which
         * is a false statement beside a non-empty list. A non-empty list that fit under the cap wants
         * {@link #complete(int, int)}, whose counts describe what was actually returned.
         */
        public static Truncation none(int maxItems) {
            return new Truncation(maxItems, 0, 0, 0, null);
        }

        /**
         * A list that fit under the cap and therefore still states its own size.
         *
         * <p>Feature 345: an untruncated list is NOT the same claim as an empty one. Publishing
         * {@code originalItems: 0} beside 24 returned rows tells a consumer nothing was there, which is
         * indistinguishable from a census whose evidence went missing — so a bounded list's metadata must
         * describe the array it ships with, truncated or not.
         *
         * @param itemCount the entry count, which is both the original and the returned count
         */
        public static Truncation complete(int maxItems, int itemCount) {
            if (itemCount > maxItems) {
                throw new IllegalArgumentException("an untruncated list cannot exceed maxItems ("
                        + itemCount + " > " + maxItems + ")");
            }
            return new Truncation(maxItems, itemCount, itemCount, 0, null);
        }

        public static Truncation bounded(int maxItems, int originalItems, int returnedItems, String reason) {
            if (returnedItems > originalItems) {
                throw new IllegalArgumentException("returnedItems must be <= originalItems");
            }
            return new Truncation(maxItems, originalItems, returnedItems, originalItems - returnedItems,
                    required(reason, "reason"));
        }
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }

    private static List<String> copyList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> copy = new ArrayList<>();
        values.forEach(value -> copy.add(required(value, "list value")));
        return List.copyOf(copy);
    }

    private static Map<String, Integer> copyMap(Map<String, Integer> values) {
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<String, Integer> copy = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (value == null || value < 0) {
                throw new IllegalArgumentException("map counts must be >= 0");
            }
            copy.put(required(key, "map key"), value);
        });
        return Collections.unmodifiableMap(copy);
    }
}
