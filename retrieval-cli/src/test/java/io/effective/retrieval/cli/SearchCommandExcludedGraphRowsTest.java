package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.SearchCommand;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryGrounding;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 516 (FR-006, contract "CLI text"): {@code SearchCommand.render}'s {@code Confidence:} line names the
 * rows a marked page's confidence left out, exactly when the JSON form carries {@code excludedGraphRows}.
 * Every other line is the merge base's.
 */
class SearchCommandExcludedGraphRowsTest {

    private static final String MARKED = "; none is named by the request (noExactMatch)";

    private static RankedResult row(String name, int rank, MatchPhase phase, Confidence confidence) {
        return new RankedResult("java.class:com.acme." + name, "java.class:com.acme." + name, name,
                "com.acme." + name, phase, rank, 1.0 / rank, List.of("name"), "src/com/acme/" + name + ".java:L1",
                true, "fixture", confidence);
    }

    private static AgentNavigationResponse<RankedResult> page(List<RankedResult> rows, String summary,
            ResponseConfidence confidence, QueryGrounding grounding) {
        return new AgentNavigationResponse<>("gen-516", rows, summary,
                rows.stream().map(RankedResult::artifactId).toList(), false, 256, null, List.of(), confidence,
                List.of(), null, null, grounding);
    }

    private static QueryGrounding grounding() {
        return new QueryGrounding("gen-516", List.of("mybatisdaoxqz"), "No indexed artifact contains mybatisdaoxqz.");
    }

    private static String confidenceLine(String rendered) {
        return rendered.lines().filter(line -> line.startsWith("Confidence: ")).findFirst().orElseThrow();
    }

    private static String render(AgentNavigationResponse<RankedResult> response) {
        return new SearchCommand("MybatisDaoXqz", null, null, 0.0, 10, 65536).render(response);
    }

    @Test
    void aMixedMarkedPageNamesTheLeftOutRows() {
        List<RankedResult> rows = List.of(
                row("LexicalA", 1, MatchPhase.BM25, Confidence.HEURISTIC),
                row("LexicalB", 2, MatchPhase.BM25, Confidence.HEURISTIC),
                row("AcmePropertyService", 3, MatchPhase.GRAPH, Confidence.EXACT));

        String rendered = render(page(rows, "3 ranked result(s)" + MARKED,
                ResponseConfidenceCalculator.fromRequestMatchedRows(rows), grounding()));

        assertThat(rendered.lines().findFirst().orElseThrow()).isEqualTo("3 ranked result(s)" + MARKED);
        assertThat(confidenceLine(rendered))
                .isEqualTo("Confidence: highest=HEURISTIC, lowest=HEURISTIC, counts={HEURISTIC=2}, excludedGraphRows=1");
    }

    @Test
    void aGraphOnlyMarkedPageNamesEveryRow() {
        List<RankedResult> rows = List.of(row("AcmePropertyService", 1, MatchPhase.GRAPH, Confidence.EXACT));

        String rendered = render(page(rows, "1 ranked result(s)" + MARKED,
                ResponseConfidenceCalculator.fromRequestMatchedRows(rows), grounding()));

        assertThat(confidenceLine(rendered))
                .isEqualTo("Confidence: highest=null, lowest=null, counts={}, excludedGraphRows=1");
    }

    @Test
    void anUnmarkedPageWithAGraphRowKeepsTheMergeBaseLine() {
        List<RankedResult> rows = List.of(
                row("MybatisStorageDao", 1, MatchPhase.PROBE, Confidence.EXACT),
                row("AcmePropertyService", 2, MatchPhase.GRAPH, Confidence.EXACT));

        String rendered = render(page(rows, "2 ranked result(s)", ResponseConfidenceCalculator.fromRankedResults(rows),
                null));

        assertThat(confidenceLine(rendered)).isEqualTo("Confidence: highest=EXACT, lowest=EXACT, counts={EXACT=2}");
    }

    @Test
    void aMarkedPageWithoutGraphRowsKeepsTheMergeBaseLine() {
        List<RankedResult> rows = List.of(row("LexicalA", 1, MatchPhase.BM25, Confidence.HEURISTIC));

        String rendered = render(page(rows, "1 ranked result(s)" + MARKED,
                ResponseConfidenceCalculator.fromRequestMatchedRows(rows), grounding()));

        assertThat(confidenceLine(rendered))
                .isEqualTo("Confidence: highest=HEURISTIC, lowest=HEURISTIC, counts={HEURISTIC=1}");
        assertThat(rendered).contains("NoExactMatch: true");
    }
}
