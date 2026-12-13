package io.effective.retrieval.core.api.model;

public record DiagnosticSummary(
        String code,
        int sampledCount,
        int omittedCount,
        int totalCount
) {
    public DiagnosticSummary {
        code = NamespacedName.requireValid(code, "diagnostic summary code");
        if (sampledCount < 0 || omittedCount < 0 || totalCount < 0) {
            throw new IllegalArgumentException("diagnostic summary counts must be >= 0");
        }
        if (totalCount != sampledCount + omittedCount) {
            throw new IllegalArgumentException("totalCount must equal sampledCount + omittedCount");
        }
    }
}
