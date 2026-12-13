package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 310 — row builders shared by the placement test classes.
 *
 * <p>Deliberately tiny and explicit: the placement tests assert EXACT served orders, so a row's
 * identity has to be readable at a glance in an expected-order list. Ids are {@code L1..Ln} and
 * {@code A1..An} so an assertion failure prints an order a human can diff by eye.
 */
final class AppendixPlacementTestRows {

    private AppendixPlacementTestRows() {
    }

    /** A lexical row. Ranks are 1-based and contiguous, as the lexical path produces them. */
    static List<RankedResult> lexical(int count) {
        List<RankedResult> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rows.add(new RankedResult("L" + (i + 1), "L" + (i + 1), MatchPhase.BM25, i + 1,
                    0.9 - (i * 0.001), List.of("name"), "lexical match"));
        }
        return rows;
    }

    /**
     * An appendix block as {@link GraphExpansionReranker} produces it: {@link MatchPhase#GRAPH},
     * ranks starting at {@code baseRank + 1} where {@code baseRank = lexicalSize} — the very
     * arithmetic feature 310 replaces, reproduced here so the tests exercise real input shapes.
     */
    static List<RankedResult> appendix(int count, int lexicalSize) {
        List<RankedResult> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rows.add(new RankedResult("A" + (i + 1), "A" + (i + 1), MatchPhase.GRAPH,
                    lexicalSize + i + 1, 1.0 - (i * 0.01), List.of(), "calls (EXACT) from seed"));
        }
        return rows;
    }

    /** A GRAPH row carrying full provenance — used by the row-identity (P2) assertions. */
    static RankedResult graphRowWithProvenance(String id, int rank) {
        return new RankedResult(id, id, id, "org.example." + id, MatchPhase.GRAPH, rank, 0.85,
                List.of(), "src/main/java/org/example/" + id + ".java:42", true,
                "reverse calls edge (EXACT) from seed PatientService", Confidence.EXACT,
                List.of("callers"), "java.class", "api", null, null, null, "service");
    }

    /**
     * Feature 364 — a merged list written as a shape string, e.g. {@code "LALAL"} for
     * {@code L1, A1, L2, A2, L3}. The appendix-window tests assert exact ordered ids over
     * INTERLEAVED merges, which no placement strategy produces today; spelling the shape out beats
     * hand-assembling six-row lists whose interleaving is the whole point of the case.
     */
    static List<RankedResult> merged(String shape) {
        List<RankedResult> rows = new ArrayList<>(shape.length());
        int lex = 0;
        int app = 0;
        for (int i = 0; i < shape.length(); i++) {
            char c = shape.charAt(i);
            if (c == 'L') {
                lex++;
                rows.add(new RankedResult("L" + lex, "L" + lex, MatchPhase.BM25, i + 1,
                        0.9 - (i * 0.001), List.of("name"), "lexical match"));
            } else if (c == 'A') {
                app++;
                rows.add(new RankedResult("A" + app, "A" + app, MatchPhase.GRAPH, i + 1,
                        1.0 - (i * 0.01), List.of(), "calls (EXACT) from seed"));
            } else {
                throw new IllegalArgumentException("shape must contain only 'L' and 'A': " + shape);
            }
        }
        return rows;
    }

    /** The served ids, in order — the form every exact-order assertion compares. */
    static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    /** The served ranks, in order — asserted for contiguity (P3). */
    static List<Integer> ranks(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::rank).toList();
    }

    /** {@code 1..n} — the only rank sequence P3 permits. */
    static List<Integer> contiguous(int n) {
        List<Integer> expected = new ArrayList<>(n);
        for (int i = 1; i <= n; i++) {
            expected.add(i);
        }
        return expected;
    }
}
