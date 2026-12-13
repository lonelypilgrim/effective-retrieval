package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.runtime.quality.FeatureLocCounter;
import java.util.Locale;

public record LocCommand(double minimumRatio) {
    public static final double DEFAULT_MINIMUM_RATIO = 2.0;

    public String render(FeatureLocCounter.LocReport report) {
        StringBuilder rendered = new StringBuilder();
        rendered.append("productionJavaLoc=").append(report.productionJavaLoc())
                .append(", executableTestLoc=").append(report.executableTestLoc())
                .append(", ratio=").append(formatHuman(report.ratio()))
                .append(", minimumRatio=").append(formatHuman(minimumRatio))
                .append(", passes=").append(report.passes(minimumRatio))
                .append(", requiredTestLoc=").append(report.requiredTestLoc(minimumRatio))
                .append(", testLocGap=").append(report.testLocGap(minimumRatio))
                .append(System.lineSeparator());
        for (FeatureLocCounter.ModuleLocCount module : report.modules()) {
            rendered.append("module=").append(module.module())
                    .append(", productionJavaLoc=").append(module.productionJavaLoc())
                    .append(", executableTestLoc=").append(module.executableTestLoc())
                    .append(", ratio=").append(formatHuman(module.ratio()))
                    .append(", testLocGap=").append(module.testLocGap(minimumRatio))
                    .append(System.lineSeparator());
        }
        return rendered.toString();
    }

    // 126 I-2: the old hand-rolled renderJson() is removed; the `loc` command now emits JSON via
    // the shared CliJson writer over locPayload(...) (strict compact, Infinity guarded as a string).

    private static String formatHuman(double value) {
        if (Double.isInfinite(value)) {
            return "Infinity";
        }
        return String.format(Locale.ROOT, "%.3f", value);
    }
}
