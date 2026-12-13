package io.effective.retrieval.distribution;

import io.effective.retrieval.core.api.model.DependencyLicenseRecord;
import io.effective.retrieval.core.api.model.DependencyLicenseReport;
import io.effective.retrieval.core.api.model.DependencyLicenseStatus;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class DependencyLicenseReportService {
    private static final Set<String> ALLOWED = Set.of("APACHE-2.0", "MIT", "BSD", "BSD-2-CLAUSE", "BSD-3-CLAUSE", "ISC");

    public DependencyLicenseReport report(List<DeclaredDependency> dependencies) {
        List<DependencyLicenseRecord> records = dependencies.stream().map(this::record).toList();
        boolean passed = records.stream().noneMatch(record -> record.status() == DependencyLicenseStatus.REJECTED);
        return new DependencyLicenseReport(records, passed);
    }

    public DependencyLicenseRecord record(DeclaredDependency dependency) {
        String normalized = normalize(dependency.rawLicense());
        DependencyLicenseStatus status;
        if ("test".equalsIgnoreCase(dependency.scope()) && normalized.contains("JUNIT")) {
            status = DependencyLicenseStatus.TEST_SCOPE_EXCEPTION;
        } else if (ALLOWED.contains(normalized)) {
            status = DependencyLicenseStatus.ALLOWED;
        } else {
            status = DependencyLicenseStatus.REJECTED;
        }
        return new DependencyLicenseRecord(dependency.coordinates(), dependency.scope(),
                dependency.rawLicense(), normalized, status, List.of());
    }

    public String normalize(String license) {
        String value = license == null ? "UNKNOWN" : license.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "APACHE LICENSE, VERSION 2.0", "APACHE 2", "APACHE 2.0" -> "APACHE-2.0";
            case "MIT LICENSE" -> "MIT";
            case "BSD LICENSE" -> "BSD";
            default -> value;
        };
    }

    public record DeclaredDependency(String coordinates, String scope, String rawLicense) {
    }
}
