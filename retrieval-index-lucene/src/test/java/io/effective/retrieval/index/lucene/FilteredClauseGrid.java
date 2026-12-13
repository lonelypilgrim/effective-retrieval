package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;

import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 388 (FR-008b, SC-002): the filter-combination population — issued tokens on both sides of
 * each site's ceiling, crossed with 0–4 parent filter clauses and a module filter — driven through
 * the real search class with real {@link QueryFilters}.
 *
 * <p>One helper, two consumers. {@code FilteredClauseGridCaptureTest} records every cell on the
 * PRE-feature tree (refusal, or rows and bounds) into a resource; the compare test runs the same
 * cells after the change and holds each cell to its capture. The cell list, the fixture and the
 * serialised shape live here so the two cannot drift apart — a capture and a comparison that build
 * their cells separately are comparing two grids, not one.
 *
 * <p>The fixture is the 385 one-document index: {@code aaaa} and {@code aaab} are the first two
 * generated words, so every token count matches the document through the text tier, and a cell
 * that returns zero rows is a cell whose tier was skipped, not a cell with nothing to match.
 */
final class FilteredClauseGrid {

    private FilteredClauseGrid() {
    }

    static final int[] TOKENS = {340, 341, 342, 400, 1_200};
    static final int[] FILTERS = {0, 1, 2, 3, 4};
    static final boolean[] MODULE = {false, true};

    /** A cell's coordinates; the key is stable so the capture is diffable by hand. */
    record Cell(int tokens, int filters, boolean module) {
        String key() {
            return "t" + tokens + "-f" + filters + "-m" + (module ? "on" : "off");
        }
    }

    /** What a cell produced: a refusal (with the search-class frame that raised it), or rows + bounds. */
    record Outcome(boolean refused, String frame, List<Map<String, Object>> rows,
            List<Map<String, Object>> bounds) {
    }

    static List<Cell> cells() {
        List<Cell> cells = new ArrayList<>();
        for (int tokens : TOKENS) {
            for (int filters : FILTERS) {
                for (boolean module : MODULE) {
                    cells.add(new Cell(tokens, filters, module));
                }
            }
        }
        return cells;
    }

    static LuceneArtifactSearch indexed() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers aaaa aaab",
                        "src/main/java/com/example/OrderService.java")), "generation-388");
        return search;
    }

    /**
     * {@code n} parent filter clauses, added in the order {@code withFilters} adds them: testScope,
     * then the path OR, then the kind OR, then the producer OR. Each is exactly one clause on the
     * rewritten parent whatever it holds inside — a nested OR is not inlined — which the plain-Lucene
     * cells in {@code measurement/lucene-rewrite-cells.txt} measured.
     */
    static QueryFilters filters(int n) {
        return new QueryFilters(
                n >= 3 ? Set.of("java.class") : Set.of(),
                n >= 4 ? Set.of("test-fixture") : Set.of(),
                Set.of(), Set.of(),
                n >= 1 ? TestScope.PROD : TestScope.ANY,
                n >= 2 ? Set.of("**/*.java") : Set.of());
    }

    /** {@code n} distinct four-letter lowercase words: one issued token each, nothing to split on. */
    static String words(int n) {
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

    static Outcome run(Cell cell) {
        LuceneArtifactSearch search = indexed();
        try {
            RetrievalControls controls = DEFAULT_CONTROLS.withQueryFilters(filters(cell.filters()));
            LuceneArtifactSearch.BoundedCandidates result = search.searchCandidatesWithBounds(
                    words(cell.tokens()), null, cell.module() ? "orders" : null, controls);
            return new Outcome(false, null, rows(result.results()), bounds(result.bounds()));
        } catch (org.apache.lucene.search.IndexSearcher.TooManyClauses ex) {
            String frame = "?";
            for (StackTraceElement e : ex.getStackTrace()) {
                if (e.getClassName().endsWith("LuceneArtifactSearch")) {
                    frame = e.getMethodName();
                    break;
                }
            }
            return new Outcome(true, frame, List.of(), List.of());
        } finally {
            search.close();
        }
    }

    /** The row fields FR-005 holds constant: identity, score, phase, matched fields and tokens. */
    static List<Map<String, Object>> rows(List<RankedResult> results) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RankedResult r : results) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", r.id());
            row.put("score", r.score());
            row.put("phase", r.matchPhase().name());
            row.put("matchedFields", r.matchedFields());
            row.put("matchedTokens", r.matchedTokens());
            out.add(row);
        }
        return out;
    }

    static List<Map<String, Object>> bounds(List<QueryBound> bounds) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (QueryBound b : bounds) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("reason", b.reason());
            m.put("retained", b.retained());
            m.put("dropped", b.dropped());
            out.add(m);
        }
        return out;
    }

    static Map<String, Object> toMap(Outcome o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("refused", o.refused());
        if (o.refused()) {
            m.put("frame", o.frame());
        } else {
            m.put("rows", o.rows());
            m.put("bounds", o.bounds());
        }
        return m;
    }
}
