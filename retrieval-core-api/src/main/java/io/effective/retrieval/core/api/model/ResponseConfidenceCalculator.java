package io.effective.retrieval.core.api.model;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class ResponseConfidenceCalculator {
    private static final List<Confidence> BAND_ORDER = List.of(
            Confidence.EXACT,
            Confidence.INFERRED,
            Confidence.HEURISTIC,
            Confidence.MANUAL
    );

    private ResponseConfidenceCalculator() {
    }

    public static ResponseConfidence fromConfidences(Collection<Confidence> confidences) {
        List<Confidence> present = confidences == null ? List.of() : confidences.stream()
                .filter(Objects::nonNull)
                .toList();
        if (present.isEmpty()) {
            return ResponseConfidence.neutral();
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Confidence band : BAND_ORDER) {
            long count = present.stream().filter(confidence -> confidence == band).count();
            if (count > 0) {
                counts.put(band.name(), Math.toIntExact(count));
            }
        }
        Confidence highest = present.stream().min(Comparator.comparingInt(ResponseConfidenceCalculator::rank))
                .orElseThrow();
        Confidence lowest = present.stream().max(Comparator.comparingInt(ResponseConfidenceCalculator::rank))
                .orElseThrow();
        return new ResponseConfidence(highest, lowest, counts);
    }

    public static ResponseConfidence fromRankedResults(Collection<RankedResult> results) {
        return fromConfidences(results == null ? List.of() : results.stream().map(RankedResult::confidence).toList());
    }

    /**
     * Feature 516 (FR-002): the confidence of a {@code noExactMatch} search page, over the rows the request's text
     * matched. A GRAPH row's band is the weakest hop of the relation that added it, not a match of the request,
     * so it is left out; every other phase stays, with this calculator's band order and neutral value.
     */
    public static ResponseConfidence fromRequestMatchedRows(Collection<RankedResult> results) {
        return fromRankedResults(results == null ? List.of() : results.stream()
                .filter(result -> result.matchPhase() != MatchPhase.GRAPH)
                .toList());
    }

    /**
     * Feature 516 (FR-003): how many of {@code results} the page's {@code confidence} does not count. It is 0 for a
     * confidence computed over every row (every page but a marked one), so the disclosure needs no second reading
     * of the marker, and {@code sum(countsByBand) + uncounted} is the row count by construction.
     */
    public static int uncountedRows(Collection<RankedResult> results, ResponseConfidence confidence) {
        if (results == null || confidence == null) {
            return 0;
        }
        int counted = confidence.countsByBand().values().stream().mapToInt(Integer::intValue).sum();
        return Math.max(0, results.size() - counted);
    }

    public static ResponseConfidence fromImpactHops(Collection<ImpactHop> hops) {
        return fromConfidences(hops == null ? List.of() : hops.stream().map(ImpactHop::confidence).toList());
    }

    public static ResponseConfidence fromFlowSteps(Collection<FlowStep> steps) {
        return fromConfidences(steps == null ? List.of() : steps.stream().map(FlowStep::confidence).toList());
    }

    public static ResponseConfidence fromArtifact(Optional<Artifact> artifact) {
        return artifact.map(value -> fromConfidences(List.of(confidenceFromEvidence(value.evidence()))))
                .orElseGet(ResponseConfidence::neutral);
    }

    public static Confidence confidenceFromEvidence(Collection<Evidence> evidence) {
        List<Confidence> confidences = evidence == null ? List.of() : evidence.stream()
                .map(Evidence::confidence)
                .filter(Objects::nonNull)
                .toList();
        if (confidences.isEmpty()) {
            return Confidence.HEURISTIC;
        }
        return confidences.stream()
                .max(Comparator.comparingInt(ResponseConfidenceCalculator::rank))
                .orElse(Confidence.HEURISTIC);
    }

    public static int rank(Confidence confidence) {
        int index = BAND_ORDER.indexOf(confidence);
        return index < 0 ? BAND_ORDER.indexOf(Confidence.HEURISTIC) : index;
    }
}
