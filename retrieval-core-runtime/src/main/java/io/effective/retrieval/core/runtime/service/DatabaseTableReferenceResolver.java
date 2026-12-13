package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.DatabaseIdentifierComponent;
import io.effective.retrieval.core.api.model.DatabaseTableDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

final class DatabaseTableReferenceResolver {
    static final String TABLE_KIND = "db.table";

    Resolution resolve(
            String artifactId,
            Function<String, Optional<Artifact>> exactLookup,
            Function<String, List<Artifact>> legacyLookup,
            int maxCandidates,
            String generationId
    ) {
        String requestedId = artifactId == null ? "" : artifactId.trim();
        if (requestedId.isBlank() || !isLegacyTableId(requestedId)) {
            return Resolution.passthrough(requestedId);
        }
        Optional<Artifact> exact = exactLookup.apply(requestedId);
        if (exact.isPresent()) {
            return Resolution.passthrough(requestedId);
        }
        int boundedMax = Math.max(1, maxCandidates);
        LegacyTableReference legacyReference = LegacyTableReference.parse(requestedId);
        List<Artifact> matches = legacyLookup.apply(legacyReference.lookupId()).stream()
                .filter(artifact -> TABLE_KIND.equals(artifact.kind()))
                .filter(legacyReference::matches)
                .sorted(Comparator.comparing(Artifact::id))
                .limit((long) boundedMax + 1)
                .toList();
        if (matches.isEmpty()) {
            return Resolution.unresolved(requestedId);
        }
        if (matches.size() == 1) {
            Artifact resolved = matches.getFirst();
            return Resolution.resolved(requestedId, resolved.id(), List.of(diagnostic(
                    DatabaseTableDiagnosticCodes.LEGACY_RESOLVED,
                    DiagnosticSeverity.INFO,
                    "Legacy database table ID resolved to canonical qualified table ID.",
                    List.of(resolved.id()),
                    generationId,
                    Map.of("requestedId", requestedId,
                            "resolvedId", resolved.id(),
                            "legacyId", requestedId,
                            "canonicalId", resolved.id(),
                            "migrationHint", "Use the canonical qualified database table artifact ID."))));
        }
        List<String> candidateIds = matches.stream().limit(boundedMax).map(Artifact::id).toList();
        return Resolution.ambiguous(requestedId, candidateIds, List.of(diagnostic(
                DatabaseTableDiagnosticCodes.LEGACY_AMBIGUOUS,
                DiagnosticSeverity.WARN,
                "Legacy database table ID matches multiple qualified table artifacts.",
                candidateIds,
                generationId,
                Map.of("requestedId", requestedId, "candidates", candidateIds, "candidateCount", matches.size(),
                        "returnedCandidateCount", candidateIds.size(), "legacyId", requestedId,
                        "candidateIds", candidateIds, "maxCandidates", boundedMax))));
    }

    private Diagnostic diagnostic(
            String code,
            DiagnosticSeverity severity,
            String message,
            List<String> affectedArtifactIds,
            String generationId,
            Map<String, Object> details
    ) {
        return new Diagnostic(code, severity, message, affectedArtifactIds, null, List.of(),
                "Use the canonical qualified database table artifact ID.",
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId,
                "core-runtime",
                details);
    }

    private boolean isLegacyTableId(String value) {
        return value.startsWith(TABLE_KIND + ":") && !value.startsWith(TABLE_KIND + ":catalog=");
    }

    private record LegacyTableReference(
            String requestedId,
            DatabaseIdentifierComponent catalog,
            DatabaseIdentifierComponent schema,
            DatabaseIdentifierComponent table,
            boolean valid
    ) {
        static LegacyTableReference parse(String requestedId) {
            String value = requestedId.substring((TABLE_KIND + ":").length());
            String[] components = value.split("\\.", -1);
            for (String component : components) {
                if (component.isBlank()) {
                    return invalid(requestedId);
                }
            }
            if (components.length > 3) {
                return invalid(requestedId);
            }
            if (components.length == 1) {
                return new LegacyTableReference(requestedId, DatabaseIdentifierComponent.missing(),
                        DatabaseIdentifierComponent.missing(), DatabaseIdentifierComponent.fromRaw(components[0]),
                        true);
            }
            if (components.length == 2) {
                return new LegacyTableReference(requestedId, DatabaseIdentifierComponent.missing(),
                        DatabaseIdentifierComponent.fromRaw(components[0]),
                        DatabaseIdentifierComponent.fromRaw(components[1]), true);
            }
            return new LegacyTableReference(requestedId, DatabaseIdentifierComponent.fromRaw(components[0]),
                    DatabaseIdentifierComponent.fromRaw(components[1]),
                    DatabaseIdentifierComponent.fromRaw(components[2]), true);
        }

        private static LegacyTableReference invalid(String requestedId) {
            return new LegacyTableReference(requestedId, DatabaseIdentifierComponent.missing(),
                    DatabaseIdentifierComponent.missing(), DatabaseIdentifierComponent.missing(), false);
        }

        String lookupId() {
            return valid ? TABLE_KIND + ":" + table.normalized() : requestedId;
        }

        boolean matches(Artifact artifact) {
            if (!valid) {
                return false;
            }
            if (!lookupId().equalsIgnoreCase(String.valueOf(artifact.fields().get("legacyId")))) {
                return false;
            }
            return componentMatches("schema", schema, artifact) && componentMatches("catalog", catalog, artifact);
        }

        private boolean componentMatches(String key, DatabaseIdentifierComponent expected, Artifact artifact) {
            if (expected.isMissing()) {
                return true;
            }
            Object missing = artifact.fields().get(key + "Missing");
            if (Boolean.TRUE.equals(missing)) {
                return false;
            }
            Object normalized = artifact.fields().get(key + "Normalized");
            Object quoted = artifact.fields().get(key + "Quoted");
            return expected.normalized().equals(String.valueOf(normalized))
                    && expected.quoted() == Boolean.TRUE.equals(quoted);
        }
    }

    record Resolution(
            String requestedId,
            String resolvedId,
            List<String> candidates,
            List<Diagnostic> diagnostics,
            boolean legacy,
            boolean ambiguous
    ) {
        Resolution {
            candidates = List.copyOf(candidates == null ? List.of() : candidates);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }

        static Resolution passthrough(String artifactId) {
            return new Resolution(artifactId, artifactId, List.of(), List.of(), false, false);
        }

        static Resolution unresolved(String artifactId) {
            return new Resolution(artifactId, artifactId, List.of(), List.of(), true, false);
        }

        static Resolution resolved(String requestedId, String resolvedId, List<Diagnostic> diagnostics) {
            return new Resolution(requestedId, resolvedId, List.of(resolvedId), diagnostics, true, false);
        }

        static Resolution ambiguous(String requestedId, List<String> candidates, List<Diagnostic> diagnostics) {
            return new Resolution(requestedId, requestedId, candidates, diagnostics, true, true);
        }
    }
}
