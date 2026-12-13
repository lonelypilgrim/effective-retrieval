package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 369 (T039) — {@code identifierPresent} is EQUALITY on the un-analyzed keyword fields.
 *
 * <p><strong>The containment cell is the load-bearing one.</strong> Containment would let
 * {@code order} resolve against {@code OrderService}, {@code OrderType} and {@code OrderFrequency} —
 * a substring test true of almost any token — and the grounding signal built on it would be silent
 * everywhere for a reason that has nothing to do with grounding. Excluding it makes FEWER tokens
 * resolve, which RAISES both measured rates: the conservative direction, chosen before the
 * measurement and kept here.
 */
class LuceneArtifactSearchIdentifierPresentTest {

    private LuceneArtifactSearch search;

    @BeforeEach
    void indexTheVocabulary() {
        search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders",
                        "OrderService", "com.example.OrderService", "order service", "src/O.java"),
                artifact("java.class:com.example.OrderFrequency", "java.class", "orders",
                        "OrderFrequency", "com.example.OrderFrequency", "order frequency",
                        "src/F.java")),
                "generation-369-identifier");
    }

    @Test
    void aTokenEqualToAStoredNAMEIsPresent() {
        assertThat(search.identifierPresent("orderservice")).isTrue();
    }

    @Test
    void aTokenEqualToAStoredQUALIFIEDNAMEIsPresent() {
        assertThat(search.identifierPresent("com.example.orderservice")).isTrue();
    }

    @Test
    void aTokenEqualToAStoredIDIsPresent() {
        assertThat(search.identifierPresent("java.class:com.example.orderservice")).isTrue();
    }

    @Test
    void aCONTAINMENTONLYTokenIsABSENT() {
        // `order` is a substring of BOTH indexed names and of both qualified names, and of both ids.
        // Equality says absent, and that is the whole point.
        assertThat(search.identifierPresent("order")).isFalse();
        assertThat(search.identifierPresent("service")).isFalse();
        assertThat(search.identifierPresent("frequency")).isFalse();
    }

    @Test
    void aTokenAbsentFromTheVocabularyIsABSENT() {
        assertThat(search.identifierPresent("pharmacydispenseservice")).isFalse();
    }

    @Test
    void nullBlankAndAnUnopenedIndexAllAnswerFalseRatherThanThrowing() {
        assertThat(search.identifierPresent(null)).isFalse();
        assertThat(search.identifierPresent("   ")).isFalse();
        assertThat(new LuceneArtifactSearch().identifierPresent("orderservice"))
                .as("no index open: false, so an unwired search reports the signal rather than "
                        + "throwing, and the emit predicate decides whether that reaches the wire")
                .isFalse();
    }
}
