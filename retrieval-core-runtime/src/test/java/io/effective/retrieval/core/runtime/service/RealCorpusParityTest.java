package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Feature 197 (T006/T013, plan Q3(i)/D5) — assume-gated REAL-corpus oracle-vs-live parity over the
 * harvested 196-baseline args ({@link ParityArgs197}): OpenMRS explain_flow 069/070 full-envelope,
 * impact 061/062/063/064/075 per-hop + all-pages; shopizer impact 022/035 and the
 * trace_boundary_flow 011 rider shape (inner {@code explainFlow} with the FlowRunner's exact
 * controls).
 *
 * <p>Oracle and live run IN THE SAME JVM against the same pinned snapshot (one
 * {@link CachingGraphSnapshotStore} per corpus) and the same on-disk index; NO real-corpus bytes
 * are committed (D5 — the 196 drift-baseline payload dirs are the durable pre-change capture).
 * Skips with a note when a workspace is absent; the orchestrator drift gates carry the
 * real-corpus proof unconditionally.
 */
class RealCorpusParityTest {

    private record Corpus(RetrievalService service, LuceneArtifactSearch lucene,
                          GraphSnapshotStore graphStore, Path projectRoot) {
    }

    private static Corpus open(Path projectRoot) {
        Path workspace = projectRoot.resolve(".effective-retrieval");
        assumeTrue(Files.isDirectory(workspace),
                "SKIP (recorded note): real workspace absent at " + workspace
                        + " — the drift gates carry the real-corpus proof");
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.load(workspace);
        GraphSnapshotStore graphStore = new CachingGraphSnapshotStore();
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, new IndexingManifestStore(), projectRoot);
        return new Corpus(service, lucene, graphStore, projectRoot);
    }

    private static RetrievalControls flowControls(int maxDepth) {
        // ExplainRelatedTool forward-flow mapping: defaults() with ONLY maxDepth overridden.
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), defaults.maxResults(),
                defaults.maxResponseSize(), defaults.maxHops(), maxDepth, defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(), Set.of(), Set.of());
    }

    private static RetrievalControls impactControls(int maxResults, int maxDepth) {
        // ImpactTool mapping: defaults() with maxResults + maxDepth overridden.
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), maxResults, defaults.maxResponseSize(),
                defaults.maxHops(), maxDepth, defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(), Set.of(), Set.of());
    }

    private void assertFlowParity(Corpus corpus, ParityArgs197.FlowArgs args) {
        FlowExplanationQuery query = new FlowExplanationQuery(args.from(), flowControls(args.maxDepth()),
                Set.of(), null);
        FlowExplanationResult live = corpus.service().explainFlow(query);
        FlowExplanationResult oracle = FlowOracleRunner.explainFlowViaOracle(corpus.service(),
                corpus.lucene(), corpus.graphStore(), corpus.projectRoot(), query);
        assertThat(Canonical197.flow(live))
                .as("row %s oracle-vs-live flow envelope (%s)", args.label(), args.from())
                .isEqualTo(Canonical197.flow(oracle));
        // Page-2 occurrence parity when the row truncates (069 does on OpenMRS).
        if (live.continuation() != null && live.continuation().cursor() != null) {
            FlowExplanationQuery pageTwo = new FlowExplanationQuery(args.from(),
                    flowControls(args.maxDepth()), Set.of(), live.continuation().cursor());
            assertThat(Canonical197.flow(corpus.service().explainFlow(pageTwo)))
                    .as("row %s page-2 parity", args.label())
                    .isEqualTo(Canonical197.flow(FlowOracleRunner.explainFlowViaOracle(corpus.service(),
                            corpus.lucene(), corpus.graphStore(), corpus.projectRoot(), pageTwo)));
        }
    }

    private void assertImpactParity(Corpus corpus, ParityArgs197.ImpactArgs args) {
        // The oracle expectation needs the RESOLVED origin (the prelude may legacy-resolve a table id);
        // serve one live page first to learn it (originArtifactId echoes the resolved id).
        ImpactResult first = corpus.service().impact(new ImpactQuery(args.artifactId(),
                impactControls(args.maxResults(), args.maxDepth()), null));
        String resolvedOrigin = first.originArtifactId();
        GraphSnapshotStore store = corpus.graphStore();
        var snapshot = store.load(io.effective.retrieval.core.runtime.index.IndexingCoordinator
                .graphSnapshotPath(corpus.projectRoot()));
        ImpactEnrichmentOracle oracle = new ImpactEnrichmentOracle(corpus.lucene()::getById);
        List<ImpactHop> expected = new GraphTraversalService()
                .findImpacted(snapshot, resolvedOrigin, args.maxDepth()).hops().stream()
                .map(oracle::enrich)
                .sorted(Comparator.comparingInt(ImpactHop::hopDistance).thenComparing(ImpactHop::artifactId))
                .toList();
        List<ImpactHop> live = new ArrayList<>(first.impacted());
        String cursor = first.continuation() == null ? null : first.continuation().cursor();
        int guard = 0;
        while (cursor != null && guard++ < 200) {
            ImpactResult page = corpus.service().impact(new ImpactQuery(args.artifactId(),
                    impactControls(args.maxResults(), args.maxDepth()), cursor));
            live.addAll(page.impacted());
            cursor = page.continuation() == null ? null : page.continuation().cursor();
        }
        assertThat(Canonical197.hops("hops", live))
                .as("row %s per-hop oracle parity over ALL served pages (%s)", args.label(),
                        args.artifactId())
                .isEqualTo(Canonical197.hops("hops", expected));
    }

    @Test
    void openmrsFlowRowsMatchOracle() {
        Corpus corpus = open(ParityArgs197.OPENMRS_ROOT);
        for (ParityArgs197.FlowArgs args : ParityArgs197.OPENMRS_FLOW) {
            assertFlowParity(corpus, args);
        }
    }

    @Test
    void openmrsImpactRowsMatchOracle() {
        Corpus corpus = open(ParityArgs197.OPENMRS_ROOT);
        for (ParityArgs197.ImpactArgs args : ParityArgs197.OPENMRS_IMPACT) {
            assertImpactParity(corpus, args);
        }
    }

    @Test
    void shopizerImpactRowsMatchOracle() {
        Corpus corpus = open(ParityArgs197.SHOPIZER_ROOT);
        for (ParityArgs197.ImpactArgs args : ParityArgs197.SHOPIZER_IMPACT) {
            assertImpactParity(corpus, args);
        }
    }

    /**
     * shopizer row 011 (trace_boundary_flow rider). Shopizer has NO direct explain_flow row — that
     * absence is RECORDED here (FR-009(i)); the constructed fixture corpus carries the flow gate
     * for shopizer-class graphs. The rider's inverted surface is its inner {@code explainFlow}
     * walk — asserted oracle-vs-live with the FlowRunner's exact controls. Since feature 524 the rider serves that
     * walk complete ({@code explainComplete}); this check covers the shared traversal and first page.
     */
    @Test
    void shopizerTraceBoundaryFlowRiderInnerFlowMatchesOracle() {
        Corpus corpus = open(ParityArgs197.SHOPIZER_ROOT);
        ParityArgs197.TraceArgs args = ParityArgs197.SHOPIZER_TRACE_011;
        RetrievalControls defaults = RetrievalControls.defaults();
        RetrievalControls effective = new RetrievalControls(defaults.minScore(), defaults.maxResults(),
                defaults.maxResponseSize(), defaults.maxHops(), args.maxDepth(),
                defaults.bm25MaxCandidates(), defaults.includeLowConfidence(), Set.of(), Set.of());
        EntrypointTraceResult trace = corpus.service().traceFromEntrypoint(args.entrypoint(), null,
                effective, null);
        assertThat(trace.candidates()).as("row 011 must resolve entrypoint candidates").isNotEmpty();
        var handled = trace.candidates().stream().filter(c -> c.handler() != null).findFirst();
        assertThat(handled).as("row 011 must resolve a handler").isPresent();
        String handlerId = handled.orElseThrow().handler().artifactId();
        // The FlowRunner's exact inner controls (allowedLinkTypes={calls}).
        RetrievalControls flowControls = new RetrievalControls(effective.minScore(),
                effective.maxResults(), effective.maxResponseSize(), effective.maxHops(),
                effective.maxDepth(), effective.bm25MaxCandidates(), effective.includeLowConfidence(),
                Set.of("calls"), Set.of());
        FlowExplanationQuery query = new FlowExplanationQuery(handlerId, flowControls, null);
        assertThat(Canonical197.flow(corpus.service().explainFlow(query)))
                .as("row 011 rider inner-flow oracle parity (handler %s)", handlerId)
                .isEqualTo(Canonical197.flow(FlowOracleRunner.explainFlowViaOracle(corpus.service(),
                        corpus.lucene(), corpus.graphStore(), corpus.projectRoot(), query)));
    }
}
