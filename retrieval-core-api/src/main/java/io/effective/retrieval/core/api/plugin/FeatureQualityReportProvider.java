package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.FeatureQualityReport;
import java.nio.file.Path;

public interface FeatureQualityReportProvider {
    FeatureQualityReport report(Path projectRoot, String baseRef);
}
