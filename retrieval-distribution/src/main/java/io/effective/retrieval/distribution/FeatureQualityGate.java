package io.effective.retrieval.distribution;

import io.effective.retrieval.core.api.model.DependencyLicenseReport;
import io.effective.retrieval.core.api.model.FeatureQualityReport;
import java.nio.file.Path;
import java.util.List;

public class FeatureQualityGate {
    private final FeatureLocCounter locCounter;
    private final DependencyLicenseReportService licenseReportService;

    public FeatureQualityGate() {
        this(new FeatureLocCounter(), new DependencyLicenseReportService());
    }

    public FeatureQualityGate(FeatureLocCounter locCounter, DependencyLicenseReportService licenseReportService) {
        this.locCounter = locCounter;
        this.licenseReportService = licenseReportService;
    }

    public FeatureQualityReport evaluate(Path root, String baseRef,
            List<DependencyLicenseReportService.DeclaredDependency> dependencies) {
        FeatureLocCounter.LocCount loc = locCounter.count(root);
        DependencyLicenseReport licenseReport = licenseReportService.report(dependencies == null ? List.of() : dependencies);
        boolean locPassed = loc.productionJavaLoc() == 0 || loc.ratio() >= 2.0;
        boolean passed = locPassed && licenseReport.passed();
        return new FeatureQualityReport(root.toString(), baseRef == null ? "explicit-base-required" : baseRef,
                loc.productionJavaLoc(), loc.executableTestLoc(), loc.ratio(), passed, List.of(), licenseReport);
    }
}
