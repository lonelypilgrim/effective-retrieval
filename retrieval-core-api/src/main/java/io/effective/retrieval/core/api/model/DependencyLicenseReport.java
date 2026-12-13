package io.effective.retrieval.core.api.model;

import java.util.List;

public record DependencyLicenseReport(
        List<DependencyLicenseRecord> dependencies,
        boolean passed
) {
    public DependencyLicenseReport {
        dependencies = List.copyOf(dependencies == null ? List.of() : dependencies);
        boolean hasRejected = dependencies.stream().anyMatch(record -> record.status() == DependencyLicenseStatus.REJECTED);
        if (passed == hasRejected) {
            throw new IllegalArgumentException("passed must be false when any dependency is rejected");
        }
    }
}
