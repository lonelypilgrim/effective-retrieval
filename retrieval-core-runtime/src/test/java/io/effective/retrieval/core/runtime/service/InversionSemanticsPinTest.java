package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 197 (T009, plan Q6) — the DOCUMENTED-DIVERGENCE set, pinned RED-FIRST against the new
 * snapshot-first rule, with the frozen oracle asserted to STILL produce the OLD behavior so both
 * semantics stay executable documentation; PLUS the zero-getById structural laziness pin (plan R2 —
 * the {@code Optional.orElse} eagerness tripwire) and the impact no-legacy-upgrade pin.
 *
 * <p>These are the ONLY three shapes permitted to diverge from the oracle (plan Q3 discipline):
 * row-3 (snapshot-present/Lucene-absent — WARN dropped, snapshot attributes served), the PRIMARY
 * legacy db.table resolve skew (the snapshot-registered legacy id's OWN record now served instead
 * of the legacy-resolved canonical record), and the stale-generation skew (snapshot record wins).
 * Any OTHER divergence — in particular on a real-args run — is a STOP per FR-004(c).
 */
class InversionSemanticsPinTest {

    @TempDir
    Path projectRoot;

    private TraversalTailFixture.Wiring wiring;

    @BeforeEach
    void setUp() {
        wiring = TraversalTailFixture.build(projectRoot);
    }

    private FlowExplanationResult liveFlow(String entryId) {
        return wiring.service().explainFlow(new FlowExplanationQuery(entryId));
    }

    private FlowExplanationResult oracleFlow(String entryId) {
        return FlowOracleRunner.explainFlowViaOracle(wiring.service(), wiring.lucene(),
                wiring.graphStore(), wiring.projectRoot(), new FlowExplanationQuery(entryId));
    }

    // ------------------------------------------------------------------ (1) row-3 new rule

    @Test
    void row3SnapshotPresentLuceneAbsentStepServesSnapshotAttributesWithoutWarn() {
        FlowExplanationResult live = liveFlow(TraversalTailFixture.DERIVED_ENTRY_ID);
        FlowStep step = live.steps().stream()
                .filter(s -> TraversalTailFixture.DERIVED_ID.equals(s.artifactId()))
                .findFirst().orElseThrow();
        // Snapshot attributes served (identical to the old snapshot-fallback values).
        assertThat(step.artifactKind()).isEqualTo("graph.derived");
        assertThat(step.displayName()).isEqualTo("Synth");
        assertThat(step.qualifiedName()).isEqualTo("fixture.Synth");
        assertThat(step.architecturalRole()).isEqualTo("role.derived");
        assertThat(step.sourceLocation()).isEqualTo("snapshot/Synth.txt:L1-L1");
        // NEW RULE: no WARN — the snapshot is the PRIMARY source; "Lucene missed" is not an anomaly.
        assertThat(live.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL);
    }

    @Test
    void row3OracleStillProducesTheOldWarnRule() {
        FlowExplanationResult oracle = oracleFlow(TraversalTailFixture.DERIVED_ENTRY_ID);
        assertThat(oracle.diagnostics()).extracting(Diagnostic::code)
                .as("the frozen oracle keeps the OLD rule (WARN on Lucene-side miss) as executable history")
                .contains(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL);
        // Attribute bytes were ALREADY the snapshot's (old snapshot-fallback) — only the WARN diverges.
        FlowStep oracleStep = oracle.steps().stream()
                .filter(s -> TraversalTailFixture.DERIVED_ID.equals(s.artifactId()))
                .findFirst().orElseThrow();
        assertThat(oracleStep.displayName()).isEqualTo("Synth");
    }

    // ------------------------------------------------------------------ (2) PRIMARY legacy skew

    @Test
    void legacySnapshotRegisteredIdServesItsOwnRecordAtStepAndDataStoresTerminal() {
        FlowExplanationResult live = liveFlow(TraversalTailFixture.LEGACY_ENTRY_ID);
        FlowStep step = live.steps().stream()
                .filter(s -> TraversalTailFixture.LEGACY_TABLE_ID.equals(s.artifactId()))
                .findFirst().orElseThrow();
        // NEW: the snapshot-registered legacy id's OWN record — NOT the legacy-resolved canonical.
        assertThat(step.displayName()).isEqualTo("patient_snapshot");
        assertThat(step.qualifiedName()).isEqualTo("patient_snapshot");
        assertThat(step.sourceLocation()).isEqualTo("snapshot/patient.sql:L1-L2");
        assertThat(live.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL);
        FlowDataStore terminal = live.dataStoresReached().stream()
                .filter(d -> TraversalTailFixture.LEGACY_TABLE_ID.equals(d.artifactId()))
                .findFirst().orElseThrow();
        assertThat(terminal.name()).isEqualTo("patient_snapshot");
        assertThat(terminal.accessMode()).isEqualTo("read");
    }

    @Test
    void legacyOracleStillServesTheLegacyResolvedCanonicalRecord() {
        FlowExplanationResult oracle = oracleFlow(TraversalTailFixture.LEGACY_ENTRY_ID);
        FlowStep step = oracle.steps().stream()
                .filter(s -> TraversalTailFixture.LEGACY_TABLE_ID.equals(s.artifactId()))
                .findFirst().orElseThrow();
        assertThat(step.displayName()).isEqualTo("PATIENT_CANONICAL");
        assertThat(step.sourceLocation()).isEqualTo("db/patient.sql:L1-L6");
        FlowDataStore terminal = oracle.dataStoresReached().stream()
                .filter(d -> TraversalTailFixture.LEGACY_TABLE_ID.equals(d.artifactId()))
                .findFirst().orElseThrow();
        assertThat(terminal.name()).isEqualTo("PATIENT_CANONICAL");
    }

    /**
     * The absent-from-snapshot legacy variant STILL falls back through {@code getArtifact} (legacy
     * resolve fires — bytes as today, no WARN). Only constructible with the stub snapshot: the real
     * builder drops the dangling link.
     */
    @Test
    void legacyIdAbsentFromSnapshotStillFallsBackThroughLegacyResolve() {
        Artifact entry = TraversalTailFixture.artifact("java.class:fixture.StubEntry", "java.class",
                "StubEntry", "fixture.StubEntry", "role.entry", "src/fixture/StubEntry.java:L1-L3");
        GraphSnapshot stub = TraversalTailFixture.stubSnapshot(TraversalTailFixture.GENERATION,
                List.of(entry),
                List.of(TraversalTailFixture.link(entry.id(), TraversalTailFixture.LEGACY_TABLE_ID, "reads")));
        FlowExplanationResult result = new FlowExplanationEngine().explain(
                new FlowExplanationQuery(entry.id()), stub, wiring.service()::getArtifact,
                GenerationFreshnessState.CURRENT, TraversalTailFixture.GENERATION, List.of());
        FlowStep step = result.steps().getFirst();
        assertThat(step.artifactId()).isEqualTo(TraversalTailFixture.LEGACY_TABLE_ID);
        assertThat(step.displayName()).isEqualTo("PATIENT_CANONICAL");
        assertThat(step.sourceLocation()).isEqualTo("db/patient.sql:L1-L6");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL);
    }

    // ------------------------------------------------------------------ (3) stale skew

    @Test
    void staleSkewSnapshotRecordWins() {
        FlowExplanationResult live = liveFlow(TraversalTailFixture.SKEW_ENTRY_ID);
        FlowStep step = live.steps().getFirst();
        assertThat(step.artifactId()).isEqualTo(TraversalTailFixture.SKEWED_ID);
        assertThat(step.displayName()).isEqualTo("Skewed_snapshot");
        assertThat(step.sourceLocation()).isEqualTo("snapshot/fixture/Skewed.java:L1-L9");
        // Oracle (OLD): the Lucene record won.
        FlowStep oracleStep = oracleFlow(TraversalTailFixture.SKEW_ENTRY_ID).steps().getFirst();
        assertThat(oracleStep.displayName()).isEqualTo("Skewed_lucene");
        assertThat(oracleStep.sourceLocation()).isEqualTo("lucene/fixture/Skewed.java:L1-L9");
    }

    // ------------------------------------------------------------------ impact divergences

    @Test
    void impactRow3AndLegacyHopsServeSnapshotRecordsWhereTheOracleServedUnknown() {
        ImpactResult live = wiring.service().impact(new ImpactQuery(
                TraversalTailFixture.IMPACT_ORIGIN_ID, controls(20, 3), null));
        ImpactHop derived = hop(live, TraversalTailFixture.DERIVED_ID);
        assertThat(derived.artifactKind()).isEqualTo("graph.derived");
        assertThat(derived.name()).isEqualTo("Synth");
        assertThat(derived.sourceLocation()).isEqualTo("snapshot/Synth.txt:L1-L1");
        ImpactHop legacy = hop(live, TraversalTailFixture.LEGACY_TABLE_ID);
        assertThat(legacy.artifactKind()).isEqualTo("db.table");
        assertThat(legacy.name()).isEqualTo("patient_snapshot");
        // Oracle (OLD plain-getById): both were "unknown".
        ImpactEnrichmentOracle oracle = new ImpactEnrichmentOracle(wiring.lucene()::getById);
        List<ImpactHop> oracleHops = new GraphTraversalService()
                .findImpacted(wiring.snapshot(), TraversalTailFixture.IMPACT_ORIGIN_ID, 3).hops().stream()
                .map(oracle::enrich).toList();
        assertThat(oracleHops.stream()
                .filter(h -> TraversalTailFixture.DERIVED_ID.equals(h.artifactId()))
                .findFirst().orElseThrow().artifactKind()).isEqualTo("unknown");
        assertThat(oracleHops.stream()
                .filter(h -> TraversalTailFixture.LEGACY_TABLE_ID.equals(h.artifactId()))
                .findFirst().orElseThrow().artifactKind()).isEqualTo("unknown");
    }

    /**
     * The inverted impact fallback must stay PLAIN {@code getById} — never {@code getArtifact}: a
     * snapshot-absent hop id that IS legacy-resolvable must STILL serve the {@code "unknown"}
     * both-miss bytes, with ZERO legacy lookups issued (no silent legacy-resolve upgrade, FR-003).
     */
    @Test
    void impactFallbackIsPlainGetByIdNeverLegacyResolve() {
        Artifact origin = TraversalTailFixture.artifact("java.class:fixture.StubOrigin", "java.class",
                "StubOrigin", "fixture.StubOrigin", "role.service", "src/fixture/StubOrigin.java:L1-L3");
        GraphSnapshot stub = TraversalTailFixture.stubSnapshot(TraversalTailFixture.GENERATION,
                List.of(origin),
                List.of(TraversalTailFixture.link(TraversalTailFixture.LEGACY_TABLE_ID, origin.id(), "reads")));
        RetrievalService stubService = new RetrievalService(null, wiring.lucene(),
                new GraphTraversalService(), TraversalTailFixture.stubStore(stub),
                wiring.manifestStore(), wiring.projectRoot());
        wiring.lucene().resetCounters();
        ImpactResult result = stubService.impact(new ImpactQuery(origin.id(), controls(20, 3), null));
        ImpactHop hop = hop(result, TraversalTailFixture.LEGACY_TABLE_ID);
        assertThat(hop.artifactKind()).isEqualTo("unknown");
        assertThat(hop.name()).isEqualTo(TraversalTailFixture.LEGACY_TABLE_ID);
        assertThat(hop.sourceLocation()).isNull();
        assertThat(wiring.lucene().findByLegacyIdCalls.get())
                .as("the impact fallback must NOT upgrade to the legacy resolve")
                .isZero();
    }

    // ------------------------------------------------------------------ (4) zero-getById laziness

    /**
     * THE eagerness tripwire (plan R2): on a fully-snapshot-present subgraph the inverted engine
     * issues ZERO artifact lookups across the flow page AND dataStoresReached — a mirror-image
     * {@code snapshot.artifact(id).orElse(lookup.apply(id)...)} would stay byte-green on every
     * parity assertion while re-paying every getById; this count makes that a suite FAILURE.
     */
    @Test
    void engineLevelFlowPageAndDataStoresIssueZeroLookupsOnSnapshotPresentFixture() {
        AtomicInteger lookups = new AtomicInteger();
        Function<String, Optional<Artifact>> countingLookup = id -> {
            lookups.incrementAndGet();
            return wiring.service().getArtifact(id);
        };
        FlowExplanationResult result = new FlowExplanationEngine().explain(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID), wiring.snapshot(),
                countingLookup, GenerationFreshnessState.CURRENT, TraversalTailFixture.GENERATION,
                List.of());
        assertThat(result.steps()).isNotEmpty();
        assertThat(result.dataStoresReached()).isNotEmpty();
        assertThat(lookups.get())
                .as("snapshot-first must consult the lookup ZERO times when every id is snapshot-present")
                .isZero();
    }

    @Test
    void serviceLevelFlowIssuesExactlyTheSingleEntryExistenceGetById() {
        wiring.lucene().resetCounters();
        FlowExplanationResult result = wiring.service().explainFlow(
                new FlowExplanationQuery(TraversalTailFixture.ENTRY_ID));
        assertThat(result.steps()).isNotEmpty();
        // The prelude's artifactExists(entry) getById is the ONLY permitted Lucene round-trip.
        assertThat(wiring.lucene().getByIdCalls.get()).isEqualTo(1);
        assertThat(wiring.lucene().findByLegacyIdCalls.get()).isZero();
    }

    @Test
    void serviceLevelImpactIssuesExactlyTheSingleOriginExistenceGetById() {
        wiring.lucene().resetCounters();
        ImpactResult result = wiring.service().impact(new ImpactQuery(
                TraversalTailFixture.PARITY_IMPACT_ORIGIN_ID, controls(20, 3), null));
        assertThat(result.impacted()).hasSize(3);
        assertThat(wiring.lucene().getByIdCalls.get()).isEqualTo(1);
        assertThat(wiring.lucene().findByLegacyIdCalls.get()).isZero();
    }

    // ------------------------------------------------------------------ helpers

    private static ImpactHop hop(ImpactResult result, String artifactId) {
        return result.impacted().stream()
                .filter(h -> artifactId.equals(h.artifactId()))
                .findFirst().orElseThrow();
    }

    private static RetrievalControls controls(int maxResults, int maxDepth) {
        RetrievalControls defaults = RetrievalControls.defaults();
        return new RetrievalControls(defaults.minScore(), maxResults, defaults.maxResponseSize(),
                defaults.maxHops(), maxDepth, defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(), Set.of(), Set.of());
    }

}
