package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class LuceneArtifactSearchScoreEligibilityTest {
    private static final String QUERY = "orderservice listall";
    private static final String PROBE_ID = "java.class:com.example.UserOrderService";
    private static final String ARCHIVE_ID = "java.class:com.listall.Archive";
    private static final String DUPLICATE_ID = "java.class:com.example.LegacyOrderAdapter";
    private final LuceneArtifactSearch search = new LuceneArtifactSearch();

    @AfterEach
    void closeIndex() {
        search.close();
    }

    @Test
    void ineligibleMultiTokenProbeDoesNotHideDistinctEligibleBm25Artifact() {
        indexLane();
        // Same corpus and lexical terms, but neither class name matches the reversed leading token.
        // This observes both BM25 routes before the repair, independently of the faulty shortcut.
        assertThat(search.issuedQueryTokens(QUERY)).containsExactly("orderservice", "listall");
        assertThat(search.issuedQueryTokens("listall orderservice"))
                .containsExactly("listall", "orderservice");
        List<RankedResult> lexicalControl = query("listall orderservice", 0.0);
        assertThat(lexicalControl).extracting(RankedResult::artifactId).containsExactly(ARCHIVE_ID, PROBE_ID);
        assertThat(lexicalControl).allSatisfy(row -> assertThat(row.matchPhase()).isEqualTo(MatchPhase.BM25));
        assertThat(lexicalControl.getFirst().score()).isEqualTo(1.0);
        assertThat(lexicalControl.getLast().score()).isGreaterThan(0.0).isLessThan(0.80);

        List<RankedResult> structuralControl = query(QUERY, 0.75);
        assertThat(structuralControl).extracting(RankedResult::artifactId).containsExactly(PROBE_ID);
        assertRow(structuralControl.getFirst(), PROBE_ID, MatchPhase.PROBE, 0.75, 1,
                "nameNormalized", "searchableText");
        assertThat(structuralControl.getFirst().explanation()).contains("type CONTAINS");

        var repaired = search.searchCandidatesWithBounds(QUERY, null, null, controls(0.80));
        assertThat(repaired.results()).extracting(RankedResult::artifactId).containsExactly(ARCHIVE_ID);
        assertRow(repaired.results().getFirst(), ARCHIVE_ID, MatchPhase.BM25, 1.0, 1, "searchableText");
        assertThat(repaired.results().getFirst().matchedTokens()).containsExactly("orderservice", "listall");
        assertThat(repaired.bounds()).isEmpty(); // Bounds record actual caps, not BM25 execution.
    }

    @Test
    void ineligibleSingleTokenProbeDoesNotEraseEligibleBm25Duplicate() {
        search.index(List.of(duplicate("LegacyOrderAdapter", false)), "generation-431");
        List<RankedResult> probeControl = query("order", 0.85);
        assertThat(probeControl).hasSize(1);
        assertRow(probeControl.getFirst(), DUPLICATE_ID, MatchPhase.PROBE, 0.85, 1, "name", "qualifiedName");
        assertThat(probeControl.getFirst().explanation()).isEqualTo("Partial deterministic identifier probe matched");
        assertThat(search.issuedQueryTokens("order!")).containsExactly("order");
        List<RankedResult> lexicalControl = query("order!", 0.0);
        assertThat(lexicalControl).hasSize(1);
        assertRow(lexicalControl.getFirst(), DUPLICATE_ID, MatchPhase.BM25, 1.0, 1, "searchableText");

        List<RankedResult> repaired = query("order", 0.90);
        assertThat(repaired).extracting(RankedResult::artifactId).containsExactly(DUPLICATE_ID);
        assertRow(repaired.getFirst(), DUPLICATE_ID, MatchPhase.BM25, 1.0, 1, "searchableText");
        assertThat(repaired.getFirst().matchedTokens()).containsExactly("order");
        assertThat(repaired.getFirst().explanation()).isEqualTo("Query-local BM25 text match");
    }

    @Test
    void laneBoundaryIsInclusiveAndDefaultsRetainEligibleProbePrecedence() {
        indexLane();
        for (double threshold : new double[] {0.0, 0.25, Math.nextDown(0.75), 0.75}) {
            List<RankedResult> rows = query(QUERY, threshold);
            assertThat(rows).as("eligible probe at %s", threshold)
                    .extracting(RankedResult::artifactId).containsExactly(PROBE_ID);
            assertRow(rows.getFirst(), PROBE_ID, MatchPhase.PROBE, 0.75, 1,
                    "nameNormalized", "searchableText");
        }
        assertThat(search.search(QUERY, null, null, null)).isEqualTo(query(QUERY, 0.25));
        for (double threshold : new double[] {Math.nextUp(0.75), 0.80, 1.0}) {
            List<RankedResult> rows = query(QUERY, threshold);
            assertThat(rows).as("rejected probe at %s", threshold)
                    .extracting(RankedResult::artifactId).containsExactly(ARCHIVE_ID);
            assertRow(rows.getFirst(), ARCHIVE_ID, MatchPhase.BM25, 1.0, 1, "searchableText");
        }
    }

    @Test
    void oneEligibleMultiTokenProbeStillSuppressesBm25AndRejectsItsIneligibleSibling() {
        search.index(List.of(laneProbe(), archive(),
                type("OrderService", "com.example.OrderService", "orderservice listall", false)), "generation-431");

        List<RankedResult> rows = query(QUERY, 0.80);

        assertThat(rows).extracting(RankedResult::artifactId).containsExactly("java.class:com.example.OrderService");
        assertRow(rows.getFirst(), "java.class:com.example.OrderService", MatchPhase.PROBE, 1.0, 1,
                "nameNormalized", "searchableText");
    }

    @Test
    void multiTokenEligibilityUsesDerankedScoreRatherThanRawStructuralScore() {
        String testId = "java.class:com.example.OrderService";
        search.index(List.of(type("OrderService", "com.example.OrderService", QUERY, true), archive()),
                "generation-431");
        List<RankedResult> eligible = query(QUERY, 0.7);
        assertThat(eligible).extracting(RankedResult::artifactId).containsExactly(testId);
        assertRow(eligible.getFirst(), testId, MatchPhase.PROBE, 0.7, 1, "nameNormalized", "searchableText");

        List<RankedResult> rejected = query(QUERY, Math.nextUp(0.7));

        assertThat(rejected).extracting(RankedResult::artifactId).containsExactly(ARCHIVE_ID);
        assertRow(rejected.getFirst(), ARCHIVE_ID, MatchPhase.BM25, 1.0, 1, "searchableText");
    }

    @Test
    void configuredDerankingCanMakeDefaultThresholdNeedFallback() {
        search.configure(new ProjectProfile("p", Path.of("."), List.of(), List.of(),
                Map.of("search", Map.of("testDerankingFactor", 0.2)), List.of(), Map.of(), null),
                diagnostic -> { throw new AssertionError("Unexpected diagnostic: " + diagnostic); });
        search.index(List.of(type("OrderService", "com.example.OrderService", QUERY, true), archive()),
                "generation-431");
        assertRow(query(QUERY, 0.2).getFirst(), "java.class:com.example.OrderService", MatchPhase.PROBE, 0.2, 1,
                "nameNormalized", "searchableText");

        List<RankedResult> rows = search.search(QUERY, null, null, null);

        assertThat(rows).extracting(RankedResult::artifactId).containsExactly(ARCHIVE_ID);
        assertRow(rows.getFirst(), ARCHIVE_ID, MatchPhase.BM25, 1.0, 1, "searchableText");
    }

    @Test
    void duplicateBoundaryKeepsEarlierEligiblePhaseWithoutRenormalizing() {
        search.index(List.of(duplicate("LegacyOrderAdapter", false)), "generation-431");
        for (double threshold : new double[] {0.0, 0.25, Math.nextDown(0.85), 0.85}) {
            List<RankedResult> rows = query("order", threshold);
            assertThat(rows).as("eligible duplicate at %s", threshold).hasSize(1);
            assertRow(rows.getFirst(), DUPLICATE_ID, MatchPhase.PROBE, 0.85, 1, "name", "qualifiedName");
        }
        for (double threshold : new double[] {Math.nextUp(0.85), 0.90, 1.0}) {
            List<RankedResult> rows = query("order", threshold);
            assertThat(rows).as("rejected duplicate at %s", threshold).hasSize(1);
            assertRow(rows.getFirst(), DUPLICATE_ID, MatchPhase.BM25, 1.0, 1, "searchableText");
        }
    }

    @Test
    void adjustedBm25ScoreIsNotRenormalizedAndAllRejectedRoutesStayAbsent() {
        search.index(List.of(duplicate("LegacyOrderAdapter", true)), "generation-431");
        assertRow(query("order", 0.0).getFirst(), DUPLICATE_ID, MatchPhase.PROBE, 0.85 * 0.7, 1,
                "name", "qualifiedName");
        assertRow(query("order!", 0.0).getFirst(), DUPLICATE_ID, MatchPhase.BM25, 0.7, 1, "searchableText");

        assertThat(query("order", Math.nextUp(0.7))).isEmpty();
        List<RankedResult> rows = query("order", 0.7);
        assertThat(rows).hasSize(1);
        assertRow(rows.getFirst(), DUPLICATE_ID, MatchPhase.BM25, 0.7, 1, "searchableText");
    }

    @Test
    void rescuedEqualScoreArtifactsAreUniqueAndHaveContiguousIdOrderedRanks() {
        search.index(List.of(duplicate("LegacyOrderAdapterC", false), duplicate("LegacyOrderAdapterA", false),
                duplicate("LegacyOrderAdapterB", false)), "generation-431");
        List<String> expected = List.of("java.class:com.example.LegacyOrderAdapterA",
                "java.class:com.example.LegacyOrderAdapterB", "java.class:com.example.LegacyOrderAdapterC");
        List<RankedResult> lexicalControl = query("order!", 0.0);
        assertThat(lexicalControl).extracting(RankedResult::artifactId).containsExactlyElementsOf(expected);
        for (int i = 0; i < expected.size(); i++) {
            assertRow(lexicalControl.get(i), expected.get(i), MatchPhase.BM25, 1.0, i + 1, "searchableText");
        }

        List<RankedResult> rows = query("order", 0.90);

        assertThat(rows).extracting(RankedResult::artifactId).containsExactlyElementsOf(expected);
        for (int i = 0; i < expected.size(); i++) {
            assertRow(rows.get(i), expected.get(i), MatchPhase.BM25, 1.0, i + 1, "searchableText");
        }
        assertThat(query("order", 0.90)).isEqualTo(rows);
    }

    @Test
    void eligibleProbeRetainsPhasePriorityOverHigherScoringDistinctBm25() {
        search.index(List.of(duplicate("LegacyOrderAdapter", false),
                type("Archive", "com.listall.Archive", "order", false)), "generation-431");

        List<RankedResult> rows = query("order", 0.80);

        assertThat(rows).extracting(RankedResult::artifactId).containsExactly(DUPLICATE_ID, ARCHIVE_ID);
        assertRow(rows.getFirst(), DUPLICATE_ID, MatchPhase.PROBE, 0.85, 1, "name", "qualifiedName");
        assertRow(rows.getLast(), ARCHIVE_ID, MatchPhase.BM25, 1.0, 2, "searchableText");
    }

    @Test
    void fallbackCanRecoverBothTheProbeArtifactAndADistinctArtifactThroughBm25() {
        // Lane integration, not the dedup witness: rejected multi-token rows never enter rank after D1.
        search.index(List.of(type("UserOrderService", "com.example.UserOrderService", QUERY, false), archive()),
                "generation-431");
        assertThat(query(QUERY, 0.75)).extracting(RankedResult::artifactId).containsExactly(PROBE_ID);

        List<RankedResult> rows = query(QUERY, 0.80);

        assertThat(rows).extracting(RankedResult::artifactId).containsExactly(PROBE_ID, ARCHIVE_ID);
        assertRow(rows.getFirst(), PROBE_ID, MatchPhase.BM25, 1.0, 1, "searchableText");
        assertRow(rows.getLast(), ARCHIVE_ID, MatchPhase.BM25, 1.0, 2, "searchableText");
    }

    @Test
    void noProbeStillReturnsTheTopNormalizedBm25AtThresholdOne() {
        search.index(List.of(archive()), "generation-431");
        List<RankedResult> rows = query(QUERY, 1.0);
        assertThat(rows).hasSize(1);
        assertRow(rows.getFirst(), ARCHIVE_ID, MatchPhase.BM25, 1.0, 1, "searchableText");
    }

    private void indexLane() {
        search.index(List.of(laneProbe(), archive()), "generation-431");
    }

    private static Artifact laneProbe() {
        return type("UserOrderService", "com.example.UserOrderService", QUERY + " filler".repeat(128), false);
    }

    private static Artifact archive() {
        return type("Archive", "com.listall.Archive", QUERY, false);
    }

    private static Artifact duplicate(String name, boolean testSource) {
        return type(name, "com.example." + name, "order", testSource);
    }

    private static Artifact type(String name, String qualifiedName, String body, boolean testSource) {
        String path = "src/" + (testSource ? "test" : "main") + "/java/" + name + ".java:L1-L4";
        return artifact("java.class:" + qualifiedName, "java.class", "orders", name, qualifiedName, body, path);
    }

    private List<RankedResult> query(String query, double minScore) {
        return search.search(query, null, null, controls(minScore));
    }

    private static RetrievalControls controls(double minScore) {
        return new RetrievalControls(minScore, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    private static void assertRow(RankedResult row, String id, MatchPhase phase, double score, int rank,
            String... matchedFields) {
        assertThat(row.artifactId()).isEqualTo(id);
        assertThat(row.matchPhase()).isEqualTo(phase);
        assertThat(row.score()).isEqualTo(score);
        assertThat(row.rank()).isEqualTo(rank);
        assertThat(row.matchedFields()).containsExactly(matchedFields);
        assertThat(row.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(row.evidenceAvailable()).isTrue();
        assertThat(row.kind()).isEqualTo("java.class");
        assertThat(row.module()).isEqualTo("orders");
    }
}
