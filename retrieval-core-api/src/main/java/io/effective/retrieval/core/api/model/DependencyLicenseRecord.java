package io.effective.retrieval.core.api.model;

import java.util.List;

public record DependencyLicenseRecord(
        String coordinates,
        String scope,
        String rawLicense,
        String normalizedLicense,
        DependencyLicenseStatus status,
        List<ArtifactLinkEvidenceRecord> evidence
) {
    public DependencyLicenseRecord {
        coordinates = required(coordinates, "coordinates");
        scope = required(scope, "scope").toLowerCase();
        rawLicense = required(rawLicense, "rawLicense");
        normalizedLicense = required(normalizedLicense, "normalizedLicense");
        status = java.util.Objects.requireNonNull(status, "status");
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        if (status == DependencyLicenseStatus.TEST_SCOPE_EXCEPTION && !"test".equals(scope)) {
            throw new IllegalArgumentException("test-scope exceptions require test scope");
        }
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }
}
