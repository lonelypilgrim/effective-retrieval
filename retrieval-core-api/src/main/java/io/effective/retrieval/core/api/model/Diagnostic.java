package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

public record Diagnostic(
        String code,
        DiagnosticSeverity severity,
        String message,
        List<String> affectedArtifactIds,
        String sourceLocation,
        List<Evidence> evidence,
        String recommendedAction,
        String generationId,
        String producer,
        Map<String, Object> details
) {
    /**
     * Feature 412: the placeholder remedy the runtime's generic diagnostic factory stamps on every
     * diagnostic it builds. It names no action specific to the answer, so a text renderer that shows
     * remedies skips it (it would tell a caller with a healthy index to rebuild it).
     */
    public static final String GENERIC_RECOMMENDED_ACTION = "Use the indexed retrieval path or rebuild the index.";

    public Diagnostic(
            String code,
            DiagnosticSeverity severity,
            String message,
            List<String> affectedArtifactIds,
            String sourceLocation,
            List<Evidence> evidence,
            String recommendedAction,
            String generationId,
            String producer
    ) {
        this(code, severity, message, affectedArtifactIds, sourceLocation, evidence, recommendedAction, generationId, producer, Map.of());
    }

    public Diagnostic {
        code = NamespacedName.requireValid(code, "diagnostic code");
        severity = Objects.requireNonNull(severity, "severity");
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message is required");
        }
        affectedArtifactIds = List.copyOf(affectedArtifactIds == null ? List.of() : affectedArtifactIds);
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        if (generationId == null || generationId.isBlank()) {
            throw new IllegalArgumentException("generationId is required");
        }
        if (producer == null || producer.isBlank()) {
            throw new IllegalArgumentException("producer is required");
        }
        details = Map.copyOf(details == null ? Map.of() : details);
    }

    public Diagnostic withCode(String code, DiagnosticSeverity severity, String message, Map<String, Object> details) {
        return new Diagnostic(code, severity, message, affectedArtifactIds, sourceLocation, evidence,
                recommendedAction, generationId, producer, details);
    }

    public static List<String> duplicateCodes(List<Diagnostic> diagnostics) {
        Set<String> seen = new HashSet<>();
        Set<String> duplicates = new TreeSet<>();
        for (Diagnostic diagnostic : diagnostics) {
            if (!seen.add(diagnostic.code())) {
                duplicates.add(diagnostic.code());
            }
        }
        return new ArrayList<>(duplicates);
    }
}
