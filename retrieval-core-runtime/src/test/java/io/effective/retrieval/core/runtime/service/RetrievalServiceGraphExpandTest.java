package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 280 (T024, Phase 4): service-level wiring of the graph-aware retrieval appendix into
 * {@code searchArtifactsForAgent} — default-OFF whole-response byte-identity (SC-001), the FR-012
 * response-confidence band inclusion, the FR-013 skip vs ran-but-empty diagnostic codes, and the
 * cursor toggle. Drives the full service path (real Lucene + on-disk graph snapshot).
 */
class RetrievalServiceGraphExpandTest {
    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-280";

    // ─────────────────────────────── SC-001 default-off byte-identity ──

    @Test
    void graphExpandOffIsByteIdenticalToPreFeatureResponse() {
        RetrievalService service = wired(
                List.of(seedArtifact(), callerArtifact()),
                List.of(callsLink()));
        RetrievalControls off = controls(); // graphExpand defaults false

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, off);

        // No GRAPH rows; no graph diagnostic; lexical-only result.
        assertThat(response.data()).extracting(RankedResult::matchPhase)
                .doesNotContain(MatchPhase.GRAPH);
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:SeedService");
        assertThat(response.diagnostics()).doesNotContain(
                SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED, SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY);
    }

    @Test
    void graphExpandOffResponseEqualsAbsentControlResponse() {
        // Whole-response equality: a default controls instance and an explicit withGraphExpand(false) must
        // yield byte-identical envelopes (same rows, same cursor, same diagnostics, same confidence).
        RetrievalService service = wired(List.of(seedArtifact(), callerArtifact()), List.of(callsLink()));

        AgentNavigationResponse<RankedResult> absent = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls());
        AgentNavigationResponse<RankedResult> explicitFalse = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls().withGraphExpand(false));

        assertThat(explicitFalse.data()).isEqualTo(absent.data());
        assertThat(explicitFalse.continuation()).isEqualTo(absent.continuation());
        assertThat(explicitFalse.diagnostics()).isEqualTo(absent.diagnostics());
        assertThat(explicitFalse.responseConfidence()).isEqualTo(absent.responseConfidence());
    }

    // ─────────────────────────────────────── ON appends GRAPH rows ──

    @Test
    void graphExpandOnAppendsReverseCallerAsTrailingGraphRow() {
        RetrievalService service = wired(List.of(seedArtifact(), callerArtifact()), List.of(callsLink()));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls().withGraphExpand(true));

        // The caller (reverse) is appended as a GRAPH row AFTER the lexical seed.
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:SeedService", "java.class:CallerService");
        assertThat(response.data().get(1).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(response.data().get(1).explanation())
                .isEqualTo("graph-expanded from java.class:SeedService via calls (INFERRED)");
    }

    // ───────────────────────────── FR-012 response-confidence band ──

    @Test
    void appendedHeuristicGraphRowLowersOrDoesNotRaiseResponseBand() {
        // Lexical-only: a single EXACT seed ⇒ band lowest = EXACT. Appending a HEURISTIC graph caller must
        // drop the lowest band to HEURISTIC (the band reflects appended rows — FR-012/D11).
        RetrievalService service = wired(List.of(seedArtifact(), callerArtifact()),
                List.of(callsLinkWithConfidence(Confidence.HEURISTIC)));

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls());
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls().withGraphExpand(true));

        assertThat(off.responseConfidence().lowest()).isEqualTo(Confidence.EXACT);
        // ON: the HEURISTIC graph row is on the visible page ⇒ the lowest band drops (never silently excluded).
        assertThat(on.responseConfidence().lowest()).isEqualTo(Confidence.HEURISTIC);
    }

    // ────────────────────────── FR-013 skip vs ran-but-empty ──

    @Test
    void noSnapshotEmitsGraphExpansionSkipped() {
        // No graph snapshot written to disk ⇒ resolveActiveSnapshot returns null ⇒ skip, lexical pass-through.
        RetrievalService service = wiredWithoutSnapshot(List.of(seedArtifact()));

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls().withGraphExpand(true));
        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls());

        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
        assertThat(on.diagnostics()).doesNotContain(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY);
        // Lexical rows match the OFF result (byte-identical pass-through).
        assertThat(on.data()).extracting(RankedResult::artifactId)
                .isEqualTo(off.data().stream().map(RankedResult::artifactId).toList());
    }

    @Test
    void staleSnapshotEmitsGraphExpansionSkippedNotEmpty() {
        // A snapshot present on disk but at a STALE generation (manifest generation != lucene generation)
        // must SKIP expansion (FR-013) — the null check alone is insufficient because a stale snapshot
        // loads as a non-null object. Gate on freshness: skip, lexical pass-through byte-identical to OFF.
        LuceneArtifactSearch lucene = legacyLucene();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(List.of(seedArtifact(), callerArtifact()), "lucene-gen-NEW");
        // Snapshot + manifest at an OLDER generation than the served lucene index ⇒ STALE.
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("snapshot-gen-OLD", "snapshot-gen-OLD",
                        List.of(seedArtifact(), callerArtifact()), List.of(callsLink())));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("snapshot-gen-OLD", 2, Map.of(), List.of(), List.of(),
                        "2026-06-21T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls().withGraphExpand(true));

        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
        assertThat(on.diagnostics()).doesNotContain(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY);
        assertThat(on.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.GRAPH);
    }

    @Test
    void emptyLexicalBlockEmitsNeitherGraphExpansionCode() {
        // No seeds to expand from (the query matches nothing lexically) ⇒ this is NOT "ran-but-empty";
        // the expansion had nothing to run on, so NEITHER graph diagnostic code is emitted (FR-013 — the
        // ran-but-empty code must not over-emit on a no-seeds query).
        RetrievalService service = wired(List.of(seedArtifact(), callerArtifact()), List.of(callsLink()));

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "ZZZNoSuchSymbol", "java.class", null, controls().withGraphExpand(true));

        assertThat(on.data()).isEmpty();
        assertThat(on.diagnostics()).doesNotContain(
                SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY, SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
    }

    @Test
    void healthySnapshotZeroNeighboursEmitsGraphExpansionEmpty() {
        // A healthy snapshot but the seed has NO in-scope reverse neighbour (only a `reads` edge) ⇒
        // expansion RAN but appended nothing ⇒ graph_expansion_empty (NOT skipped).
        RetrievalService service = wired(List.of(seedArtifact(), callerArtifact()),
                List.of(readsLink()));

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls().withGraphExpand(true));

        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.GRAPH_EXPANSION_EMPTY);
        assertThat(on.diagnostics()).doesNotContain(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
        assertThat(on.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.GRAPH);
    }

    // ──── T039: corrected mechanism — pre-kindFilter seed + active-filter guard ──

    @Test
    void kindExcludedSeedStillDrivesExpansionEndToEnd_FR002c() {
        // FR-002c: query "SeedService" with kindFilter=test.junit.method. The java.class seed is filtered
        // OUT of the user-visible rows, but it IS in the pre-kindFilter candidate set, so it STILL seeds
        // expansion; its reverse `tests` neighbour (a test.junit.method) PASSES the active kindFilter and
        // is injected. This is the path that delivers the recall lift the first implementation missed.
        RetrievalService service = wired(
                List.of(seedArtifact(), testMethodArtifact()),
                List.of(testsLink()));

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "SeedService", "test.junit.method", null, controls().withGraphExpand(true));

        // The class seed is NOT a visible row (kindFilter excludes it) — the only visible row is the GRAPH
        // test-method neighbour, injected from the kind-excluded seed.
        assertThat(on.data()).extracting(RankedResult::artifactId)
                .containsExactly("test.junit.method:CoverageProbe");
        assertThat(on.data().get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(on.data().get(0).explanation())
                .isEqualTo("graph-expanded from java.class:SeedService via tests (EXACT)");
    }

    @Test
    void preciseInterfaceControlInjectsNothing_FR002b() {
        // FR-002b: query "ConceptSvc" with kindFilter=java.interface against an interface seed whose
        // reverse neighbours are callers/tests (a DIFFERENT kind). The interface surfaces lexically, but
        // the active-filter guard drops its non-interface neighbours ⇒ ZERO GRAPH rows ⇒ no dilution.
        RetrievalService service = wired(
                List.of(interfaceArtifact(), callerArtifact(), testMethodArtifact()),
                List.of(interfaceCallerLink(), interfaceTestLink()));

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "ConceptSvc", "java.interface", null, controls().withGraphExpand(true));

        // The interface surfaces lexically; its different-kind neighbours are all dropped (no GRAPH rows).
        assertThat(on.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.interface:ConceptSvc");
        assertThat(on.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.GRAPH);
    }

    @Test
    void noKindFilterControlPreFilterEqualsPostFilterUnchanged() {
        // FR-002c inert path: with NO kindFilter, the pre-filter seed list equals the post-filter rows, so
        // behaviour is unchanged from the T024 no-filter fixtures — the class seed's reverse caller injects.
        RetrievalService service = wired(List.of(seedArtifact(), callerArtifact()), List.of(callsLink()));

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "SeedService", null, null, controls().withGraphExpand(true));

        assertThat(on.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:SeedService", "java.class:CallerService");
        assertThat(on.data().get(1).matchPhase()).isEqualTo(MatchPhase.GRAPH);
    }

    @Test
    void structuredQueryFilterKindIsAlsoStrippedForSeedAndHonouredByGuard_FR002c() {
        // FR-002c on the STRUCTURED filter shape: the kind narrowing is supplied via
        // queryFilters.kindFilter() (NOT the positional kindFilter argument). It MUST also be stripped for
        // the seed query AND honoured by the active-filter guard — same pre-filter-seed + injected-
        // requested-kind behaviour as the positional arm.
        RetrievalService service = wired(
                List.of(seedArtifact(), testMethodArtifact()),
                List.of(testsLink()));
        RetrievalControls structured = controls()
                .withQueryFilters(new QueryFilters(Set.of("test.junit.method"), Set.of(), Set.of(),
                        Set.of(), io.effective.retrieval.core.api.model.TestScope.ANY, Set.of()))
                .withGraphExpand(true);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "SeedService", null, null, structured);

        assertThat(on.data()).extracting(RankedResult::artifactId)
                .containsExactly("test.junit.method:CoverageProbe");
        assertThat(on.data().get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(on.data().get(0).explanation())
                .isEqualTo("graph-expanded from java.class:SeedService via tests (EXACT)");
    }

    // ───────────────────────────────── cursor toggle distinctness ──

    @Test
    void onAndOffProduceDistinctContinuationCursors() {
        // Both runs have ≥2 lexical rows (query "Service" matches both), and a 1-row page forces a
        // continuation on both. The cursor folds in graphExpand, so ON's cursor ≠ OFF's cursor (D9).
        RetrievalService service = wired(List.of(seedArtifact(), callerArtifact()), List.of(callsLink()));
        RetrievalControls smallPage = new RetrievalControls(0.0, 1, 32768, 8, 8, 200, true, Set.of(), Set.of());

        AgentNavigationResponse<RankedResult> off = service.searchArtifactsForAgent(
                "Service", "java.class", null, smallPage);
        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "Service", "java.class", null, smallPage.withGraphExpand(true));

        assertThat(off.continuation()).isNotNull();
        assertThat(on.continuation()).isNotNull();
        // The fingerprint component of the two cursors differs because graphExpand is folded in (FR-015/D9).
        assertThat(on.continuation().cursor()).isNotEqualTo(off.continuation().cursor());
    }

    // ── Feature 345 (final review round 3, C2): the coverage demotion is not a snapshot mismatch ──

    /**
     * {@code search_artifacts} is a Core-tier tool that carries no freshness field at all, and feature 314
     * ships {@code graphExpand} default-ON. Gating expansion on the bare literal {@code "FRESH"} therefore
     * meant the coverage demotion silently switched graph expansion OFF: measured on karaf (rev 486cba3,
     * 18 459 artifacts) as {@code total: 34} -> {@code total: 14} for one query between a {@code FRESH}
     * index and a byte-identical copy demoted by one census row. The guard's own stated rationale is "so
     * expansion never runs against a graph that does not match the served generation", and an
     * {@code INVALID} generation's snapshot matches it exactly — there was never a mismatch to fence off.
     */
    @Test
    void aCoverageDemotedGenerationStillExpands() {
        RetrievalService service = wiredWithCensus(GEN, CoverageServiceFixture.demotingCensusFor(GEN));

        assertThat(service.status().freshness())
                .as("the fixture must actually reach the demotion, or the cell proves nothing")
                .isEqualTo("INVALID");

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls().withGraphExpand(true));

        // The reachable row the demotion was deleting. CallerService is reachable ONLY through the graph
        // walk — its searchable text does not match the query — so its presence IS the expansion running.
        assertThat(on.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:SeedService", "java.class:CallerService");
        assertThat(on.data().get(1).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        // FR-029: graph_expansion_skipped is a pre-existing code that means "no usable snapshot". Emitting
        // it for a coverage verdict silently redefines it, which is the second half of the same defect.
        assertThat(on.diagnostics()).doesNotContain(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
    }

    /**
     * The cell that separates the right fix from the cheap one. {@code INVALID} outranks {@code STALE} in
     * FR-035's total order, so a generation that is BOTH publishes {@code INVALID} — and a fix written as
     * {@code loadedSuccessfully(freshness)} (the shared bind predicate, which admits FRESH and INVALID)
     * would pass the cell above while re-opening expansion against a snapshot that genuinely does not
     * match the served generation. That is the mismatch the original {@code "FRESH"} literal was right
     * about, and it must keep skipping.
     */
    @Test
    void aGenerationThatIsBothStaleAndCoverageDemotedStillSkips() {
        LuceneArtifactSearch lucene = legacyLucene();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<Artifact> artifacts = List.of(seedArtifact(), callerArtifact());
        lucene.index(artifacts, "lucene-gen-NEW");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("snapshot-gen-OLD", "snapshot-gen-OLD", artifacts, List.of(callsLink())));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                CoverageServiceFixture.manifest("snapshot-gen-OLD", CoverageCensus.CENSUS_SCHEMA_VERSION,
                        CoverageServiceFixture.demotingCensusFor("snapshot-gen-OLD"),
                        Map.of("java.class", 2), Map.of("calls", 1)));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);

        // Both demoters fired; the aggregate can only show the winner, and the loser keeps its diagnostic.
        assertThat(service.status().freshness()).isEqualTo("INVALID");
        assertThat(service.status().diagnostics()).extracting(Diagnostic::code)
                .contains("retrieval.stale_generation", IndexDiagnosticCodes.COVERAGE_VIOLATION);

        AgentNavigationResponse<RankedResult> on = service.searchArtifactsForAgent(
                "SeedService", "java.class", null, controls().withGraphExpand(true));

        assertThat(on.diagnostics()).contains(SearchDiagnosticCodes.GRAPH_EXPANSION_SKIPPED);
        assertThat(on.data()).extracting(RankedResult::matchPhase).doesNotContain(MatchPhase.GRAPH);
    }

    @Test
    void theExpansionGatePredicateAdmitsOnlyWhatWouldHaveBeenFreshButForCoverage() {
        // The predicate itself, stated once. Its whole job is the difference from loadedSuccessfully:
        // both admit INVALID, and only this one refuses an INVALID that is ALSO a real mismatch.
        assertThat(CoverageVerdictEvaluator.freshButForCoverage("FRESH", List.of())).isTrue();
        assertThat(CoverageVerdictEvaluator.freshButForCoverage("INVALID",
                List.of(diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION)))).isTrue();
        assertThat(CoverageVerdictEvaluator.freshButForCoverage("INVALID",
                List.of(diagnostic(IndexDiagnosticCodes.CENSUS_MISSING)))).isTrue();

        assertThat(CoverageVerdictEvaluator.freshButForCoverage("INVALID",
                List.of(diagnostic("retrieval.stale_generation"),
                        diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION)))).isFalse();
        assertThat(CoverageVerdictEvaluator.freshButForCoverage("INVALID",
                List.of(diagnostic("chain.generation_drift"),
                        diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION)))).isFalse();
        assertThat(CoverageVerdictEvaluator.freshButForCoverage("INVALID",
                List.of(diagnostic(IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM),
                        diagnostic(IndexDiagnosticCodes.COVERAGE_VIOLATION)))).isFalse();

        // Everything the "FRESH" literal already refused stays refused.
        assertThat(CoverageVerdictEvaluator.freshButForCoverage("STALE", List.of())).isFalse();
        assertThat(CoverageVerdictEvaluator.freshButForCoverage("PARTIAL", List.of())).isFalse();
        assertThat(CoverageVerdictEvaluator.freshButForCoverage("NOT_INDEXED", List.of())).isFalse();
        assertThat(CoverageVerdictEvaluator.freshButForCoverage(null, List.of())).isFalse();
    }

    private static Diagnostic diagnostic(String code) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, code, List.of(), null, List.of(), null,
                GEN, "test");
    }

    private RetrievalService wiredWithCensus(String generationId, CoverageCensus census) {
        LuceneArtifactSearch lucene = legacyLucene();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<Artifact> artifacts = List.of(seedArtifact(), callerArtifact());
        lucene.index(artifacts, generationId);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(generationId, generationId, artifacts, List.of(callsLink())));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                CoverageServiceFixture.manifest(generationId, CoverageCensus.CENSUS_SCHEMA_VERSION, census,
                        Map.of("java.class", 2), Map.of("calls", 1)));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    // ─────────────────────────────────────────── fixtures ──

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 20, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    private RetrievalService wired(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = legacyLucene();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-06-21T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private RetrievalService wiredWithoutSnapshot(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = legacyLucene();
        lucene.index(artifacts, GEN);
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private static Artifact seedArtifact() {
        Evidence evidence = new Evidence("test", "src/SeedService.java", 1, 2, "SeedService",
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:SeedService", "java.class", "root", "SeedService",
                "com.example.SeedService", "summary SeedService", "SeedService seed retrieval text",
                "src/SeedService.java:L1-L2", Map.of(), "test", GEN, List.of(evidence));
    }

    private static Artifact callerArtifact() {
        Evidence evidence = new Evidence("test", "src/CallerService.java", 1, 2, "CallerService",
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:CallerService", "java.class", "root", "CallerService",
                "com.example.CallerService", "summary CallerService", "CallerService caller text",
                "src/CallerService.java:L1-L2", Map.of(), "test", GEN, List.of(evidence));
    }

    private static Link callsLink() {
        return callsLinkWithConfidence(Confidence.INFERRED);
    }

    private static Link callsLinkWithConfidence(Confidence confidence) {
        // CallerService --calls--> SeedService : SeedService's reverse caller is CallerService.
        Evidence evidence = new Evidence("test", "src/CallerService.java", 5, 5,
                "CallerService -> SeedService", "fixture", confidence);
        return new Link("java.class:CallerService|calls|java.class:SeedService", "java.class:CallerService",
                "java.class:SeedService", "calls", confidence, "fixture", Map.of(), "test", GEN,
                List.of(evidence));
    }

    private static Link readsLink() {
        Evidence evidence = new Evidence("test", "src/CallerService.java", 5, 5,
                "CallerService -> SeedService", "fixture", Confidence.EXACT);
        return new Link("java.class:CallerService|reads|java.class:SeedService", "java.class:CallerService",
                "java.class:SeedService", "reads", Confidence.EXACT, "fixture", Map.of(), "test", GEN,
                List.of(evidence));
    }

    // ─── T039 fixtures: a covering test method, and an interface seed with mixed-kind neighbours ──

    /**
     * A test.junit.method neighbour. Its searchable text deliberately does NOT contain "SeedService" so it
     * never matches the query lexically — it can only enter the result set via graph expansion (so the
     * end-to-end assertion proves the injection, not a lexical coincidence).
     */
    private static Artifact testMethodArtifact() {
        Evidence evidence = new Evidence("test", "src/test/CoverageProbe.java", 10, 12,
                "CoverageProbe", "fixture", Confidence.EXACT);
        return new Artifact("test.junit.method:CoverageProbe", "test.junit.method", "root",
                "CoverageProbe", "com.example.CoverageProbe", "summary coverage probe",
                "coverage probe junit method text", "src/test/CoverageProbe.java:L10-L12", Map.of(),
                "test", GEN, List.of(evidence));
    }

    /** test.junit.method --tests--> java.class:SeedService : the reverse `tests` neighbour of the seed. */
    private static Link testsLink() {
        Evidence evidence = new Evidence("test", "src/test/SeedServiceTest.java", 10, 12,
                "SeedServiceTest -> SeedService", "fixture", Confidence.EXACT);
        return new Link("test.junit.method:CoverageProbe|tests|java.class:SeedService",
                "test.junit.method:CoverageProbe", "java.class:SeedService", "tests",
                Confidence.EXACT, "fixture", Map.of(), "test", GEN, List.of(evidence));
    }

    /** A java.interface seed (the precise-symbol control). Matches the query "ConceptSvc" lexically. */
    private static Artifact interfaceArtifact() {
        Evidence evidence = new Evidence("test", "src/ConceptSvc.java", 1, 2, "ConceptSvc",
                "fixture", Confidence.EXACT);
        return new Artifact("java.interface:ConceptSvc", "java.interface", "root", "ConceptSvc",
                "com.example.ConceptSvc", "summary ConceptSvc", "ConceptSvc interface text",
                "src/ConceptSvc.java:L1-L2", Map.of(), "test", GEN, List.of(evidence));
    }

    /** java.class:CallerService --calls--> java.interface:ConceptSvc (a different-kind reverse neighbour). */
    private static Link interfaceCallerLink() {
        Evidence evidence = new Evidence("test", "src/CallerService.java", 5, 5,
                "CallerService -> ConceptSvc", "fixture", Confidence.EXACT);
        return new Link("java.class:CallerService|calls|java.interface:ConceptSvc",
                "java.class:CallerService", "java.interface:ConceptSvc", "calls", Confidence.EXACT,
                "fixture", Map.of(), "test", GEN, List.of(evidence));
    }

    /** test.junit.method --tests--> java.interface:ConceptSvc (a different-kind reverse neighbour). */
    private static Link interfaceTestLink() {
        Evidence evidence = new Evidence("test", "src/test/SeedServiceTest.java", 10, 12,
                "SeedServiceTest -> ConceptSvc", "fixture", Confidence.EXACT);
        return new Link("test.junit.method:CoverageProbe|tests|java.interface:ConceptSvc",
                "test.junit.method:CoverageProbe", "java.interface:ConceptSvc", "tests",
                Confidence.EXACT, "fixture", Map.of(), "test", GEN, List.of(evidence));
    }

    /**
     * A Lucene search pinned to {@code legacy} tokenization.
     *
     * <p>This suite is about graph expansion / phase filtering / reload, not about tokenization, and
     * its fixtures name types {@code SeedService}, {@code CallerService} and the like. Under the
     * {@code identifier-aware} default those share the constituent {@code service}, so exact-set
     * assertions pick up unrelated fixture types and the suite fails for a reason that is not its
     * subject. Pinning keeps each oracle measuring what it was written to measure. The precision
     * cost of the default is asserted on purpose in the lucene module's
     * {@code IdentifierAwarePartialMatchTest}.
     */
    private static LuceneArtifactSearch legacyLucene() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.configure(new ProjectProfile("test", java.nio.file.Path.of("."), List.of(), List.of(),
                Map.of("search", Map.of("tokenization", "legacy")), List.of(), Map.of(), null), d -> { });
        return lucene;
    }
}
