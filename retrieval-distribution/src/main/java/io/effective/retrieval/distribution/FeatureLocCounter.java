package io.effective.retrieval.distribution;

import java.nio.file.Path;

public class FeatureLocCounter {
    private final io.effective.retrieval.core.runtime.quality.FeatureLocCounter delegate =
            new io.effective.retrieval.core.runtime.quality.FeatureLocCounter();

    public LocCount count(Path root) {
        io.effective.retrieval.core.runtime.quality.FeatureLocCounter.LocReport report = delegate.count(root);
        return new LocCount(report.productionJavaLoc(), report.executableTestLoc());
    }

    public record LocCount(int productionJavaLoc, int executableTestLoc) {
        public double ratio() {
            return productionJavaLoc == 0 ? Double.POSITIVE_INFINITY : (double) executableTestLoc / productionJavaLoc;
        }
    }
}
