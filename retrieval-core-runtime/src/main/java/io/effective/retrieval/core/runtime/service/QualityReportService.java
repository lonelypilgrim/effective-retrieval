package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.DependencyLicenseReport;
import io.effective.retrieval.core.api.model.FeatureQualityReport;
import io.effective.retrieval.core.api.plugin.FeatureQualityReportProvider;
import java.nio.file.Path;

public class QualityReportService {
    private final FeatureQualityReportProvider provider;

    public QualityReportService(FeatureQualityReportProvider provider) {
        this.provider = java.util.Objects.requireNonNull(provider, "provider");
    }

    public FeatureQualityReport report(Path projectRoot, String baseRef) {
        return provider.report(projectRoot, baseRef);
    }

    public DependencyLicenseReport licenses(Path projectRoot, String baseRef) {
        return report(projectRoot, baseRef).dependencyLicenseReport();
    }
}
