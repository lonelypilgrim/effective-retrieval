package io.effective.retrieval.distribution;

import java.util.List;
import java.util.Locale;
import java.util.Set;

public class DependencyLicenseAudit {
    private static final Set<String> ALLOWED = Set.of("APACHE-2.0", "MIT", "BSD", "BSD-2-CLAUSE", "BSD-3-CLAUSE", "ISC");

    public boolean isAllowed(String license, String scope) {
        String normalized = normalize(license);
        if ("test".equals(scope) && normalized.contains("JUNIT")) {
            return true;
        }
        return ALLOWED.contains(normalized);
    }

    public AuditReport report(List<String> licenses) {
        return new AuditReport(licenses.stream()
                .filter(license -> !isAllowed(license, "runtime"))
                .toList());
    }

    private String normalize(String license) {
        String value = license == null ? "UNKNOWN" : license.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "APACHE LICENSE, VERSION 2.0", "APACHE 2", "APACHE 2.0" -> "APACHE-2.0";
            case "MIT LICENSE" -> "MIT";
            case "BSD LICENSE" -> "BSD";
            default -> value;
        };
    }

    public record AuditReport(List<String> unknownLicenses) {
    }
}
