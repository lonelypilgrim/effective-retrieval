package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;

import io.effective.retrieval.core.api.model.QueryBound;
import java.util.List;

/**
 * Feature 385 (FR-013): shared setup for the three latent-cap isolation tests.
 *
 * <p>Those three ceilings are reached at roughly a thousand distinct tokens each, while the
 * text-scoring fan-out reaches its own at 342 — so on any ordinary query the fan-out cap is the one
 * that fires. An end-to-end test naming a latent cap would in fact be asserting the fan-out's, and
 * would stay green with the latent cap deleted. Each isolation test therefore drives its own loop
 * past its own ceiling and asserts that the code which fired is <b>its own</b>.
 */
final class LatentCapFixture {

    private LatentCapFixture() {
    }

    /** Comfortably past every per-builder ceiling in the probe path. */
    static final int TOKENS = 1_200;

    static LuceneArtifactSearch indexed() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java")), "generation-385");
        return search;
    }

    /** {@code n} distinct four-letter lowercase words: no digit, no case boundary, nothing to split. */
    static String distinctWords(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                b.append(' ');
            }
            int v = i;
            char[] out = new char[4];
            for (int p = 3; p >= 0; p--) {
                out[p] = (char) ('a' + (v % 26));
                v /= 26;
            }
            b.append(out);
        }
        return b.toString();
    }

    static List<QueryBound> boundsFor(String query) {
        LuceneArtifactSearch search = indexed();
        try {
            return search.searchCandidatesWithBounds(query, null, null, DEFAULT_CONTROLS).bounds();
        } finally {
            search.close();
        }
    }

    static LuceneArtifactSearch.BoundedCandidates boundsAndResultsFor(String query) {
        LuceneArtifactSearch search = indexed();
        try {
            return search.searchCandidatesWithBounds(query, null, null, DEFAULT_CONTROLS);
        } finally {
            search.close();
        }
    }

    static Throwable throwableFor(String query) {
        LuceneArtifactSearch search = indexed();
        try {
            search.searchCandidatesWithBounds(query, null, null, DEFAULT_CONTROLS);
            return null;
        } catch (Throwable ex) {
            return ex;
        } finally {
            search.close();
        }
    }
}
