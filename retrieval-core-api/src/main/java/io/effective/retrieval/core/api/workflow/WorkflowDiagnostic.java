package io.effective.retrieval.core.api.workflow;

import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.NamespacedName;
import java.util.List;

public record WorkflowDiagnostic(
        String code,
        String severity,
        String message,
        String affectedSurface,
        List<String> affectedArtifactIds,
        List<Evidence> evidence,
        List<RecoveryHint> recoveryHints,
        String generationId,
        String producer
) {
    public WorkflowDiagnostic {
        code = NamespacedName.requireValid(code, "diagnostic code");
        severity = required(severity, "severity");
        message = required(message, "message");
        affectedArtifactIds = List.copyOf(affectedArtifactIds == null ? List.of() : affectedArtifactIds);
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        recoveryHints = List.copyOf(recoveryHints == null ? List.of() : recoveryHints);
        generationId = required(generationId, "generationId");
        producer = required(producer, "producer");
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}

