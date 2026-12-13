package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T008 / FR-020…FR-022) — the integer-bp scorer. Asserts: the structural seed-floor (seed
 * ranks #1 even when a hop-1 hub has higher feature bp), exact bp totals on hand-built non-seed candidates,
 * hop discrimination among non-seeds, tie-break determinism, and band assignment at thresholds.
 */
class RelatedContextScorerTest {

    private static Artifact artifact(String id, String kind) {
        Evidence ev = new Evidence("fixture", "src/X.java", 1, 2, "decl", "declaration", Confidence.EXACT);
        return new Artifact(id, kind, "root", id.substring(id.indexOf(':') + 1), id, "summary", "",
                "src/X.java", Map.of(), "fixture", "gen-1", List.of(ev));
    }

    private static RelatedContextCandidate seed(String id) {
        return new RelatedContextCandidate(artifact(id, "java.method"), true, 0);
    }

    private static RelatedContextCandidate node(String id, String kind, int hop) {
        return new RelatedContextCandidate(artifact(id, kind), false, hop);
    }

    @Test
    void seedRanksFirstEvenWhenAHopOneHubHasHigherFeatureBp() {
        RelatedContextCandidate seed = seed("java.method:a.b.save");
        RelatedContextCandidate hub = node("java.class:a.b.Hub", "java.class", 1);
        hub.addPathStrengthBp(50_000); // an absurdly high feature bp
        hub.recordEdgeConfidence("EXACT");

        RelatedContextScorer scorer = new RelatedContextScorer();
        List<RelatedContextCandidate> ranked = scorer.rank(List.of(hub, seed), RelatedIntent.UNDERSTAND, 0);

        assertThat(ranked.get(0).isSeed()).isTrue();
        assertThat(ranked.get(0).artifactId()).isEqualTo("java.method:a.b.save");
        // The hub outscores the seed on raw bp, but the structural floor keeps the seed at rank #1.
        assertThat(hub.score()).isGreaterThan(seed.score());
    }

    @Test
    void exactBpTotalOnANonSeedCandidate() {
        RelatedContextCandidate c = node("db.table:patient", "db.table", 1);
        c.recordEdgeConfidence("EXACT");
        c.addPathStrengthBp(4200);
        RelatedContextScorer scorer = new RelatedContextScorer();
        long total = scorer.score(c, RelatedIntent.UNDERSTAND, 0);
        // hop[1]=1500 + pathStrength 4200 + intentFit (db.) 1500 + evidence EXACT 1000 = 8200
        assertThat(total).isEqualTo(1500 + 4200 + 1500 + 1000);
        assertThat(c.scoreFeaturesBp()).containsEntry("hop", 1500L)
                .containsEntry("pathStrength", 4200L)
                .containsEntry("intentFit", 1500L)
                .containsEntry("evidenceQuality", 1000L);
    }

    @Test
    void hopDiscriminatesAmongNonSeeds() {
        RelatedContextCandidate hop0 = node("java.method:m0", "java.method", 0);
        RelatedContextCandidate hop1 = node("java.method:m1", "java.method", 1);
        RelatedContextCandidate hop2 = node("java.method:m2", "java.method", 2);
        RelatedContextScorer scorer = new RelatedContextScorer();
        scorer.score(hop0, RelatedIntent.UNDERSTAND, 0);
        scorer.score(hop1, RelatedIntent.UNDERSTAND, 0);
        scorer.score(hop2, RelatedIntent.UNDERSTAND, 0);
        assertThat(hop0.score()).isGreaterThan(hop1.score());
        assertThat(hop1.score()).isGreaterThan(hop2.score());
    }

    @Test
    void tieBreakIsDeterministicByHopThenArtifactId() {
        RelatedContextCandidate a = node("java.method:zzz", "java.method", 1);
        RelatedContextCandidate b = node("java.method:aaa", "java.method", 1);
        RelatedContextScorer scorer = new RelatedContextScorer();
        // identical features → identical score → tie-break by artifactId asc
        List<RelatedContextCandidate> ranked = scorer.rank(List.of(a, b), RelatedIntent.UNDERSTAND, 0);
        assertThat(ranked.get(0).artifactId()).isEqualTo("java.method:aaa");
        assertThat(ranked.get(1).artifactId()).isEqualTo("java.method:zzz");
    }

    @Test
    void bandAssignmentAtThresholds() {
        assertThat(RelatedContextScorer.band(8000)).isEqualTo("primary");
        assertThat(RelatedContextScorer.band(7999)).isEqualTo("secondary");
        assertThat(RelatedContextScorer.band(3500)).isEqualTo("secondary");
        assertThat(RelatedContextScorer.band(3499)).isEqualTo("peripheral");
    }

    @Test
    void lexicalContributionScalesWithMatchedTokenProportion() {
        RelatedContextCandidate c = node("java.method:loadFoo", "java.method", 1);
        c.addMatchedToken("load");
        c.addMatchedToken("foo");
        RelatedContextScorer scorer = new RelatedContextScorer();
        // 2 of 4 prompt tokens matched → LEXICAL_MAX_BP * 2 / 4 = 1000.
        scorer.score(c, RelatedIntent.UNDERSTAND, 4);
        assertThat(c.scoreFeaturesBp()).containsEntry("lexical", 1000L);
    }

    @Test
    void lexicalIsZeroWithNoPromptTokens() {
        RelatedContextCandidate c = node("java.method:x", "java.method", 1);
        c.addMatchedToken("x");
        new RelatedContextScorer().score(c, RelatedIntent.UNDERSTAND, 0);
        assertThat(c.scoreFeaturesBp()).doesNotContainKey("lexical");
    }

    @Test
    void modifyIntentFitBoostsMethodsAndTestsNotTables() {
        RelatedContextCandidate method = node("java.method:m", "java.method", 1);
        RelatedContextCandidate table = node("db.table:t", "db.table", 1);
        RelatedContextScorer scorer = new RelatedContextScorer();
        scorer.score(method, RelatedIntent.MODIFY, 0);
        scorer.score(table, RelatedIntent.MODIFY, 0);
        assertThat(method.scoreFeaturesBp()).containsEntry("intentFit", RelatedContextScorer.INTENT_FIT_BP);
        assertThat(table.scoreFeaturesBp()).doesNotContainKey("intentFit");
    }

    @Test
    void pathStrengthHelperUsesIntegerBpMath() {
        RelatedContextScorer scorer = new RelatedContextScorer();
        // EXACT confBp (10000) * weight 9000 / 10000 = 9000.
        assertThat(scorer.pathStrengthBp("EXACT", 9000)).isEqualTo(9000);
        // HEURISTIC confBp is lower → a smaller path strength.
        assertThat(scorer.pathStrengthBp("HEURISTIC", 9000))
                .isLessThan(scorer.pathStrengthBp("EXACT", 9000));
    }

    @Test
    void evidenceQualityOrdersExactAboveInferredAboveHeuristic() {
        RelatedContextCandidate exact = node("java.method:e", "java.method", 1);
        exact.recordEdgeConfidence("EXACT");
        RelatedContextCandidate inferred = node("java.method:i", "java.method", 1);
        inferred.recordEdgeConfidence("INFERRED");
        RelatedContextCandidate heuristic = node("java.method:h", "java.method", 1);
        heuristic.recordEdgeConfidence("HEURISTIC");
        RelatedContextScorer scorer = new RelatedContextScorer();
        scorer.score(exact, RelatedIntent.UNDERSTAND, 0);
        scorer.score(inferred, RelatedIntent.UNDERSTAND, 0);
        scorer.score(heuristic, RelatedIntent.UNDERSTAND, 0);
        assertThat(exact.scoreFeaturesBp().get("evidenceQuality"))
                .isEqualTo(RelatedContextScorer.EVIDENCE_BP_EXACT);
        assertThat(inferred.scoreFeaturesBp().get("evidenceQuality"))
                .isEqualTo(RelatedContextScorer.EVIDENCE_BP_INFERRED);
        assertThat(heuristic.scoreFeaturesBp().get("evidenceQuality"))
                .isEqualTo(RelatedContextScorer.EVIDENCE_BP_HEURISTIC);
    }

    @Test
    void uncertaintyPenaltyReducesTheTotal() {
        RelatedContextCandidate clean = node("java.method:c", "java.method", 1);
        RelatedContextCandidate noisy = node("java.method:n", "java.method", 1);
        noisy.addUncertainty(new UncertaintyNote("source_only", "low signal", null));
        RelatedContextScorer scorer = new RelatedContextScorer();
        scorer.score(clean, RelatedIntent.UNDERSTAND, 0);
        scorer.score(noisy, RelatedIntent.UNDERSTAND, 0);
        assertThat(clean.score() - noisy.score()).isEqualTo(RelatedContextScorer.UNCERTAINTY_PENALTY_BP);
    }
}
