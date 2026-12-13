package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 289 (FR-001/FR-001a/FR-002/FR-003/FR-004/FR-005): the anchored-MIXED demotion branch of
 * {@link Bm25SuppressionPolicy}. An EXACT/PROBE identity anchor confers set-wide TRUST on membership
 * (feature 144, unchanged), but a co-existing above-HEURISTIC BM25 row must no longer keep reporting
 * the matched artifact's intrinsic confidence — it is honestly re-banded to HEURISTIC, nothing is
 * dropped, order is preserved, and ranks are re-assigned contiguously.
 */
class Bm25SuppressionPolicyMixedDemotionTest {

    private final Bm25SuppressionPolicy policy = new Bm25SuppressionPolicy();

    // (a) AC-001: [EXACT(EXACT), BM25(EXACT, java.method)] -> EXACT untouched, BM25 -> HEURISTIC.
    @Test
    void exactAnchorDemotesExactConfidenceBm25RowToHeuristic() {
        RankedResult exact = row("java.method:com.acme.Foo#bar()", "bar", MatchPhase.EXACT, Confidence.EXACT,
                "java.method");
        RankedResult bm25 = row("java.method:com.acme.Other#zzz()", "zzz", MatchPhase.BM25, Confidence.EXACT,
                "java.method");

        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(List.of(exact, bm25), "anything", false);

        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly(exact.artifactId(), bm25.artifactId());
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.results().get(1).confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(result.droppedCount()).isZero();
        assertThat(result.suppressed()).isFalse();
        assertThat(result.results()).extracting(RankedResult::rank).containsExactly(1, 2);
    }

    // (b) AC-001a: [PROBE, BM25(INFERRED)] -> BM25 -> HEURISTIC (0.85 > 0.55).
    @Test
    void probeAnchorDemotesInferredConfidenceBm25RowToHeuristic() {
        RankedResult probe = row("java.class:com.acme.Foo", "Foo", MatchPhase.PROBE, Confidence.INFERRED,
                "java.class");
        RankedResult bm25 = row("java.method:com.acme.Other#zzz()", "zzz", MatchPhase.BM25, Confidence.INFERRED,
                "java.method");

        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(List.of(probe, bm25), "anything", false);

        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(result.results().get(1).confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(result.droppedCount()).isZero();
        assertThat(result.suppressed()).isFalse();
        assertThat(result.results()).extracting(RankedResult::rank).containsExactly(1, 2);
    }

    // (c) AC-001b: [CONTENT, BM25(EXACT, supported)] (no EXACT/PROBE) -> BM25 reported HEURISTIC via
    // the EXISTING no-anchor loop (FR-004 invariant holds for a CONTENT-anchored set too); CONTENT
    // untouched. The BM25 row must be query-token-SUPPORTED so the no-anchor loop keeps (caps) it
    // rather than dropping it (that would be a membership change, not what this test exercises).
    @Test
    void contentAnchoredSetCapsSupportedBm25RowToHeuristicViaTheExistingNoAnchorLoop() {
        RankedResult content = row("liquibase.changeset:db::a:add-gp", "add-gp", MatchPhase.CONTENT,
                Confidence.EXACT, "liquibase.changeset");
        RankedResult bm25 = row("java.method:com.acme.PatientServiceImpl#savePatient()", "savePatient",
                MatchPhase.BM25, Confidence.EXACT, "java.method");

        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(content, bm25), "savePatient", false);

        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly(content.artifactId(), bm25.artifactId());
        assertThat(result.results().get(0).matchPhase()).isEqualTo(MatchPhase.CONTENT);
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.results().get(1).matchPhase()).isEqualTo(MatchPhase.BM25);
        assertThat(result.results().get(1).confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(result.droppedCount()).isZero();
    }

    // (d) AC-002: [EXACT, PROBE] (no BM25) -> input returned UNCHANGED (equal by value).
    @Test
    void anchoredSetWithNoBm25RowIsReturnedUnchanged() {
        RankedResult exact = row("java.method:com.acme.Foo#bar()", "bar", MatchPhase.EXACT, Confidence.EXACT,
                "java.method");
        RankedResult probe = row("java.class:com.acme.Foo", "Foo", MatchPhase.PROBE, Confidence.INFERRED,
                "java.class");
        List<RankedResult> input = List.of(exact, probe);

        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(input, "anything", false);

        assertThat(result.results()).isEqualTo(input);
        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
    }

    // (d) AC-002: [EXACT, BM25(HEURISTIC)] (BM25 already at floor) -> unchanged.
    @Test
    void anchoredSetWithBm25AlreadyAtHeuristicIsReturnedUnchanged() {
        RankedResult exact = row("java.method:com.acme.Foo#bar()", "bar", MatchPhase.EXACT, Confidence.EXACT,
                "java.method");
        RankedResult bm25 = row("java.method:com.acme.Other#zzz()", "zzz", MatchPhase.BM25, Confidence.HEURISTIC,
                "java.method");
        List<RankedResult> input = List.of(exact, bm25);

        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(input, "anything", false);

        assertThat(result.results()).isEqualTo(input);
        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
    }

    // (e) AC-003: no-anchor all-BM25 unsupported-kind row dropped, survivors capped -- byte-identical
    // to feature 144 (the pre-existing no-anchor loop is untouched by 289).
    @Test
    void noAnchorAllBm25UnsupportedKindRowIsDroppedAndSupportedSurvivorCapped() {
        RankedResult unsupported = row("java.method:com.acme.X#authorizeUser()", "authorizeUser", MatchPhase.BM25,
                Confidence.EXACT, "java.method");
        RankedResult supported = row("java.method:com.acme.Y#savePatient()", "savePatient", MatchPhase.BM25,
                Confidence.EXACT, "java.method");

        Bm25SuppressionPolicy.SuppressionResult result =
                policy.apply(List.of(unsupported, supported), "savePatient", false);

        assertThat(result.results()).extracting(RankedResult::artifactId).containsExactly(supported.artifactId());
        assertThat(result.suppressed()).isTrue();
        assertThat(result.droppedCount()).isEqualTo(1);
        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(result.results().get(0).rank()).isEqualTo(1);
    }

    // (e) AC-003: supported all-BM25 -> capped, not dropped.
    @Test
    void noAnchorAllBm25SupportedSetIsCappedNotDropped() {
        RankedResult a = row("java.method:com.acme.A#savePatient()", "savePatient", MatchPhase.BM25,
                Confidence.EXACT, "java.method");
        RankedResult b = row("java.method:com.acme.B#savePatient()", "savePatient", MatchPhase.BM25,
                Confidence.EXACT, "java.method");

        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(List.of(a, b), "savePatient", false);

        assertThat(result.results()).extracting(RankedResult::artifactId)
                .containsExactly(a.artifactId(), b.artifactId());
        assertThat(result.suppressed()).isFalse();
        assertThat(result.droppedCount()).isZero();
        assertThat(result.results()).allSatisfy(r -> assertThat(r.confidence()).isEqualTo(Confidence.HEURISTIC));
    }

    // (f) AC-004/FR-005: [EXACT, BM25(EXACT)] with includeFuzzyMatches=true -> BM25 still re-banded
    // to HEURISTIC, nothing dropped. includeFuzzyMatches does NOT weaken the MIXED branch.
    @Test
    void fuzzyOptInDoesNotWeakenTheMixedDemotionBranch() {
        RankedResult exact = row("java.method:com.acme.Foo#bar()", "bar", MatchPhase.EXACT, Confidence.EXACT,
                "java.method");
        RankedResult bm25 = row("java.method:com.acme.Other#zzz()", "zzz", MatchPhase.BM25, Confidence.EXACT,
                "java.method");

        Bm25SuppressionPolicy.SuppressionResult result = policy.apply(List.of(exact, bm25), "anything", true);

        assertThat(result.results().get(0).confidence()).isEqualTo(Confidence.EXACT);
        assertThat(result.results().get(1).confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(result.droppedCount()).isZero();
        assertThat(result.suppressed()).isFalse();
    }

    // (g) AC-005: hasHigherConfidenceThanBm25 truth table.
    @Test
    void hasHigherConfidenceThanBm25IsTrueForExactProbeContentFalseForAllBm25OrAllGraph() {
        RankedResult exact = row("java.method:a#e()", "e", MatchPhase.EXACT, Confidence.EXACT, "java.method");
        RankedResult probe = row("java.class:b", "b", MatchPhase.PROBE, Confidence.INFERRED, "java.class");
        RankedResult content = row("liquibase.changeset:c", "c", MatchPhase.CONTENT, Confidence.EXACT,
                "liquibase.changeset");
        RankedResult bm25 = row("java.method:d#f()", "f", MatchPhase.BM25, Confidence.EXACT, "java.method");
        RankedResult graph = row("java.method:g#h()", "h", MatchPhase.GRAPH, Confidence.INFERRED, "java.method");

        assertThat(policy.hasHigherConfidenceThanBm25(List.of(exact, bm25))).isTrue();
        assertThat(policy.hasHigherConfidenceThanBm25(List.of(probe, bm25))).isTrue();
        assertThat(policy.hasHigherConfidenceThanBm25(List.of(content, bm25))).isTrue();
        assertThat(policy.hasHigherConfidenceThanBm25(List.of(bm25))).isFalse();
        assertThat(policy.hasHigherConfidenceThanBm25(List.of(bm25, graph))).isFalse();
        assertThat(policy.hasHigherConfidenceThanBm25(List.of(graph))).isFalse();
    }

    // (g) AC-005: hasIdentityAnchor is true ONLY for EXACT/PROBE (CONTENT -> false) -- the two
    // predicates are distinct.
    @Test
    void hasIdentityAnchorIsTrueOnlyForExactOrProbeNotContent() {
        RankedResult exact = row("java.method:a#e()", "e", MatchPhase.EXACT, Confidence.EXACT, "java.method");
        RankedResult probe = row("java.class:b", "b", MatchPhase.PROBE, Confidence.INFERRED, "java.class");
        RankedResult content = row("liquibase.changeset:c", "c", MatchPhase.CONTENT, Confidence.EXACT,
                "liquibase.changeset");
        RankedResult bm25 = row("java.method:d#f()", "f", MatchPhase.BM25, Confidence.EXACT, "java.method");

        assertThat(policy.hasIdentityAnchor(List.of(exact, bm25))).isTrue();
        assertThat(policy.hasIdentityAnchor(List.of(probe, bm25))).isTrue();
        assertThat(policy.hasIdentityAnchor(List.of(content, bm25))).isFalse();
    }

    private static RankedResult row(String id, String name, MatchPhase phase, Confidence confidence, String kind) {
        return new RankedResult(id, id, name, name, phase, 1, 1.0, List.of("token"), "src/" + name, true,
                "explanation", confidence, List.of(), kind, null, null, null);
    }
}
