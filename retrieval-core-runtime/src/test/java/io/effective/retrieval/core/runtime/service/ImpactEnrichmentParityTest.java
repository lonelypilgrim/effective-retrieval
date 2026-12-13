package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 197 (T005, plan Q6) — OWNS FR-003: per-hop oracle equality over the LIVE traversal.
 *
 * <p><b>Envelope sufficiency is BY CONSTRUCTION</b> (plan Q3): {@code enrichImpactHop} is a PURE
 * per-hop function and every later stage — the {@code hopDistance+artifactId} sort, pagination,
 * {@code pageInfo}'s byte/token estimates, and the uncertainty block — consumes only the enriched
 * hop VALUES; hop-for-hop equality therefore implies envelope equality. That argument does not
 * stand untested: the committed fixture goldens ({@code TraversalTailGoldenEnvelopeTest}) and the
 * orchestrator drift gates close the envelope loop empirically.
 *
 * <p>The compare walks EVERY served page via the cursor, so per-hop parity covers ALL hops (the
 * enrichment runs pre-pagination over the full traversal), not just page 1. GREEN against the
 * UNCHANGED pre-197 production path first (transcription validation, plan R1); the parity origin's
 * hops are all both-source-identical, so these stay green forever. The divergence-origin shapes
 * live in {@code InversionSemanticsPinTest}.
 */
class ImpactEnrichmentParityTest {

    @TempDir
    Path projectRoot;

    private TraversalTailFixture.Wiring wiring;

    @BeforeEach
    void setUp() {
        wiring = TraversalTailFixture.build(projectRoot);
    }

    private static RetrievalControls controls(int maxResults, int maxDepth) {
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), maxResults, defaults.maxResponseSize(),
                defaults.maxHops(), maxDepth, defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(), Set.of(), Set.of());
    }

    /** The oracle's expected enriched list: raw traversal hops, oracle-enriched, production-sorted. */
    private List<ImpactHop> oracleEnrichedSorted(String originId, int maxDepth) {
        ImpactEnrichmentOracle oracle = new ImpactEnrichmentOracle(wiring.lucene()::getById);
        return new GraphTraversalService().findImpacted(wiring.snapshot(), originId, maxDepth).hops().stream()
                .map(oracle::enrich)
                .sorted(Comparator.comparingInt(ImpactHop::hopDistance).thenComparing(ImpactHop::artifactId))
                .toList();
    }

    /** Walks the LIVE impact response across ALL cursor pages, concatenating served hops. */
    private List<ImpactHop> liveAllPagesHops(String originId, RetrievalControls controls) {
        List<ImpactHop> all = new ArrayList<>();
        String cursor = null;
        int guard = 0;
        do {
            ImpactResult page = wiring.service().impact(new ImpactQuery(originId, controls, cursor));
            all.addAll(page.impacted());
            cursor = page.continuation() == null ? null : page.continuation().cursor();
            guard++;
        } while (cursor != null && guard < 20);
        assertThat(guard).as("cursor walk must terminate").isLessThan(20);
        return all;
    }

    @Test
    void everyServedHopAcrossAllPagesMatchesTheOracleEnrichment() {
        List<ImpactHop> oracle = oracleEnrichedSorted(TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, 3);
        List<ImpactHop> live = liveAllPagesHops(TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, controls(2, 3));
        assertThat(oracle).as("the parity origin must traverse multiple hops over multiple pages")
                .hasSize(3);
        assertThat(Canonical197.hops("hops", live)).isEqualTo(Canonical197.hops("hops", oracle));
    }

    @Test
    void singlePageServedHopsMatchOracleAndAreSortedAfterEnrichment() {
        List<ImpactHop> oracle = oracleEnrichedSorted(TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, 3);
        ImpactResult live = wiring.service().impact(new ImpactQuery(
                TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, controls(20, 3), null));
        assertThat(Canonical197.hops("hops", live.impacted()))
                .isEqualTo(Canonical197.hops("hops", oracle));
        // Sort runs AFTER enrichment over the FULL set (production :741-744 order).
        assertThat(live.impacted()).isSortedAccordingTo(
                Comparator.comparingInt(ImpactHop::hopDistance).thenComparing(ImpactHop::artifactId));
    }

    @Test
    void nullSourceLocationHopServesIdenticalBytesFromBothSources() {
        ImpactResult live = wiring.service().impact(new ImpactQuery(
                TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, controls(20, 3), null));
        ImpactHop nullLocHop = live.impacted().stream()
                .filter(hop -> TraversalTailFixture.IMPACT_CALLER_NULL_LOC_ID.equals(hop.artifactId()))
                .findFirst().orElseThrow();
        assertThat(nullLocHop.sourceLocation()).isNull();
        ImpactHop oracleHop = oracleEnrichedSorted(TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, 3).stream()
                .filter(hop -> TraversalTailFixture.IMPACT_CALLER_NULL_LOC_ID.equals(hop.artifactId()))
                .findFirst().orElseThrow();
        assertThat(Canonical197.hops("hop", List.of(nullLocHop)))
                .isEqualTo(Canonical197.hops("hop", List.of(oracleHop)));
    }

    @Test
    void honestEmptyImpactServesZeroHopsIdentically() {
        List<ImpactHop> oracle = oracleEnrichedSorted(TraversalTailFixture.ISOLATED_ID, 3);
        ImpactResult live = wiring.service().impact(new ImpactQuery(
                TraversalTailFixture.ISOLATED_ID, controls(20, 3), null));
        assertThat(oracle).isEmpty();
        assertThat(live.impacted()).isEmpty();
        assertThat(live.pageInfo().total()).isZero();
    }

    @Test
    void enrichmentAndUncertaintyComposeOverTheFullPrePaginationSet() {
        List<ImpactHop> oracle = oracleEnrichedSorted(TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, 3);
        ImpactResult pageOne = wiring.service().impact(new ImpactQuery(
                TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, controls(2, 3), null));
        // pageInfo.total reflects the FULL enriched set, not the page.
        assertThat(pageOne.pageInfo().total()).isEqualTo(oracle.size());
        assertThat(pageOne.impacted()).hasSize(2);
        // The uncertainty block composes over the FULL enriched set, so page 2 carries the same block.
        ImpactResult pageTwo = wiring.service().impact(new ImpactQuery(
                TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, controls(2, 3),
                pageOne.continuation().cursor()));
        StringBuilder one = new StringBuilder();
        StringBuilder two = new StringBuilder();
        // Render only the uncertainty fragment via the full canonical render then compare suffixes.
        String fullOne = Canonical197.impact(pageOne);
        String fullTwo = Canonical197.impact(pageTwo);
        one.append(fullOne.substring(fullOne.indexOf("uncertainty.")));
        two.append(fullTwo.substring(fullTwo.indexOf("uncertainty.")));
        assertThat(two.toString()).isEqualTo(one.toString());
    }

    @Test
    void repeatedIdenticalRunsServeByteIdenticalEnvelopes() {
        ImpactQuery query = new ImpactQuery(TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID,
                controls(20, 3), null);
        String first = Canonical197.impact(wiring.service().impact(query));
        String second = Canonical197.impact(wiring.service().impact(query));
        assertThat(second).isEqualTo(first);
    }
}
