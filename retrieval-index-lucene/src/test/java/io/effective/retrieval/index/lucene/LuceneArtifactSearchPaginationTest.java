package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

class LuceneArtifactSearchPaginationTest {
    @Test
    void exposesStableRankedCandidatesBeyondMaxResultsForAgentPagination() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.AlphaService", "java.class", "orders",
                        "AlphaService", "com.example.AlphaService", "service alpha",
                        "src/main/java/AlphaService.java:L1-L8"),
                artifact("java.class:com.example.BetaService", "java.class", "orders",
                        "BetaService", "com.example.BetaService", "service beta",
                        "src/main/java/BetaService.java:L1-L8"),
                artifact("java.class:com.example.GammaService", "java.class", "orders",
                        "GammaService", "com.example.GammaService", "service gamma",
                        "src/main/java/GammaService.java:L1-L8"),
                artifact("java.class:com.example.DeltaService", "java.class", "orders",
                        "DeltaService", "com.example.DeltaService", "service delta",
                        "src/main/java/DeltaService.java:L1-L8")));

        RetrievalControls controls = controls(0.0, 2, 100);

        assertThat(search.search("service", null, null, controls))
                .extracting(RankedResult::artifactId)
                .containsExactly(
                        "java.class:com.example.AlphaService",
                        "java.class:com.example.BetaService");
        assertThat(search.searchCandidates("service", null, null, controls))
                .extracting(RankedResult::artifactId)
                .containsExactly(
                        "java.class:com.example.AlphaService",
                        "java.class:com.example.BetaService",
                        "java.class:com.example.DeltaService",
                        "java.class:com.example.GammaService");
        assertThat(search.searchCandidates("service", null, null, controls))
                .extracting(RankedResult::rank)
                .containsExactly(1, 2, 3, 4);
    }

    @Test
    void sameScoreCandidatesUseArtifactIdTieBreakerForPaginationOrder() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.ZetaService", "java.class", "orders",
                        "ZetaService", "com.example.ZetaService", "service",
                        "src/main/java/ZetaService.java:L1-L8"),
                artifact("java.class:com.example.AlphaService", "java.class", "orders",
                        "AlphaService", "com.example.AlphaService", "service",
                        "src/main/java/AlphaService.java:L1-L8"),
                artifact("java.class:com.example.MidService", "java.class", "orders",
                        "MidService", "com.example.MidService", "service",
                        "src/main/java/MidService.java:L1-L8")));

        List<RankedResult> candidates = search.searchCandidates("service", null, null,
                controls(0.0, 1, 100));

        assertThat(candidates).extracting(RankedResult::artifactId).containsExactly(
                "java.class:com.example.AlphaService",
                "java.class:com.example.MidService",
                "java.class:com.example.ZetaService");
        assertThat(candidates).extracting(RankedResult::score).containsExactly(0.85, 0.85, 0.85);
    }

    private RetrievalControls controls(double minScore, int maxResults, int bm25MaxCandidates) {
        return new RetrievalControls(minScore, maxResults, 32768, 8, 8, bm25MaxCandidates,
                true, Set.of(), Set.of());
    }
}
