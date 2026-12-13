package io.effective.retrieval.core.api.model;

import java.util.Map;

public record PerformanceBaselineReport(
        EnterpriseFixtureCorpus corpus,
        long indexingDurationMillis,
        long queryLatencyMillis,
        long memoryEnvelopeBytes,
        int maxTraversalDepth,
        Map<String, String> executionEnvironment,
        boolean regressionThresholdPassed
) {
    public PerformanceBaselineReport {
        corpus = java.util.Objects.requireNonNull(corpus, "corpus");
        if (indexingDurationMillis < 0 || queryLatencyMillis < 0 || memoryEnvelopeBytes < 0 || maxTraversalDepth < 1) {
            throw new IllegalArgumentException("performance measurements must be non-negative and depth positive");
        }
        executionEnvironment = Map.copyOf(executionEnvironment == null ? Map.of() : executionEnvironment);
    }
}
