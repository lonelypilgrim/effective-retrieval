package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.appendix;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.contiguous;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.ids;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.lexical;
import static io.effective.retrieval.core.runtime.service.search.AppendixPlacementTestRows.ranks;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 310 (T005) — {@code trailing} is today's order, exactly.
 *
 * <p>The load-bearing assertion is {@link #reAnchoredRanksEqualThePreFeatureRankIntegers()}: feature
 * 280's {@link GraphExpansionReranker} already stamps appendix row {@code i} with
 * {@code lexical.size() + i + 1}, which IS that row's 1-based position in {@code L ++ A}. So
 * re-anchoring the trailing merge cannot change a single integer — which is why SC-008 can assert
 * byte-identity against the pre-feature build, and why this strategy is a legitimate A/B control
 * arm rather than an approximation of one.
 */
class TrailingPlacementTest {

    private final AppendixPlacementStrategy trailing = new TrailingPlacement();

    @Test
    void nameIsTheContractString() {
        assertThat(trailing.name()).isEqualTo("trailing");
    }

    @Test
    void appendixFollowsTheEntireLexicalBlock() {
        List<RankedResult> placed = trailing.place(lexical(4), appendix(3, 4), 20);

        assertThat(ids(placed)).containsExactly("L1", "L2", "L3", "L4", "A1", "A2", "A3");
    }

    @Test
    void reAnchoredRanksEqualThePreFeatureRankIntegers() {
        List<RankedResult> lexicalRows = lexical(173);
        List<RankedResult> appendixRows = appendix(25, 173);
        // What the pre-feature build served: the reranker's own rank on every row, untouched.
        List<Integer> preFeatureRanks = new ArrayList<>();
        lexicalRows.forEach(row -> preFeatureRanks.add(row.rank()));
        appendixRows.forEach(row -> preFeatureRanks.add(row.rank()));

        List<RankedResult> placed = trailing.place(lexicalRows, appendixRows, 20);

        assertThat(ranks(placed)).isEqualTo(preFeatureRanks);
        assertThat(ranks(placed)).isEqualTo(contiguous(198));
        // The moat-07 shape: correct rows, ranks 174-198, nine pages below a 20-row window.
        assertThat(placed.get(173).artifactId()).isEqualTo("A1");
        assertThat(placed.get(173).rank()).isEqualTo(174);
    }

    @Test
    void maxResultsIsIgnored() {
        List<String> atFive = ids(trailing.place(lexical(30), appendix(10, 30), 5));
        List<String> atOneHundred = ids(trailing.place(lexical(30), appendix(10, 30), 100));

        assertThat(atFive).isEqualTo(atOneHundred);
    }
}
