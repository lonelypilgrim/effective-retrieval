package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RankedResultTest {
    @Test
    void preservesDisplayEvidenceRankingAndConfidenceFields() {
        RankedResult result = new RankedResult("java.class:OrderService", "java.class:OrderService",
                "OrderService", "com.example.OrderService", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "src/main/java/com/example/OrderService.java:L12-L42",
                true, "Exact artifact ID match");

        assertThat(result.name()).isEqualTo("OrderService");
        assertThat(result.qualifiedName()).isEqualTo("com.example.OrderService");
        assertThat(result.sourceLocation()).isEqualTo("src/main/java/com/example/OrderService.java:L12-L42");
        assertThat(result.evidenceAvailable()).isTrue();
        assertThat(result.matchPhase()).isEqualTo(MatchPhase.EXACT);
        assertThat(result.score()).isEqualTo(1.0);
        assertThat(result.rank()).isEqualTo(1);
        assertThat(result.matchedFields()).containsExactly("id");
        assertThat(result.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void preservesExplicitSearchConfidenceSeparateFromRankScore() {
        RankedResult result = new RankedResult("java.class:OrderRepository", "java.class:OrderRepository",
                "OrderRepository", "com.example.OrderRepository", MatchPhase.BM25, 4, 0.42,
                List.of("searchableText"), "src/main/java/com/example/OrderRepository.java:L7-L31",
                true, "BM25 text match", Confidence.INFERRED);

        assertThat(result.score()).isEqualTo(0.42);
        assertThat(result.confidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void defaultsMissingQualifiedNameAndUnavailableEvidenceForLegacyConstruction() {
        RankedResult result = new RankedResult("spring.bean:orderService", "spring.bean:orderService",
                MatchPhase.PROBE, 2, 0.85, List.of("name"), "Partial deterministic identifier probe matched");

        assertThat(result.name()).isEqualTo("spring.bean:orderService");
        assertThat(result.qualifiedName()).isEqualTo("");
        assertThat(result.sourceLocation()).isEqualTo("");
        assertThat(result.evidenceAvailable()).isFalse();
        assertThat(result.rank()).isEqualTo(2);
        assertThat(result.score()).isEqualTo(0.85);
        assertThat(result.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void exactFactoryUsesExactConfidence() {
        RankedResult result = RankedResult.exact("java.class:OrderService", "java.class:OrderService", 1);

        assertThat(result.matchPhase()).isEqualTo(MatchPhase.EXACT);
        assertThat(result.score()).isEqualTo(1.0);
        assertThat(result.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void matchedTokensDefaultsToEmptyListForLegacyConstructors() {
        RankedResult fromLegacy12 = new RankedResult("java.class:Svc", "java.class:Svc",
                "Svc", "com.example.Svc", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "src/main/java/com/example/Svc.java:L1", true, "exact");
        RankedResult fromLegacy11 = new RankedResult("java.class:Svc", "java.class:Svc",
                "Svc", "com.example.Svc", MatchPhase.EXACT, 1, 1.0,
                List.of("id"), "src/main/java/com/example/Svc.java:L1", true, "exact",
                Confidence.EXACT);
        RankedResult fromLegacy7 = new RankedResult("spring.bean:svc", "spring.bean:svc",
                MatchPhase.PROBE, 2, 0.85, List.of("name"), "partial");
        RankedResult fromFactory = RankedResult.exact("java.class:Svc", "java.class:Svc", 1);

        assertThat(fromLegacy12.matchedTokens()).isEmpty();
        assertThat(fromLegacy11.matchedTokens()).isEmpty();
        assertThat(fromLegacy7.matchedTokens()).isEmpty();
        assertThat(fromFactory.matchedTokens()).isEmpty();
    }

    @Test
    void matchedTokensIsImmutableAndCopied() {
        java.util.ArrayList<String> mutable = new java.util.ArrayList<>(java.util.List.of("container", "search"));
        RankedResult result = new RankedResult("java.class:ContainerSearch", "java.class:ContainerSearch",
                "ContainerSearch", "com.example.ContainerSearch", MatchPhase.BM25, 1, 0.7,
                List.of("searchableText"), "src/main/java/com/example/ContainerSearch.java:L1",
                true, "expansion match", Confidence.INFERRED, mutable);

        mutable.add("mutated");

        assertThat(result.matchedTokens()).containsExactly("container", "search");
        assertThatThrownBy(() -> result.matchedTokens().add("forbidden"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsInvalidRankAndOutOfBoundsScore() {
        assertThatThrownBy(() -> new RankedResult("java.class:OrderService", "java.class:OrderService",
                "OrderService", "com.example.OrderService", MatchPhase.EXACT, 0, 1.0,
                List.of("id"), "src/main/java/OrderService.java:L1", true, "bad rank"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rank");

        assertThatThrownBy(() -> new RankedResult("java.class:OrderService", "java.class:OrderService",
                "OrderService", "com.example.OrderService", MatchPhase.BM25, 1, 1.01,
                List.of("searchableText"), "src/main/java/OrderService.java:L1", true, "bad score"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("score");
    }
}
