package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 180 (FR-019) — the internal (NOT serialized) candidate model retaining everything needed to
 * derive {@code whyRelated}/{@code rankEvidence} without inventing it: the minimum hop distance from any
 * seed, the contributing paths, matched prompt tokens, relationship reasons, the per-feature score
 * contributions, and any uncertainty. Mutable during the build; the final scored ordering is produced by
 * {@link RelatedContextScorer}.
 */
public final class RelatedContextCandidate {

    private final Artifact artifact;
    private final boolean seed;
    private int minHop;
    private long pathStrengthBp;
    private String bestEdgeConfidence;
    private final Set<String> matchedPromptTokens = new LinkedHashSet<>();
    private final List<String> relationshipReasons = new ArrayList<>();
    private final Map<String, Long> scoreFeaturesBp = new LinkedHashMap<>();
    private final List<UncertaintyNote> uncertainty = new ArrayList<>();
    private long score;
    private String scoreBand;

    public RelatedContextCandidate(Artifact artifact, boolean seed, int minHop) {
        this.artifact = artifact;
        this.seed = seed;
        this.minHop = minHop;
    }

    public Artifact artifact() { return artifact; }
    public String artifactId() { return artifact.id(); }

    /** The artifact's {@code role} field (in {@code fields}), or null. */
    public String role() {
        Object role = artifact.fields() == null ? null : artifact.fields().get("role");
        return role == null ? null : String.valueOf(role);
    }
    public boolean isSeed() { return seed; }
    public int minHop() { return minHop; }
    public void observeHop(int hop) { if (hop < minHop) { minHop = hop; } }
    public long pathStrengthBp() { return pathStrengthBp; }
    public void addPathStrengthBp(long bp) { this.pathStrengthBp = Math.max(this.pathStrengthBp, bp); }
    public String bestEdgeConfidence() { return bestEdgeConfidence; }
    public void recordEdgeConfidence(String band) {
        if (band != null && (bestEdgeConfidence == null || rank(band) < rank(bestEdgeConfidence))) {
            bestEdgeConfidence = band;
        }
    }

    private static int rank(String band) {
        return switch (band == null ? "" : band) {
            case "EXACT" -> 0;
            case "MANUAL" -> 1;
            case "INFERRED" -> 2;
            default -> 3;
        };
    }

    public Set<String> matchedPromptTokens() { return matchedPromptTokens; }
    public void addMatchedToken(String token) { if (token != null && !token.isBlank()) { matchedPromptTokens.add(token); } }
    public List<String> relationshipReasons() { return relationshipReasons; }
    public void addReason(String reason) {
        if (reason != null && !reason.isBlank() && !relationshipReasons.contains(reason)) {
            relationshipReasons.add(reason);
        }
    }
    public Map<String, Long> scoreFeaturesBp() { return scoreFeaturesBp; }
    public List<UncertaintyNote> uncertainty() { return uncertainty; }
    public void addUncertainty(UncertaintyNote note) { uncertainty.add(note); }

    public long score() { return score; }
    public void setScore(long score) { this.score = score; }
    public String scoreBand() { return scoreBand; }
    public void setScoreBand(String band) { this.scoreBand = band; }
}
