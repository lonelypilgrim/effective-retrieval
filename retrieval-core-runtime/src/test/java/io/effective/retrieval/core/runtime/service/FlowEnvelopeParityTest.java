package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 197 (T005, plan Q6) — OWNS FR-001/FR-002/FR-004(parity-set)/FR-005/FR-009 on the flow
 * side: full-envelope canonical-byte equality between the FROZEN getById-first oracle
 * ({@link FlowExplanationEngineOracle} via {@link FlowOracleRunner}) and the LIVE production path
 * over the constructed fixture's PARITY SET — every shape whose served ids are present in both
 * sources with identical records (or absent from both). Page-1 AND cursor page-2; diagnostics
 * include ORDER (the canonical serializer renders them positionally).
 *
 * <p>These assertions were GREEN against the UNCHANGED pre-197 production engine (transcription
 * validation, plan R1) and MUST stay green forever: the parity set is exactly where the inversion
 * must be byte-invisible. The three documented-divergence shapes (legacy/row-3/stale-skew) are
 * deliberately NOT here — they are pinned red-first in {@code InversionSemanticsPinTest}.
 */
class FlowEnvelopeParityTest {

    @TempDir
    Path projectRoot;

    private TraversalTailFixture.Wiring wiring;

    @BeforeEach
    void setUp() {
        wiring = TraversalTailFixture.build(projectRoot);
    }

    private FlowExplanationResult assertFlowParity(FlowExplanationQuery query) {
        FlowExplanationResult live = wiring.service().explainFlow(query);
        FlowExplanationResult oracle = FlowOracleRunner.explainFlowViaOracle(wiring.service(),
                wiring.lucene(), wiring.graphStore(), wiring.projectRoot(), query);
        assertThat(Canonical197.flow(live))
                .as("oracle-vs-live full flow envelope for entry %s", query.entryArtifactId())
                .isEqualTo(Canonical197.flow(oracle));
        return live;
    }

    private static RetrievalControls controls(int maxResults, int maxResponseSize, int maxDepth) {
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), maxResults, maxResponseSize,
                defaults.maxHops(), maxDepth, defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(), Set.of(), Set.of());
    }

    @Test
    void parityEntryFullEnvelopeMatchesOracleIncludingCycleAndDataStores() {
        FlowExplanationResult live = assertFlowParity(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID));
        // Non-vacuous: the parity shape genuinely exercises steps, a cycle, and all 3 access modes.
        assertThat(live.steps()).isNotEmpty();
        assertThat(live.diagnostics()).extracting(Diagnostic::code)
                .contains(FlowDiagnosticCodes.CYCLE_DETECTED);
        assertThat(live.dataStoresReached()).hasSize(3);
    }

    @Test
    void truncatedPageOneAndCursorPageTwoBothMatchOracle() {
        FlowExplanationQuery pageOne = new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID,
                controls(3, 32768, 8), null);
        FlowExplanationResult livePageOne = assertFlowParity(pageOne);
        assertThat(livePageOne.continuation()).as("page 1 must truncate").isNotNull();
        assertThat(livePageOne.diagnostics()).extracting(Diagnostic::code)
                .contains(FlowDiagnosticCodes.RESPONSE_TRUNCATED);

        FlowExplanationQuery pageTwo = new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID,
                controls(3, 32768, 8), livePageOne.continuation().cursor());
        FlowExplanationResult livePageTwo = assertFlowParity(pageTwo);
        assertThat(livePageTwo.steps()).as("page 2 must serve steps").isNotEmpty();
    }

    @Test
    void maxResultsOneTruncatesDataStoresIdentically() {
        FlowExplanationResult live = assertFlowParity(new FlowExplanationQuery(
                TraversalTailFixture.ENTRY_ID, controls(1, 32768, 8), null));
        assertThat(live.diagnostics()).extracting(Diagnostic::code)
                .contains(FlowDiagnosticCodes.DATA_STORES_TRUNCATED);
        assertThat(live.dataStoresReached()).hasSize(1);
    }

    @Test
    void singleOversizedStepRemovalMatchesOracle() {
        FlowExplanationResult live = assertFlowParity(new FlowExplanationQuery(
                TraversalTailFixture.OVERSIZED_ENTRY_ID, controls(20, 400, 8), null));
        assertThat(live.steps()).isEmpty();
        assertThat(live.diagnostics()).extracting(Diagnostic::code)
                .contains(FlowDiagnosticCodes.RESPONSE_ITEM_EXCEEDS_BOUND);
    }

    @Test
    void emptyAcceptedSetMatchesOracle() {
        FlowExplanationResult live = assertFlowParity(
                new FlowExplanationQuery(TraversalTailFixture.ISOLATED_ID));
        assertThat(live.steps()).isEmpty();
        assertThat(live.diagnostics()).extracting(Diagnostic::code)
                .contains(FlowDiagnosticCodes.NO_DOWNSTREAM_FLOW);
    }

    @Test
    void invalidCursorMatchesOracle() {
        FlowExplanationResult live = assertFlowParity(new FlowExplanationQuery(
                TraversalTailFixture.ENTRY_ID, controls(3, 32768, 8), "not-a-cursor"));
        assertThat(live.diagnostics()).extracting(Diagnostic::code)
                .contains(FlowDiagnosticCodes.INVALID_CURSOR);
    }

    @Test
    void blankEntryEarlyReturnMatchesOracle() {
        assertFlowParity(new FlowExplanationQuery("   "));
    }

    /**
     * trace_boundary_flow RIDER parity (plan Q6 — {@code TraceBoundaryFlowRiderParityTest} hosted
     * here): the rider routes through the UNCHANGED {@code explainFlow} preflight and shared traversal; since
     * feature 524 it serves the complete walk ({@code explainComplete}) rather than the first flow page, so this
     * oracle-vs-live check covers the shared traversal and the first page, while the steps past the first page are
     * pinned by {@code EntrypointCompleteWalkTest}. The parity proof is (a) the inner flow's oracle-vs-live
     * equality with the FlowRunner's exact controls, and (b) the rider envelope's committed golden
     * (TraversalTailGoldenEnvelopeTest). No code change exists at the rider site.
     */
    @Test
    void riderInnerFlowMatchesOracleWithFlowRunnerControls() {
        RetrievalControls effective = RetrievalControls.defaults();
        EntrypointTraceResult trace = wiring.service().traceFromEntrypoint("/fixture/orders", null,
                effective, null);
        assertThat(trace.candidates()).as("fixture endpoint must resolve").isNotEmpty();
        assertThat(trace.candidates().getFirst().handler()).as("fixture handler must resolve").isNotNull();
        String handlerId = trace.candidates().getFirst().handler().artifactId();
        assertThat(handlerId).isEqualTo(TraversalTailFixture.HANDLER_ID);
        assertThat(trace.downstreamCalls()).as("rider must walk the inner flow").isNotEmpty();

        // The exact controls EntrypointTraceReadModel's FlowRunner builds (RetrievalService:862-868).
        RetrievalControls flowControls = new RetrievalControls(effective.minScore(),
                effective.maxResults(), effective.maxResponseSize(), effective.maxHops(),
                effective.maxDepth(), effective.bm25MaxCandidates(), effective.includeLowConfidence(),
                Set.of("calls"), Set.of());
        assertFlowParity(new FlowExplanationQuery(handlerId, flowControls, null));
    }
}
