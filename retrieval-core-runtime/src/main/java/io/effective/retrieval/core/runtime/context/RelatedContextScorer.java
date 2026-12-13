package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.runtime.fixcontext.packing.PackingPriority;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingWeights;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Feature 180 (FR-020…FR-022 / D1) — the deterministic, integer-{@code long} basis-point scorer.
 *
 * <p>Reuses 156's discipline ({@link PackingPriority#confBp}, {@link PackingWeights}, integer-{@code long}
 * math, confidence as a bp multiplier) and ADDS BACK the reciprocal-hop term as a fixed
 * {@link #HOP_BP}{@code [hop]} LOOKUP (hop ∈ {0,1,2}) — NOT runtime float division {@code 1/(k+hop)}
 * (preserving the 094/153/173 no-float ordering lesson).
 *
 * <p><b>Structural seed-floor (FR-022):</b> a resolved seed is GUARANTEED to rank #1 by a STRUCTURAL rule
 * here — seeds always sort before non-seeds regardless of bp — NOT by hoping {@code HOP_BP[0]}/the feature
 * weights make a hop-0 seed outscore a high-evidence hop-1 hub. {@code HOP_BP[]} tunes ONLY the non-seed
 * ordering. Among non-seed candidates the total order is {@code score desc → hop asc → artifactId asc}.
 */
public final class RelatedContextScorer {

    /** The reciprocal-hop bp lookup (hop 0/1/2). hopBp[0] > hopBp[1] > hopBp[2]. Integer bp; no float. */
    static final int[] HOP_BP = {3000, 1500, 600};

    static final long SEED_MATCH_BP = 3500;
    static final long LEXICAL_MAX_BP = 2000;
    static final long INTENT_FIT_BP = 1500;
    static final long EVIDENCE_BP_EXACT = 1000;
    static final long EVIDENCE_BP_INFERRED = 600;
    static final long EVIDENCE_BP_HEURISTIC = 300;
    static final long UNCERTAINTY_PENALTY_BP = 1000;

    // scoreBand thresholds (bp on the total).
    static final long BAND_PRIMARY_BP = 8000;
    static final long BAND_SECONDARY_BP = 3500;

    private final PackingWeights weights;

    public RelatedContextScorer() {
        this(PackingWeights.DEFAULT);
    }

    public RelatedContextScorer(PackingWeights weights) {
        this.weights = weights == null ? PackingWeights.DEFAULT : weights;
    }

    /**
     * Scores each candidate (populating its {@code scoreFeaturesBp}, {@code score}, {@code scoreBand}) and
     * returns the candidates in canonical ranked order: seeds first (structural floor), then non-seeds by
     * {@code score desc → hop asc → artifactId asc}.
     */
    public List<RelatedContextCandidate> rank(List<RelatedContextCandidate> candidates, RelatedIntent intent,
                                              int promptTokenCount) {
        for (RelatedContextCandidate c : candidates) {
            score(c, intent, promptTokenCount);
        }
        List<RelatedContextCandidate> ordered = new ArrayList<>(candidates);
        ordered.sort(orderingComparator());
        return ordered;
    }

    /** The total order: seeds before non-seeds (structural floor); then score desc, hop asc, id asc. */
    static Comparator<RelatedContextCandidate> orderingComparator() {
        return Comparator
                .comparing((RelatedContextCandidate c) -> c.isSeed() ? 0 : 1)
                .thenComparing(Comparator.comparingLong(RelatedContextCandidate::score).reversed())
                .thenComparingInt(RelatedContextCandidate::minHop)
                .thenComparing(RelatedContextCandidate::artifactId);
    }

    /** Computes the integer-bp total for one candidate and stamps its per-feature contributions + band. */
    long score(RelatedContextCandidate c, RelatedIntent intent, int promptTokenCount) {
        long total = 0;
        c.scoreFeaturesBp().clear();

        if (c.isSeed()) {
            total += SEED_MATCH_BP;
            c.scoreFeaturesBp().put("seedMatch", SEED_MATCH_BP);
        }

        long lexicalBp = lexicalBp(c, promptTokenCount);
        if (lexicalBp > 0) {
            total += lexicalBp;
            c.scoreFeaturesBp().put("lexical", lexicalBp);
        }

        int hop = Math.max(0, Math.min(HOP_BP.length - 1, c.minHop()));
        long hopBp = HOP_BP[hop];
        total += hopBp;
        c.scoreFeaturesBp().put("hop", hopBp);

        long pathStrengthBp = c.pathStrengthBp();
        if (pathStrengthBp > 0) {
            total += pathStrengthBp;
            c.scoreFeaturesBp().put("pathStrength", pathStrengthBp);
        }

        // intent-fit: a small fixed boost when the candidate kind aligns with the intent's emphasis.
        long intentFitBp = intentFitBp(c, intent);
        if (intentFitBp > 0) {
            total += intentFitBp;
            c.scoreFeaturesBp().put("intentFit", intentFitBp);
        }

        long evidenceBp = evidenceQualityBp(c.bestEdgeConfidence());
        if (evidenceBp > 0) {
            total += evidenceBp;
            c.scoreFeaturesBp().put("evidenceQuality", evidenceBp);
        }

        long roleBp = roleContributionBp(c);
        if (roleBp != 0) {
            total += roleBp;
            c.scoreFeaturesBp().put("role", roleBp);
        }

        if (!c.uncertainty().isEmpty()) {
            total -= UNCERTAINTY_PENALTY_BP;
            c.scoreFeaturesBp().put("uncertaintyPenalty", -UNCERTAINTY_PENALTY_BP);
        }

        c.setScore(total);
        c.setScoreBand(band(total));
        return total;
    }

    private long lexicalBp(RelatedContextCandidate c, int promptTokenCount) {
        if (promptTokenCount <= 0 || c.matchedPromptTokens().isEmpty()) {
            return 0;
        }
        // proportion of prompt tokens matched, scaled to LEXICAL_MAX_BP, integer math.
        long matched = c.matchedPromptTokens().size();
        long bp = (LEXICAL_MAX_BP * matched) / promptTokenCount;
        return Math.min(LEXICAL_MAX_BP, bp);
    }

    private long intentFitBp(RelatedContextCandidate c, RelatedIntent intent) {
        String kind = c.artifact().kind();
        if (kind == null) {
            return 0;
        }
        if (intent == RelatedIntent.MODIFY) {
            // modify emphasizes methods + tests (change blast radius + verification).
            if (kind.startsWith("java.method") || kind.startsWith("test")) {
                return INTENT_FIT_BP;
            }
        } else {
            // understand emphasizes persistence + entrypoints + docs (orientation).
            if (kind.startsWith("db.") || kind.contains("table") || kind.startsWith("doc")
                    || kind.contains("endpoint") || kind.contains("entry")) {
                return INTENT_FIT_BP;
            }
        }
        return 0;
    }

    private long evidenceQualityBp(String band) {
        return switch (band == null ? "" : band) {
            case "EXACT", "MANUAL" -> EVIDENCE_BP_EXACT;
            case "INFERRED" -> EVIDENCE_BP_INFERRED;
            case "HEURISTIC" -> EVIDENCE_BP_HEURISTIC;
            default -> 0;
        };
    }

    private long roleContributionBp(RelatedContextCandidate c) {
        String role = c.role();
        if (role == null) {
            return 0;
        }
        int roleBp = weights.roleBp(role);
        // express the deviation from the neutral default as a small bp delta, integer math.
        return (long) (roleBp - PackingWeights.DEFAULT_ROLE_BP) / 100;
    }

    static String band(long total) {
        if (total >= BAND_PRIMARY_BP) {
            return "primary";
        }
        if (total >= BAND_SECONDARY_BP) {
            return "secondary";
        }
        return "peripheral";
    }

    /** Static path-strength helper: edge confidence bp × intent link weight bp / 10000 (156 discipline). */
    public long pathStrengthBp(String edgeConfidenceBand, int intentLinkWeightBp) {
        long confBp = PackingPriority.confBp(edgeConfidenceBand, weights);
        return (confBp * intentLinkWeightBp) / 10000L;
    }
}
