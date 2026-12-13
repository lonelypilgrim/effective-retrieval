package io.effective.retrieval.graph.snapshot;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class GraphScoring {
    private GraphScoring() {
    }

    public static double score(double confidenceScore, double evidenceCoverage, int linkCount, boolean ambiguous) {
        double pathLengthFactor = 1.0 / (1.0 + 0.10 * Math.max(0, linkCount - 1));
        double ambiguityPenalty = ambiguous ? 0.15 : 0.0;
        double score = 0.60 * confidenceScore + 0.25 * evidenceCoverage + 0.15 * pathLengthFactor - ambiguityPenalty;
        double clamped = Math.max(0.0, Math.min(1.0, score));
        return BigDecimal.valueOf(clamped).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }
}
