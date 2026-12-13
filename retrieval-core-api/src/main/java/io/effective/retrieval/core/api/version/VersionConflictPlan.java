package io.effective.retrieval.core.api.version;

import io.effective.retrieval.core.api.model.Confidence;

/**
 * Feature 122 (FR-012, D7): the plugin-supplied DATA the framework-agnostic core dedup conflict hook
 * needs to rewrite a cross-id band-conflict survivor. Core compares OPAQUE {@code versionBand}
 * strings and reads every framework-specific value (the conflict sentinel band, the conflict
 * confidence, the framework/axis/pluginId for the path-scope id, and the namespaced diagnostic code)
 * from this record — it never hard-codes {@code jpa-*}.
 *
 * <p>A plugin that participates in version-conflict resolution exposes one of these via
 * {@code RetrievalPlugin.versionConflictPlan()}.
 */
public record VersionConflictPlan(
        String conflictSentinelBand,
        Confidence conflictConfidence,
        String pluginId,
        String frameworkId,
        String axis,
        String conflictDiagnosticCode
) {
    public VersionConflictPlan {
        conflictSentinelBand = requireText(conflictSentinelBand, "conflictSentinelBand");
        if (conflictConfidence == null) {
            throw new IllegalArgumentException("conflictConfidence is required");
        }
        pluginId = requireText(pluginId, "pluginId");
        frameworkId = requireText(frameworkId, "frameworkId");
        axis = requireText(axis, "axis");
        conflictDiagnosticCode = requireText(conflictDiagnosticCode, "conflictDiagnosticCode");
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
