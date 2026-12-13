package io.effective.retrieval.core.runtime.fixcontext.packing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 156 (FR-009/G2-H4) — the inspectable per-truncated-list packing-policy block. Present ONLY when a
 * list truncated (count cap or byte ceiling); the {@link Builder} returns {@code null} otherwise (H-4
 * byte-identity). The shape is PINNED: {@code {scoreBasis, kept, dropped, minKeptScore, maxDroppedScore,
 * byteTrimmed, topDropped(≤5, score desc then id), weights, configWarnings}}. {@code dropped} echoes the
 * existing {@code omittedCount} (single source of truth). {@code scoreBasis} is a CLOSED enum: the active
 * fix-context values plus the degenerate {@code "confidence"}/{@code "none"} for the observability-only
 * surfaces (coverage/recommend_tests), whose multiplicity is structurally 1 (G2-H4 honesty — they never
 * report {@code "multiplicity"}).
 *
 * <p>Scores are integers: on the active fix-context basis a score is the integer priority P (which fits an
 * {@code int} on any realistic corpus — multiplicity ≪ 10^4 × base ≤ 10^5); on a degenerate basis a score is
 * the dropped entry's {@code confidenceRank} (G2.5-M1). NO fractional arithmetic appears here (M-4).
 */
public record PackingEvidence(
        String scoreBasis,
        int kept,
        int dropped,
        Integer minKeptScore,
        Integer maxDroppedScore,
        int byteTrimmed,
        List<Dropped> topDropped,
        Map<String, Integer> weights,
        List<String> configWarnings
) {

    /** A bounded sample of dropped members: an id + its integer score (P, or confidenceRank when degenerate). */
    public record Dropped(String id, int score) {
    }

    /** The CLOSED {@code scoreBasis} enum (active fix-context values + degenerate observability values). */
    public static final Set<String> SCORE_BASES = Set.of(
            "multiplicity", "multiplicity+confidence", "multiplicity+role", "multiplicity+confidence+role",
            "confidence", "none");

    /** The deterministic {@code topDropped} cap (plan Decision 6: a small fixed bound ≤10). */
    public static final int TOP_DROPPED_CAP = 5;

    public PackingEvidence {
        topDropped = topDropped == null ? List.of() : List.copyOf(topDropped);
        weights = weights == null ? Map.of() : Map.copyOf(weights);
        configWarnings = configWarnings == null ? List.of() : List.copyOf(configWarnings);
    }

    public static Builder builder(String scoreBasis) {
        return new Builder(scoreBasis);
    }

    /** Mutable builder that yields {@code null} when {@code truncated} is false (the H-4 absent guarantee). */
    public static final class Builder {
        private final String scoreBasis;
        private boolean truncated;
        private int kept;
        private int dropped;
        private Integer minKeptScore;
        private Integer maxDroppedScore;
        private int byteTrimmed;
        private final List<Dropped> dropSamples = new ArrayList<>();
        private Map<String, Integer> weights = Map.of();
        private List<String> configWarnings = List.of();

        private Builder(String scoreBasis) {
            if (!SCORE_BASES.contains(scoreBasis)) {
                throw new IllegalArgumentException("unknown scoreBasis: " + scoreBasis);
            }
            this.scoreBasis = scoreBasis;
        }

        public Builder truncated(boolean value) {
            this.truncated = value;
            return this;
        }

        public Builder kept(int value) {
            this.kept = value;
            return this;
        }

        public Builder dropped(int value) {
            this.dropped = value;
            return this;
        }

        public Builder minKeptScore(int value) {
            this.minKeptScore = value;
            return this;
        }

        public Builder maxDroppedScore(int value) {
            this.maxDroppedScore = value;
            return this;
        }

        public Builder byteTrimmed(int value) {
            this.byteTrimmed = value;
            return this;
        }

        public Builder addDropped(String id, int score) {
            this.dropSamples.add(new Dropped(id, score));
            return this;
        }

        public Builder weights(Map<String, Integer> value) {
            this.weights = value == null ? Map.of() : new LinkedHashMap<>(value);
            return this;
        }

        public Builder configWarnings(List<String> value) {
            this.configWarnings = value == null ? List.of() : List.copyOf(value);
            return this;
        }

        /** Build the block, or {@code null} when the list did not truncate (H-4). */
        public PackingEvidence build() {
            if (!truncated) {
                return null;
            }
            List<Dropped> sorted = new ArrayList<>(dropSamples);
            sorted.sort(Comparator.comparingInt(Dropped::score).reversed().thenComparing(Dropped::id));
            List<Dropped> bounded = sorted.size() > TOP_DROPPED_CAP
                    ? List.copyOf(sorted.subList(0, TOP_DROPPED_CAP)) : List.copyOf(sorted);
            return new PackingEvidence(scoreBasis, kept, dropped, minKeptScore, maxDroppedScore, byteTrimmed,
                    bounded, weights, configWarnings);
        }
    }
}
