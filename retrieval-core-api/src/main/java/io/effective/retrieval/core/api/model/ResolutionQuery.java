package io.effective.retrieval.core.api.model;

import java.util.Map;
import java.util.Set;

public record ResolutionQuery(
        Set<String> artifactKinds,
        String canonicalName,
        String name,
        String module,
        String sourceLocation,
        Map<String, Object> fields,
        String expectedProducer,
        int maxCandidates
) {
    public ResolutionQuery {
        artifactKinds = Set.copyOf(artifactKinds == null ? Set.of() : artifactKinds);
        if (artifactKinds.isEmpty()) {
            throw new IllegalArgumentException("artifactKinds are required");
        }
        artifactKinds.forEach(kind -> NamespacedName.requireValid(kind, "artifact kind"));
        fields = Map.copyOf(fields == null ? Map.of() : fields);
        if (isBlank(canonicalName) && isBlank(name) && isBlank(sourceLocation) && fields.isEmpty()) {
            throw new IllegalArgumentException("at least one resolution selector is required");
        }
        module = isBlank(module) ? null : module.trim();
        if (maxCandidates <= 0) {
            throw new IllegalArgumentException("maxCandidates must be positive");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
