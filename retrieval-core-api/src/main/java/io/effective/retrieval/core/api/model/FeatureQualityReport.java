package io.effective.retrieval.core.api.model;

import java.util.List;

public record FeatureQualityReport(
        String featureScope,
        String baseRef,
        int productionJavaLoc,
        int executableTestLoc,
        double testToProductionRatio,
        boolean passed,
        List<String> excludedPaths,
        DependencyLicenseReport dependencyLicenseReport
) {
    public FeatureQualityReport {
        featureScope = required(featureScope, "featureScope");
        baseRef = required(baseRef, "baseRef");
        if (productionJavaLoc < 0 || executableTestLoc < 0) {
            throw new IllegalArgumentException("LOC counts must be non-negative");
        }
        double expectedRatio = productionJavaLoc == 0 ? Double.POSITIVE_INFINITY
                : (double) executableTestLoc / productionJavaLoc;
        if (productionJavaLoc > 0 && Math.abs(expectedRatio - testToProductionRatio) > 0.0001) {
            throw new IllegalArgumentException("testToProductionRatio must match LOC counts");
        }
        if (productionJavaLoc > 0 && passed != (testToProductionRatio >= 2.0)) {
            throw new IllegalArgumentException("passed must reflect the 2:1 LOC gate");
        }
        excludedPaths = List.copyOf(excludedPaths == null ? List.of() : excludedPaths);
        dependencyLicenseReport = java.util.Objects.requireNonNull(dependencyLicenseReport, "dependencyLicenseReport");
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
