package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 197 (T012) — the edge/regression completion sweep: every assertion here maps to a
 * distinct spec floor row (TQ-001) NOT already owned by the parity, truth-table, pin, golden, or
 * invariant suites — exact accessMode aggregation values, exact truncation counts, the
 * architecturalRole FIELD-VALUE source parity (FR-005/I3), null-vs-empty sourceLocation outcomes,
 * exact cycle details, the maxResults no-truncation boundary, flow determinism, and the rider
 * envelope's run-to-run stability (NO code change at the rider site).
 */
class TraversalTailEdgeSweepTest {

    @TempDir
    Path projectRoot;

    private TraversalTailFixture.Wiring wiring;

    @BeforeEach
    void setUp() {
        wiring = TraversalTailFixture.build(projectRoot);
    }

    private static RetrievalControls controls(int maxResults) {
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), maxResults, defaults.maxResponseSize(),
                defaults.maxHops(), defaults.maxDepth(), defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(), Set.of(), Set.of());
    }

    @Test
    void dataStoresAccessModeAggregationServesBothReadAndNullExactly() {
        FlowExplanationResult result = wiring.service().explainFlow(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID));
        Map<String, String> byId = result.dataStoresReached().stream()
                .collect(java.util.stream.Collectors.toMap(FlowDataStore::artifactId,
                        d -> String.valueOf(d.accessMode())));
        // reads+writes ⇒ "both"; reads-only ⇒ "read"; non-access calls link ⇒ null.
        assertThat(byId).containsExactlyInAnyOrderEntriesOf(Map.of(
                TraversalTailFixture.TABLE_ORDERS_ID, "both",
                TraversalTailFixture.TABLE_AUDIT_ID, "read",
                TraversalTailFixture.TABLE_META_ID, "null"));
    }

    @Test
    void dataStoresTruncationCarriesExactReachedAndReturnedCounts() {
        FlowExplanationResult result = wiring.service().explainFlow(new FlowExplanationQuery(
                TraversalTailFixture.ENTRY_ID, controls(1), null));
        Diagnostic truncated = result.diagnostics().stream()
                .filter(d -> FlowDiagnosticCodes.DATA_STORES_TRUNCATED.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(truncated.details()).isEqualTo(Map.of("reached", 3, "returned", 1));
        // The cap keeps the natural-order FIRST table id.
        assertThat(result.dataStoresReached()).hasSize(1);
        assertThat(result.dataStoresReached().getFirst().artifactId())
                .isEqualTo(TraversalTailFixture.TABLE_AUDIT_ID);
    }

    @Test
    void maxResultsAtTheExactDataStoreCountDoesNotTruncate() {
        FlowExplanationResult result = wiring.service().explainFlow(new FlowExplanationQuery(
                TraversalTailFixture.ENTRY_ID, controls(20), null));
        assertThat(result.dataStoresReached()).hasSize(3);
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.DATA_STORES_TRUNCATED);
    }

    /**
     * FR-005/I3 — architecturalRole FIELD-VALUE parity: for a served both-source id the value the
     * snapshot-first path serves must equal the Lucene record's {@code fields} value byte-for-byte
     * (not merely the blank→role.unknown handling).
     */
    @Test
    void architecturalRoleFieldValueIsIdenticalBetweenSnapshotAndLuceneSources() {
        FlowExplanationResult result = wiring.service().explainFlow(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID));
        FlowStep alphaStep = result.steps().stream()
                .filter(s -> TraversalTailFixture.ALPHA_ID.equals(s.artifactId()))
                .findFirst().orElseThrow();
        Artifact luceneAlpha = wiring.lucene().uncountedGetById(TraversalTailFixture.ALPHA_ID).orElseThrow();
        assertThat(alphaStep.architecturalRole())
                .isEqualTo(String.valueOf(luceneAlpha.fields().get("architecturalRole")))
                .isEqualTo("role.service");
        // Blank role ("" in the source fields map) maps to role.unknown from BOTH sources. The
        // Lucene round-trip reconstructs a blank field as ABSENT (null) while the snapshot keeps
        // "" — a documented source divergence that role() collapses to the SAME served byte
        // ("role.unknown"), so it is invisible on every served surface.
        FlowStep betaStep = result.steps().stream()
                .filter(s -> TraversalTailFixture.BETA_ID.equals(s.artifactId()))
                .findFirst().orElseThrow();
        assertThat(betaStep.architecturalRole()).isEqualTo("role.unknown");
        Object luceneBetaRole = wiring.lucene().uncountedGetById(TraversalTailFixture.BETA_ID)
                .orElseThrow().fields().get("architecturalRole");
        assertThat(luceneBetaRole == null || String.valueOf(luceneBetaRole).isBlank())
                .as("Lucene reconstructs the blank role as absent-or-blank; both map to role.unknown")
                .isTrue();
        Object snapshotBetaRole = wiring.snapshot().artifact(TraversalTailFixture.BETA_ID)
                .orElseThrow().fields().get("architecturalRole");
        assertThat(String.valueOf(snapshotBetaRole)).isBlank();
    }

    @Test
    void nullAndEmptySourceLocationsBothServeNullOnFlowSteps() {
        FlowExplanationResult result = wiring.service().explainFlow(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID));
        FlowStep gamma = result.steps().stream()
                .filter(s -> TraversalTailFixture.GAMMA_ID.equals(s.artifactId()))
                .findFirst().orElseThrow();
        FlowStep delta = result.steps().stream()
                .filter(s -> TraversalTailFixture.DELTA_ID.equals(s.artifactId()))
                .findFirst().orElseThrow();
        assertThat(gamma.sourceLocation()).as("null sourceLocation serves null").isNull();
        assertThat(delta.sourceLocation()).as("empty sourceLocation normalizes to null").isNull();
    }

    @Test
    void cycleDiagnosticCarriesExactCycleCountDetails() {
        FlowExplanationResult result = wiring.service().explainFlow(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID));
        Diagnostic cycle = result.diagnostics().stream()
                .filter(d -> FlowDiagnosticCodes.CYCLE_DETECTED.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(cycle.details()).isEqualTo(Map.of("cycleCount", 1));
        assertThat(cycle.affectedArtifactIds()).containsExactly(TraversalTailFixture.ENTRY_ID);
    }

    @Test
    void repeatedIdenticalFlowRunsServeByteIdenticalEnvelopes() {
        FlowExplanationQuery query = new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID,
                controls(3), null);
        String first = Canonical197.flow(wiring.service().explainFlow(query));
        String second = Canonical197.flow(wiring.service().explainFlow(query));
        assertThat(second).isEqualTo(first);
    }

    /** Rider stability: NO code change at the rider site — byte-identical across repeated runs. */
    @Test
    void traceBoundaryFlowRiderEnvelopeIsByteStableAcrossRuns() {
        String first = Canonical197.trace(wiring.service().traceFromEntrypoint(
                "/fixture/orders", null, RetrievalControls.defaults(), null));
        String second = Canonical197.trace(wiring.service().traceFromEntrypoint(
                "/fixture/orders", null, RetrievalControls.defaults(), null));
        assertThat(second).isEqualTo(first);
        assertThat(first).contains("candidates[0].artifactId=" + TraversalTailFixture.ENDPOINT_ID);
    }
}
