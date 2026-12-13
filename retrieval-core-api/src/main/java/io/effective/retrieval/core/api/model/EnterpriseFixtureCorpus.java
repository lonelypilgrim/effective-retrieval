package io.effective.retrieval.core.api.model;

import java.util.List;

public record EnterpriseFixtureCorpus(
        String name,
        int artifactCount,
        int linkCount,
        List<String> technologyAreas
) {
    public EnterpriseFixtureCorpus {
        name = required(name, "name");
        if (artifactCount < 0 || linkCount < 0) {
            throw new IllegalArgumentException("fixture counts must be non-negative");
        }
        technologyAreas = List.copyOf(technologyAreas == null ? List.of() : technologyAreas);
    }

    public boolean satisfiesPerformanceBaselineSize() {
        return artifactCount >= 5_000 && linkCount >= 25_000;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
