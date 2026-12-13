package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 091a (Gate-1 C1) characterization: BM25 absolute normalized scores rescale under filtering
 * because normalization is over the (filtered) returned docs, but the relative ORDER is invariant. The
 * query "coverage" matches only via the BM25 phase (no name/id probe hit), and the fixture is shaped so
 * the unfiltered BM25 top hit mentions "coverage" most strongly. Filtering it out via prohibitedTokens
 * renormalizes the new top survivor to 1.0 — this test DOCUMENTS that rescale (does not forbid it) while
 * asserting order preserved and set == unfiltered-minus-excluded.
 */
class LuceneArtifactSearchBm25FilterRescaleTest {

    private static final RetrievalControls CONTROLS =
            new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());

    private LuceneArtifactSearch indexed() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                // strongest "coverage" signal (repeated) ⇒ top BM25 hit unfiltered; carries "marker".
                artifact("java.class:com.example.CoverageHeavy", "java.class", "m", "AlphaService",
                        "com.example.AlphaService", "coverage coverage coverage marker report", "src/main/A.java"),
                artifact("java.class:com.example.CoverageMid", "java.class", "m", "BetaService",
                        "com.example.BetaService", "coverage report detail", "src/main/B.java"),
                artifact("java.class:com.example.CoverageLow", "java.class", "m", "GammaService",
                        "com.example.GammaService", "coverage", "src/main/C.java")),
                "generation-091a");
        return search;
    }

    @Test
    void filteringOutBm25TopHitPreservesOrderAndRescalesSurvivor() {
        LuceneArtifactSearch search = indexed();
        List<RankedResult> unfiltered = search.searchCandidates("coverage", null, null, CONTROLS);
        assertThat(unfiltered).allSatisfy(r -> assertThat(r.matchPhase()).isEqualTo(MatchPhase.BM25));
        // Sanity: the heaviest "coverage" mention is the unfiltered top hit at normalized 1.0.
        assertThat(unfiltered.get(0).artifactId()).isEqualTo("java.class:com.example.CoverageHeavy");
        assertThat(unfiltered.get(0).score()).isCloseTo(1.0, within(1e-9));

        // Exclude the top hit via the "marker" token only it carries.
        List<RankedResult> filtered = search.searchCandidates("coverage", null, null,
                CONTROLS.withQueryFilters(new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of("marker"),
                        TestScope.ANY, Set.of())));
        List<String> filteredIds = filtered.stream().map(RankedResult::artifactId).toList();

        // SET == unfiltered minus the excluded id.
        assertThat(filteredIds).containsExactlyInAnyOrder(
                "java.class:com.example.CoverageMid", "java.class:com.example.CoverageLow");
        // ORDER invariant: survivors keep their unfiltered relative order.
        List<String> expectedOrder = unfiltered.stream().map(RankedResult::artifactId)
                .filter(filteredIds::contains).toList();
        assertThat(filteredIds).containsExactlyElementsOf(expectedOrder);
        // RESCALE: the new top survivor renormalizes to 1.0 (documents C1 — NOT byte-identical to its
        // unfiltered normalized score, which was < 1.0).
        double unfilteredMidScore = unfiltered.stream()
                .filter(r -> r.artifactId().equals("java.class:com.example.CoverageMid"))
                .findFirst().orElseThrow().score();
        assertThat(unfilteredMidScore).isLessThan(1.0);
        assertThat(filtered.get(0).score()).isCloseTo(1.0, within(1e-9));
    }
}
