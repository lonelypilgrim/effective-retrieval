package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.DependencyLicenseReport;
import java.nio.file.Path;

public interface DependencyLicenseReportProvider {
    DependencyLicenseReport report(Path projectRoot);
}
