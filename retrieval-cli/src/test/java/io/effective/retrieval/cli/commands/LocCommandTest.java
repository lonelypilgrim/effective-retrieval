package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.runtime.quality.FeatureLocCounter;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LocCommandTest {
    @Test
    void rendersZeroProductionModuleAsHumanReadableInfinity() {
        // setup
        FeatureLocCounter.LocReport report = new FeatureLocCounter.LocReport(List.of(
                new FeatureLocCounter.ModuleLocCount("tests", 0, 3)));

        // action
        String rendered = new LocCommand(2.0).render(report);

        // verification
        assertThat(rendered).contains(
                "productionJavaLoc=0, executableTestLoc=3, ratio=Infinity, minimumRatio=2.000, "
                        + "passes=true, requiredTestLoc=0, testLocGap=0",
                "module=tests, productionJavaLoc=0, executableTestLoc=3, ratio=Infinity, testLocGap=0");
        assertThat(rendered).doesNotContain("ratio=\"Infinity\"");
    }

    @Test
    void appliesCustomMinimumRatioToSummaryAndModuleGaps() {
        // setup
        FeatureLocCounter.LocReport report = new FeatureLocCounter.LocReport(List.of(
                new FeatureLocCounter.ModuleLocCount("module-a", 5, 8),
                new FeatureLocCounter.ModuleLocCount("module-b", 3, 1)));

        // action
        String rendered = new LocCommand(1.5).render(report);

        // verification
        assertThat(rendered).contains(
                "productionJavaLoc=8, executableTestLoc=9, ratio=1.125, minimumRatio=1.500, "
                        + "passes=false, requiredTestLoc=12, testLocGap=3",
                "module=module-a, productionJavaLoc=5, executableTestLoc=8, ratio=1.600, testLocGap=0",
                "module=module-b, productionJavaLoc=3, executableTestLoc=1, ratio=0.333, testLocGap=4");
    }

}
